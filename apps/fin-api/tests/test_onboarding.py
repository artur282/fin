"""First-run onboarding preferences and language selection on the profile."""

from __future__ import annotations

import base64
import json
from collections.abc import AsyncIterator, Callable
from typing import Any

import httpx
import pytest
from fastapi import FastAPI
from py_core.ai.types import ChatResponse, Usage

from fin_api.services import ai_gateway
from tests.helpers import auth_headers, register

TEST_MASTER_KEY = base64.b64encode(b"a" * 32).decode()


@pytest.fixture
async def ai_client(make_app: Callable[..., FastAPI]) -> AsyncIterator[httpx.AsyncClient]:
    app = make_app(master_key=TEST_MASTER_KEY)
    transport = httpx.ASGITransport(app=app, raise_app_exceptions=False)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        yield client


async def test_register_reports_default_preferences_and_incomplete_onboarding(
    client: httpx.AsyncClient,
) -> None:
    body = await register(client, email="new-owner@example.com", base_currency="USD")
    user = body["user"]
    assert user["base_currency"] == "USD"
    assert user["preferred_language"] == "en"
    assert user["onboarding_completed"] is False

    headers = {"Authorization": f"Bearer {body['tokens']['access_token']}"}
    me = await client.get("/v1/me", headers=headers)
    assert me.status_code == 200, me.text
    assert me.json()["preferred_language"] == "en"
    assert me.json()["onboarding_completed"] is False


async def test_patch_me_updates_language_currency_and_onboarding(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client, email="prefs@example.com")

    updated = await client.patch(
        "/v1/me",
        json={
            "preferred_language": "es",
            "base_currency": "usdc",
            "onboarding_completed": True,
        },
        headers=headers,
    )
    assert updated.status_code == 200, updated.text
    body = updated.json()
    assert body["preferred_language"] == "es"
    assert body["base_currency"] == "USDC"
    assert body["onboarding_completed"] is True

    me = await client.get("/v1/me", headers=headers)
    assert me.status_code == 200, me.text
    assert me.json()["preferred_language"] == "es"
    assert me.json()["base_currency"] == "USDC"
    assert me.json()["onboarding_completed"] is True

    reopened = await client.patch("/v1/me", json={"onboarding_completed": False}, headers=headers)
    assert reopened.status_code == 200, reopened.text
    assert reopened.json()["onboarding_completed"] is False

    unchanged = await client.patch("/v1/me", json={}, headers=headers)
    assert unchanged.status_code == 200, unchanged.text
    assert unchanged.json()["preferred_language"] == "es"


async def test_patch_me_rejects_invalid_preferences(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client, email="bad-prefs@example.com")

    for payload in (
        {"preferred_language": "fr"},
        {"base_currency": "US"},
        {"base_currency": "US$"},
        {"base_currency": "this-code-is-too-long"},
        {"onboarding_completed": "maybe"},
        {"unknown": True},
    ):
        response = await client.patch("/v1/me", json=payload, headers=headers)
        assert response.status_code == 400, (payload, response.text)
        assert response.json()["error"]["code"] == "invalid_input"


async def test_patch_me_is_scoped_to_the_authenticated_user(
    client: httpx.AsyncClient,
) -> None:
    alice = await auth_headers(client, email="alice-prefs@example.com")
    bob = await auth_headers(client, email="bob-prefs@example.com")

    response = await client.patch(
        "/v1/me",
        json={"preferred_language": "es", "base_currency": "USD", "onboarding_completed": True},
        headers=alice,
    )
    assert response.status_code == 200, response.text

    bob_me = await client.get("/v1/me", headers=bob)
    assert bob_me.status_code == 200, bob_me.text
    assert bob_me.json()["preferred_language"] == "en"
    assert bob_me.json()["base_currency"] == "EUR"
    assert bob_me.json()["onboarding_completed"] is False


async def test_ask_sends_preferred_language_in_context_and_prompt(
    ai_client: httpx.AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    headers = await auth_headers(ai_client, email="language-ask@example.com")
    patched = await ai_client.patch("/v1/me", json={"preferred_language": "es"}, headers=headers)
    assert patched.status_code == 200, patched.text
    created = await ai_client.post(
        "/v1/ai/providers",
        json={"provider": "openai", "model": "gpt-4.1-mini", "api_key": "sk-test"},
        headers=headers,
    )
    assert created.status_code == 201, created.text
    captured: list[dict[str, Any]] = []

    async def fake(
        settings: Any,
        row: Any,
        messages: Any,
        *,
        model: Any,
        response_schema: Any,
        max_tokens: Any,
    ) -> ChatResponse:
        captured.append({"messages": messages})
        return ChatResponse(
            provider=row.provider,
            model=model or row.model,
            text=json.dumps(
                {
                    "answer": "Hola",
                    "insufficient_data": False,
                    "citations": {"transaction_ids": [], "aggregate_ids": []},
                    "tool_calls": [],
                    "proposed_actions": [],
                }
            ),
            usage=Usage(input_tokens=10, output_tokens=2, total_tokens=12),
            finish_reason="stop",
        )

    monkeypatch.setattr(ai_gateway, "_call_provider", fake)
    response = await ai_client.post("/v1/ai/ask", json={"question": "hola"}, headers=headers)
    assert response.status_code == 200, response.text

    messages = captured[0]["messages"]
    assert "preferred_language" in messages[0].content
    user_payload = json.loads(messages[-1].content)
    assert user_payload["data"]["preferred_language"] == "es"
