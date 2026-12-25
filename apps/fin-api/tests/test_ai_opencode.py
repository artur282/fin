"""OpenCode provider, reasoning-model output budgets and weekly budget windows."""

from __future__ import annotations

import base64
import json
from collections.abc import AsyncIterator, Callable
from types import SimpleNamespace
from typing import Any

import httpx
import pytest
from fastapi import FastAPI
from py_core.ai.types import ChatResponse, Usage

from fin_api.services import ai_gateway
from tests.helpers import (
    auth_headers,
)

TEST_MASTER_KEY = base64.b64encode(b"a" * 32).decode()


@pytest.fixture
async def ai_client(make_app: Callable[..., FastAPI]) -> AsyncIterator[httpx.AsyncClient]:
    app = make_app(master_key=TEST_MASTER_KEY)
    transport = httpx.ASGITransport(app=app, raise_app_exceptions=False)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        yield client


async def _add_provider(
    client: httpx.AsyncClient,
    headers: dict[str, str],
    *,
    provider: str = "openai",
    model: str = "gpt-4.1-mini",
) -> httpx.Response:
    return await client.post(
        "/v1/ai/providers",
        json={"provider": provider, "model": model, "api_key": "sk-test"},
        headers=headers,
    )


async def test_opencode_provider_is_accepted_and_uses_go_gateway(
    ai_client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(ai_client, email="opencode@example.com")
    created = await _add_provider(
        ai_client, headers, provider="opencode", model="deepseek-v4.1-flash"
    )
    assert created.status_code == 201, created.text
    body = created.json()
    assert body["provider"] == "opencode"
    assert body["model"] == "deepseek-v4.1-flash"

    listed = await ai_client.get("/v1/ai/providers", headers=headers)
    assert [item["provider"] for item in listed.json()] == ["opencode"]

    row = SimpleNamespace(provider="opencode", base_url=None, model="deepseek-v4.1-flash")
    config = ai_gateway._provider_config(row)  # type: ignore[arg-type]
    assert config.base_url == "https://opencode.ai/zen/go/v1"
    assert config.extra_headers.get("x-opencode-session")
    assert "vision" in config.capabilities

    custom = SimpleNamespace(
        provider="opencode", base_url="https://proxy.test/v1", model="deepseek-v4.1-flash"
    )
    override = ai_gateway._provider_config(custom)  # type: ignore[arg-type]
    assert override.base_url == "https://proxy.test/v1"
    assert override.extra_headers.get("x-opencode-session")


async def test_ask_uses_reasoning_output_budget_and_reports_length_errors(
    ai_client: httpx.AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    headers = await auth_headers(ai_client, email="ask-budget@example.com")
    assert (await _add_provider(ai_client, headers)).status_code == 201
    budgets: list[int] = []
    mode = {"empty": False}

    async def fake(
        settings: Any,
        row: Any,
        messages: Any,
        *,
        model: Any,
        response_schema: Any,
        max_tokens: int,
    ) -> ChatResponse:
        budgets.append(max_tokens)
        if mode["empty"]:
            payload = {
                "answer": "",
                "insufficient_data": False,
                "citations": {"transaction_ids": [], "aggregate_ids": []},
                "tool_calls": [],
            }
        else:
            payload = {
                "answer": "Sin datos suficientes.",
                "insufficient_data": True,
                "citations": {"transaction_ids": [], "aggregate_ids": []},
                "tool_calls": [],
            }
        return ChatResponse(
            provider=row.provider,
            model=model or row.model,
            text=json.dumps(payload),
            usage=Usage(input_tokens=10, output_tokens=5, total_tokens=15),
            finish_reason="length" if mode["empty"] else "stop",
        )

    monkeypatch.setattr(ai_gateway, "_call_provider", fake)
    ok = await ai_client.post("/v1/ai/ask", json={"question": "Hola"}, headers=headers)
    assert ok.status_code == 200, ok.text
    assert budgets == [ai_gateway._ASK_MAX_TOKENS]
    assert ai_gateway._ASK_MAX_TOKENS >= 3000

    mode["empty"] = True
    failed = await ai_client.post("/v1/ai/ask", json={"question": "Compleja"}, headers=headers)
    assert failed.status_code == 502, failed.text
    assert "output tokens" in failed.json()["error"]["message"]


async def test_summary_uses_reasoning_output_budget(
    ai_client: httpx.AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    headers = await auth_headers(ai_client, email="summary-budget@example.com")
    assert (await _add_provider(ai_client, headers)).status_code == 201
    budgets: list[int] = []

    async def fake(
        settings: Any,
        row: Any,
        messages: Any,
        *,
        model: Any,
        response_schema: Any,
        max_tokens: int,
    ) -> ChatResponse:
        budgets.append(max_tokens)
        return ChatResponse(
            provider=row.provider,
            model=model or row.model,
            text=json.dumps({"narrative": "Resumen del mes."}),
            usage=Usage(input_tokens=10, output_tokens=5, total_tokens=15),
            finish_reason="stop",
        )

    monkeypatch.setattr(ai_gateway, "_call_provider", fake)
    response = await ai_client.post("/v1/ai/summary", json={"month": "2026-12"}, headers=headers)
    assert response.status_code == 200, response.text
    assert response.json()["generated_by"] == "ai"
    assert budgets == [ai_gateway._SUMMARY_MAX_TOKENS]
    assert ai_gateway._SUMMARY_MAX_TOKENS >= 1500
