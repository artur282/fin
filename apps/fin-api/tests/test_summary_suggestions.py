"""Monthly narrative summary and budget suggestions."""

from __future__ import annotations

import base64
from collections.abc import AsyncIterator, Callable
from datetime import UTC, datetime, timedelta

import httpx
import pytest
from fastapi import FastAPI
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncEngine, AsyncSession

from fin_api.models import AIUsage
from tests.helpers import auth_headers, create_account, create_category, create_transaction

TEST_MASTER_KEY = base64.b64encode(b"a" * 32).decode()


def _month_starts() -> tuple[str, str]:
    first = datetime.now(UTC).date().replace(day=1)
    previous = (first - timedelta(days=1)).replace(day=1)
    return first.isoformat(), previous.isoformat()


@pytest.fixture
async def ai_client(make_app: Callable[..., FastAPI]) -> AsyncIterator[httpx.AsyncClient]:
    app = make_app(master_key=TEST_MASTER_KEY)
    transport = httpx.ASGITransport(app=app, raise_app_exceptions=False)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        yield client


async def test_summary_is_deterministic_without_ai_provider(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client, email="summary-det@example.com")
    account = await create_account(client, headers)
    category = await create_category(client, headers, name="Food")
    current, previous = _month_starts()
    await create_transaction(
        client, headers, account["id"], date=current, amount_minor=300000, counterparty="Salary"
    )
    await create_transaction(
        client,
        headers,
        account["id"],
        date=current,
        amount_minor=-12000,
        counterparty="Market",
        category_id=category["id"],
    )
    await create_transaction(
        client,
        headers,
        account["id"],
        date=previous,
        amount_minor=-10000,
        counterparty="Market",
        category_id=category["id"],
    )
    response = await client.post("/v1/ai/summary", json={"month": current[:7]}, headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["generated_by"] == "deterministic"
    assert body["provider"] is None
    assert body["month"] == current[:7]
    assert body["currency"] == "EUR"
    assert any("Income was 3000.00 EUR" in point for point in body["key_points"])
    assert any("Largest expense category: Food" in point for point in body["key_points"])
    assert "previous month" in body["narrative"]


async def test_summary_uses_mock_provider_and_records_usage(
    ai_client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    headers = await auth_headers(ai_client, email="summary-ai@example.com")
    await create_account(ai_client, headers)
    created = await ai_client.post(
        "/v1/ai/providers", json={"provider": "mock", "model": "mock-1"}, headers=headers
    )
    assert created.status_code == 201
    response = await ai_client.post("/v1/ai/summary", json={}, headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["generated_by"] == "ai"
    assert body["provider"] == "mock"
    assert body["narrative"].startswith("(mock)")
    async with AsyncSession(db) as session:
        rows = list(await session.scalars(select(AIUsage)))
    assert [row.kind for row in rows] == ["summary"]


async def test_budget_suggestions_average_recent_base_currency_spending(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client, email="budget-suggest@example.com")
    eur_account = await create_account(client, headers)
    usd_account = await create_account(client, headers, name="USD", currency="USD")
    food = await create_category(client, headers, name="Food")
    await create_category(client, headers, name="Transport")
    current, previous = _month_starts()
    await create_transaction(
        client,
        headers,
        eur_account["id"],
        date=current,
        amount_minor=-10000,
        counterparty="Market",
        category_id=food["id"],
    )
    await create_transaction(
        client,
        headers,
        eur_account["id"],
        date=previous,
        amount_minor=-5000,
        counterparty="Market",
        category_id=food["id"],
    )
    await create_transaction(
        client,
        headers,
        usd_account["id"],
        date=current,
        amount_minor=-100000,
        currency="USD",
        counterparty="Dollar Shop",
        category_id=food["id"],
    )
    budget = await client.post(
        "/v1/budgets",
        json={
            "category_id": food["id"],
            "period": "month",
            "amount_minor": 4000,
            "currency": "EUR",
            "rollover": False,
        },
        headers=headers,
    )
    assert budget.status_code == 201, budget.text

    response = await client.get("/v1/budgets/suggestions?months=3", headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    assert len(body) == 1
    item = body[0]
    assert item["category_id"] == food["id"]
    assert item["category_name"] == "Food"
    assert item["months_considered"] == 3
    assert item["months_with_spending"] == 2
    assert item["average_minor"] == 5000
    assert item["suggested_amount_minor"] == 5000
    assert item["existing_budget_id"] == budget.json()["id"]


async def test_budget_suggestions_existing_id_requires_same_currency_and_month(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client, email="budget-suggest-scope@example.com")
    eur_account = await create_account(client, headers)
    usd_account = await create_account(client, headers, name="USD", currency="USD")
    food = await create_category(client, headers, name="Food")
    current, _ = _month_starts()
    await create_transaction(
        client,
        headers,
        eur_account["id"],
        date=current,
        amount_minor=-10000,
        counterparty="Market",
        category_id=food["id"],
    )
    await create_transaction(
        client,
        headers,
        usd_account["id"],
        date=current,
        amount_minor=-100000,
        currency="USD",
        counterparty="Dollar Shop",
        category_id=food["id"],
    )
    usd_month = await client.post(
        "/v1/budgets",
        json={
            "category_id": food["id"],
            "period": "month",
            "amount_minor": 80000,
            "currency": "USD",
            "rollover": False,
        },
        headers=headers,
    )
    assert usd_month.status_code == 201, usd_month.text
    eur_year = await client.post(
        "/v1/budgets",
        json={
            "category_id": food["id"],
            "period": "year",
            "amount_minor": 120000,
            "currency": "EUR",
            "rollover": False,
        },
        headers=headers,
    )
    assert eur_year.status_code == 201, eur_year.text

    eur_response = await client.get("/v1/budgets/suggestions?months=3", headers=headers)
    assert eur_response.status_code == 200
    [eur_item] = eur_response.json()
    assert eur_item["currency"] == "EUR"
    assert eur_item["existing_budget_id"] is None

    eur_month = await client.post(
        "/v1/budgets",
        json={
            "category_id": food["id"],
            "period": "month",
            "amount_minor": 10000,
            "currency": "EUR",
            "rollover": False,
        },
        headers=headers,
    )
    assert eur_month.status_code == 201, eur_month.text
    eur_response = await client.get("/v1/budgets/suggestions?months=3", headers=headers)
    assert eur_response.status_code == 200
    [eur_item] = eur_response.json()
    assert eur_item["existing_budget_id"] == eur_month.json()["id"]


async def test_insight_routes_require_auth(client: httpx.AsyncClient) -> None:
    assert (await client.post("/v1/ai/summary", json={})).status_code == 401
    assert (await client.get("/v1/budgets/suggestions")).status_code == 401
