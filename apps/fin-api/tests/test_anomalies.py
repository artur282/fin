"""Deterministic anomaly detection and optional AI explanation."""

from __future__ import annotations

import base64
from collections.abc import AsyncIterator, Callable
from datetime import UTC, date, datetime, timedelta

import httpx
import pytest
from fastapi import FastAPI
from py_core.ids import uuid7
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncEngine, AsyncSession

from fin_api.models import Subscription, User
from tests.helpers import auth_headers, create_account, create_category, create_transaction

TEST_MASTER_KEY = base64.b64encode(b"a" * 32).decode()


def _day(offset: int) -> str:
    return (datetime.now(UTC).date() + timedelta(days=offset)).isoformat()


@pytest.fixture
async def ai_client(make_app: Callable[..., FastAPI]) -> AsyncIterator[httpx.AsyncClient]:
    app = make_app(master_key=TEST_MASTER_KEY)
    transport = httpx.ASGITransport(app=app, raise_app_exceptions=False)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        yield client


def test_deterministic_summary_singular_and_plural() -> None:
    from fin_api.schemas import AnomalyOut
    from fin_api.services.anomalies import deterministic_summary

    def anomaly(anomaly_type: str) -> AnomalyOut:
        return AnomalyOut(
            id="x",
            type=anomaly_type,
            severity="info",
            title="t",
            detail="d",
        )

    one_each = [
        anomaly("duplicate"),
        anomaly("unusual_amount"),
        anomaly("subscription_price_change"),
    ]
    assert deterministic_summary(one_each) == (
        "3 anomalies detected: 1 possible duplicate group, "
        "1 unusual expense, 1 subscription price change."
    )
    many = [
        anomaly("duplicate"),
        anomaly("duplicate"),
        anomaly("unusual_amount"),
        anomaly("unusual_amount"),
        anomaly("subscription_price_change"),
        anomaly("subscription_price_change"),
    ]
    assert deterministic_summary(many) == (
        "6 anomalies detected: 2 possible duplicate groups, "
        "2 unusual expenses, 2 subscription price changes."
    )
    assert deterministic_summary([anomaly("duplicate")]) == (
        "1 anomaly detected: 1 possible duplicate group."
    )


async def test_anomalies_require_auth(client: httpx.AsyncClient) -> None:
    assert (await client.get("/v1/anomalies")).status_code == 401


async def test_detects_duplicate_transactions(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client, email="anomaly-dup@example.com")
    account = await create_account(client, headers)
    first = await create_transaction(
        client,
        headers,
        account["id"],
        date=_day(-2),
        amount_minor=-1250,
        counterparty="Cafe Central",
    )
    second = await create_transaction(
        client,
        headers,
        account["id"],
        date=_day(-2),
        amount_minor=-1250,
        counterparty="CAFE CENTRAL",
    )
    response = await client.get("/v1/anomalies", headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    duplicates = [item for item in body["anomalies"] if item["type"] == "duplicate"]
    assert len(duplicates) == 1
    assert set(duplicates[0]["transaction_ids"]) == {first["id"], second["id"]}
    assert "duplicate" in body["summary"]


async def test_detects_unusual_amount_against_median_history(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client, email="anomaly-unusual@example.com")
    account = await create_account(client, headers)
    category = await create_category(client, headers, name="Food")
    for offset in (-100, -90, -80, -70, -60):
        await create_transaction(
            client,
            headers,
            account["id"],
            date=_day(offset),
            amount_minor=-1000,
            counterparty="Market",
            category_id=category["id"],
        )
    candidate = await create_transaction(
        client,
        headers,
        account["id"],
        date=_day(-2),
        amount_minor=-15000,
        counterparty="Market",
        category_id=category["id"],
    )
    response = await client.get("/v1/anomalies", headers=headers)
    assert response.status_code == 200, response.text
    unusual = [item for item in response.json()["anomalies"] if item["type"] == "unusual_amount"]
    assert [item["transaction_ids"] for item in unusual] == [[candidate["id"]]]


async def test_detects_subscription_price_change(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    headers = await auth_headers(client, email="anomaly-sub@example.com")
    account = await create_account(client, headers)
    async with AsyncSession(db) as session:
        user = await session.scalar(select(User).where(User.email == "anomaly-sub@example.com"))
        assert user is not None
        subscription = Subscription(
            id=uuid7(),
            user_id=user.id,
            merchant="Netflix",
            amount_minor=1500,
            currency="EUR",
            cadence="monthly",
            next_renewal=date.fromisoformat(_day(10)),
            status="detected",
            confidence=80,
            version=1,
        )
        subscription_id = str(subscription.id)
        session.add(subscription)
        await session.commit()
    charge = await create_transaction(
        client,
        headers,
        account["id"],
        date=_day(-1),
        amount_minor=-1800,
        counterparty="NETFLIX*PREMIUM",
    )
    response = await client.get("/v1/anomalies", headers=headers)
    assert response.status_code == 200, response.text
    changes = [
        item for item in response.json()["anomalies"] if item["type"] == "subscription_price_change"
    ]
    assert len(changes) == 1
    assert changes[0]["subscription_id"] == subscription_id
    assert changes[0]["transaction_ids"] == [charge["id"]]


async def test_explain_uses_enabled_provider(ai_client: httpx.AsyncClient) -> None:
    headers = await auth_headers(ai_client, email="anomaly-explain@example.com")
    account = await create_account(ai_client, headers)
    for _ in range(2):
        await create_transaction(
            ai_client,
            headers,
            account["id"],
            date=_day(-2),
            amount_minor=-1250,
            counterparty="Cafe Central",
        )
    created = await ai_client.post(
        "/v1/ai/providers", json={"provider": "mock", "model": "mock-1"}, headers=headers
    )
    assert created.status_code == 201
    response = await ai_client.get("/v1/anomalies?explain=true", headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["ai_summary"].startswith("(mock)")
    assert body["summary"]
