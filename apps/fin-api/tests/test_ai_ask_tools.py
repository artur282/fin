"""Read-only tool loop for grounded AI ask."""

from __future__ import annotations

import base64
import json
from collections.abc import AsyncIterator, Callable
from typing import Any

import httpx
import pytest
from fastapi import FastAPI
from py_core.ai.types import ChatResponse, Usage
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncEngine, AsyncSession

from fin_api.models import AIUsage
from fin_api.services import ai_gateway
from tests.helpers import auth_headers, create_account, create_transaction

TEST_MASTER_KEY = base64.b64encode(b"a" * 32).decode()


@pytest.fixture
async def ai_client(make_app: Callable[..., FastAPI]) -> AsyncIterator[httpx.AsyncClient]:
    app = make_app(master_key=TEST_MASTER_KEY)
    transport = httpx.ASGITransport(app=app, raise_app_exceptions=False)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        yield client


async def _add_provider(client: httpx.AsyncClient, headers: dict[str, str]) -> None:
    response = await client.post(
        "/v1/ai/providers",
        json={
            "provider": "openai",
            "model": "gpt-4.1-mini",
            "api_key": "sk-test",
        },
        headers=headers,
    )
    assert response.status_code == 201, response.text


def _scripted(payloads: list[dict[str, Any]], seen: list[list[Any]]) -> Any:
    async def _fake(
        settings: Any,
        row: Any,
        messages: Any,
        *,
        model: Any,
        response_schema: Any,
        max_tokens: Any,
    ) -> ChatResponse:
        seen.append(messages)
        payload = payloads[min(len(seen) - 1, len(payloads) - 1)]
        return ChatResponse(
            provider=row.provider,
            model=model or row.model,
            text=json.dumps(payload),
            usage=Usage(input_tokens=10, output_tokens=5, total_tokens=15),
            finish_reason="stop",
        )

    return _fake


async def test_ask_executes_read_only_tools_and_cites_tool_results(
    ai_client: httpx.AsyncClient,
    db: AsyncEngine,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    headers = await auth_headers(ai_client, email="ask-tools@example.com")
    account = await create_account(ai_client, headers)
    transaction = await create_transaction(
        ai_client,
        headers,
        account["id"],
        date="2026-12-01",
        amount_minor=-2500,
        counterparty="Tool Shop",
    )
    await _add_provider(ai_client, headers)

    seen: list[list[Any]] = []
    payloads = [
        {
            "answer": "",
            "insufficient_data": False,
            "citations": {"transaction_ids": [], "aggregate_ids": []},
            "tool_calls": [
                {
                    "name": "recent_transactions",
                    "arguments": {"counterparty": "Tool Shop", "limit": 5},
                },
                {"name": "category_totals", "arguments": {"month": "2026-12"}},
            ],
        },
        {
            "answer": "You spent 25.00 at Tool Shop.",
            "insufficient_data": False,
            "citations": {
                "transaction_ids": [transaction["id"]],
                "aggregate_ids": ["tool.category_totals.2026-12.expenses"],
            },
            "tool_calls": [],
        },
    ]
    monkeypatch.setattr(ai_gateway, "_call_provider", _scripted(payloads, seen))

    response = await ai_client.post(
        "/v1/ai/ask", json={"question": "What did I spend?"}, headers=headers
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["answer"] == "You spent 25.00 at Tool Shop."
    assert body["insufficient_data"] is False
    assert body["tools_used"] == ["recent_transactions", "category_totals"]
    assert body["citations"]["transaction_ids"] == [transaction["id"]]
    assert body["citations"]["aggregate_ids"] == ["tool.category_totals.2026-12.expenses"]
    assert body["cited_transactions"][0]["id"] == transaction["id"]
    assert body["usage"]["total_tokens"] == 30
    assert len(seen) == 2
    second_messages = seen[1]
    assert any("tool_results" in message.content for message in second_messages)

    async with AsyncSession(db) as session:
        rows = list(await session.scalars(select(AIUsage)))
    assert len(rows) == 1
    assert rows[0].kind == "ask"
    assert rows[0].total_tokens == 30


async def test_ask_reports_invalid_tool_arguments_without_failing(
    ai_client: httpx.AsyncClient,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    headers = await auth_headers(ai_client, email="ask-tools-invalid@example.com")
    await _add_provider(ai_client, headers)
    seen: list[list[Any]] = []
    payloads = [
        {
            "answer": "",
            "insufficient_data": False,
            "citations": {"transaction_ids": [], "aggregate_ids": []},
            "tool_calls": [
                {"name": "recent_transactions", "arguments": {"limit": 500}},
            ],
        },
        {
            "answer": "Missing data.",
            "insufficient_data": True,
            "citations": {"transaction_ids": [], "aggregate_ids": []},
            "tool_calls": [],
        },
    ]
    monkeypatch.setattr(ai_gateway, "_call_provider", _scripted(payloads, seen))

    response = await ai_client.post("/v1/ai/ask", json={"question": "Anything?"}, headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["insufficient_data"] is True
    assert body["answer"] == "Missing data."
    assert any("invalid tool arguments" in message.content for message in seen[1])


async def test_list_subscriptions_tool_includes_direction(
    ai_client: httpx.AsyncClient,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    headers = await auth_headers(ai_client, email="ask-tools-subs@example.com")
    created = await ai_client.post(
        "/v1/subscriptions",
        json={
            "merchant": "Employer",
            "amount_minor": 100000,
            "currency": "EUR",
            "cadence": "monthly",
            "next_renewal": "2027-01-01",
            "status": "confirmed",
            "direction": "income",
        },
        headers=headers,
    )
    assert created.status_code == 201, created.text
    await _add_provider(ai_client, headers)
    seen: list[list[Any]] = []
    payloads = [
        {
            "answer": "",
            "insufficient_data": False,
            "citations": {"transaction_ids": [], "aggregate_ids": []},
            "tool_calls": [{"name": "list_subscriptions", "arguments": {}}],
        },
        {
            "answer": "Your subscription is income.",
            "insufficient_data": False,
            "citations": {"transaction_ids": [], "aggregate_ids": ["month.net"]},
            "tool_calls": [],
        },
    ]
    monkeypatch.setattr(ai_gateway, "_call_provider", _scripted(payloads, seen))

    response = await ai_client.post(
        "/v1/ai/ask", json={"question": "List subscriptions"}, headers=headers
    )
    assert response.status_code == 200, response.text
    assert response.json()["tools_used"] == ["list_subscriptions"]
    tool_payload = json.loads(seen[1][-1].content)
    result = tool_payload["tool_results"][0]["result"]
    assert result["subscriptions"][0]["direction"] == "income"
