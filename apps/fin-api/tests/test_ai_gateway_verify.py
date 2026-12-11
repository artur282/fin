"""Regression probes from independent AI gateway verification (S1-S4)."""

from __future__ import annotations

import base64
import json
import threading
from collections.abc import AsyncIterator, Callable
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

import httpx
import pytest
from fastapi import FastAPI
from py_core.ai.types import ChatResponse, Usage
from sqlalchemy import select, text
from sqlalchemy.ext.asyncio import AsyncEngine, AsyncSession

from fin_api.crypto import decrypt_secret
from fin_api.models import User
from fin_api.services import ai_gateway
from fin_api.services.ai_gateway import build_context
from tests.helpers import auth_headers, create_account, create_transaction

TEST_MASTER_KEY = base64.b64encode(b"a" * 32).decode()
OTHER_MASTER_KEY = base64.b64encode(b"b" * 32).decode()


@pytest.fixture
async def ai_client(make_app: Callable[..., FastAPI]) -> AsyncIterator[httpx.AsyncClient]:
    app = make_app(master_key=TEST_MASTER_KEY)
    transport = httpx.ASGITransport(app=app, raise_app_exceptions=False)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        yield client


async def _add_real_provider(
    client: httpx.AsyncClient,
    headers: dict[str, str],
    *,
    api_key: str = "sk-test",
    base_url: str | None = None,
) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "provider": "openai",
        "model": "gpt-4.1-mini",
        "api_key": api_key,
    }
    if base_url is not None:
        payload["base_url"] = base_url
    response = await client.post("/v1/ai/providers", json=payload, headers=headers)
    assert response.status_code == 201, response.text
    return response.json()


class _EchoKeyHandler(BaseHTTPRequestHandler):
    def do_POST(self) -> None:
        body = b'{"error":"Incorrect API key provided: sk-echoed-key"}'
        self.send_response(400)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args: Any) -> None:
        return


async def test_provider_error_body_never_reaches_the_response(
    ai_client: httpx.AsyncClient,
) -> None:
    """S1/S2: a provider 4xx body that quotes the key must be stripped."""

    server = ThreadingHTTPServer(("127.0.0.1", 0), _EchoKeyHandler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        headers = await auth_headers(ai_client)
        await create_account(ai_client, headers)
        await _add_real_provider(
            ai_client,
            headers,
            api_key="sk-echoed-key",
            base_url=f"http://127.0.0.1:{server.server_port}",
        )
        response = await ai_client.post("/v1/ai/ask", json={"question": "hi"}, headers=headers)
        assert response.status_code == 503, response.text
        assert response.json()["error"]["code"] == "ai_unavailable"
        assert "sk-echoed-key" not in response.text
        assert "body" not in response.json()["error"]["details"]
    finally:
        server.shutdown()
        server.server_close()


async def test_ask_context_excludes_other_users(
    ai_client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    """S2: only the current user's rows enter the model context."""

    alice = await auth_headers(ai_client, email="alice-ctx-probe@example.com")
    bob = await auth_headers(ai_client, email="bob-ctx-probe@example.com")
    alice_account = await create_account(ai_client, alice)
    bob_account = await create_account(ai_client, bob)
    await create_transaction(
        ai_client, bob, bob_account["id"], counterparty="BOB-ONLY-PROBE", amount_minor=-777
    )
    await create_transaction(
        ai_client, alice, alice_account["id"], counterparty="ALICE-ONLY-PROBE", amount_minor=-111
    )
    async with AsyncSession(db) as session:
        user = await session.scalar(select(User).where(User.email == "alice-ctx-probe@example.com"))
        assert user is not None
        context, _, _ = await build_context(session, user)
    serialized = json.dumps(context, default=str)
    assert "ALICE-ONLY-PROBE" in serialized
    assert "BOB-ONLY-PROBE" not in serialized


def _fake_chat(text_payload: dict[str, Any]) -> Any:
    async def _fake(
        settings: Any,
        row: Any,
        messages: Any,
        *,
        model: Any,
        response_schema: Any,
        max_tokens: Any,
    ) -> ChatResponse:
        return ChatResponse(
            provider=row.provider,
            model=model or row.model,
            text=json.dumps(text_payload),
            usage=Usage(input_tokens=3, output_tokens=4, total_tokens=7),
            finish_reason="stop",
        )

    return _fake


async def test_ask_drops_foreign_citations_and_sets_insufficient(
    ai_client: httpx.AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    """S2: citations from another user or invented ids are dropped."""

    alice = await auth_headers(ai_client, email="alice-cite-probe@example.com")
    bob = await auth_headers(ai_client, email="bob-cite-probe@example.com")
    alice_account = await create_account(ai_client, alice)
    bob_account = await create_account(ai_client, bob)
    real = await create_transaction(ai_client, alice, alice_account["id"], amount_minor=-1250)
    foreign = await create_transaction(ai_client, bob, bob_account["id"], amount_minor=-999)
    await _add_real_provider(ai_client, alice, api_key="sk-cite-probe")

    payload = {
        "answer": "You spent 12.50",
        "insufficient_data": False,
        "citations": {
            "transaction_ids": [foreign["id"], "00000000-0000-0000-0000-000000000000"],
            "aggregate_ids": ["invented.aggregate"],
        },
    }
    monkeypatch.setattr(ai_gateway, "_call_provider", _fake_chat(payload))
    response = await ai_client.post("/v1/ai/ask", json={"question": "spend?"}, headers=alice)
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["citations"] == {"transaction_ids": [], "aggregate_ids": []}
    assert body["cited_transactions"] == []
    assert body["insufficient_data"] is True
    assert body["answer"] == "I don't have enough data in your records to answer that."

    payload["citations"] = {"transaction_ids": [real["id"]], "aggregate_ids": ["month.net"]}
    monkeypatch.setattr(ai_gateway, "_call_provider", _fake_chat(payload))
    response = await ai_client.post("/v1/ai/ask", json={"question": "spend?"}, headers=alice)
    body = response.json()
    assert body["insufficient_data"] is False
    assert body["citations"]["transaction_ids"] == [real["id"]]
    assert body["cited_transactions"][0]["id"] == real["id"]


async def test_wrong_master_key_cannot_decrypt_and_ask_does_not_write(
    ai_client: httpx.AsyncClient, make_app: Callable[..., FastAPI], db: AsyncEngine
) -> None:
    """S1: a different master key is a typed failure and changes no row."""

    headers = await auth_headers(ai_client)
    provider = await _add_real_provider(ai_client, headers, api_key="sk-wrong-key-probe")
    async with db.connect() as conn:
        before = (
            await conn.execute(
                text("SELECT encode(secret, 'hex'), updated_at FROM ai_providers WHERE id = :id"),
                {"id": provider["id"]},
            )
        ).one()
    other_app = make_app(master_key=OTHER_MASTER_KEY)
    transport = httpx.ASGITransport(app=other_app, raise_app_exceptions=False)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as other:
        response = await other.post(
            "/v1/ai/ask",
            json={"question": "hi", "provider_id": provider["id"]},
            headers=headers,
        )
    assert response.status_code == 500, response.text
    assert response.json()["error"]["message"] == "stored provider key cannot be decrypted"
    assert "sk-wrong-key-probe" not in response.text
    async with db.connect() as conn:
        after = (
            await conn.execute(
                text("SELECT encode(secret, 'hex'), updated_at FROM ai_providers WHERE id = :id"),
                {"id": provider["id"]},
            )
        ).one()
    assert before == after


async def test_patch_rotates_the_key_and_updates_every_field(
    ai_client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    """S1: PATCH rotates the encrypted secret and updates the configuration."""

    headers = await auth_headers(ai_client)
    provider = await _add_real_provider(ai_client, headers, api_key="old-key-probe")
    patched = await ai_client.patch(
        f"/v1/ai/providers/{provider['id']}",
        json={
            "model": "new-model",
            "base_url": "http://127.0.0.1:9/v1",
            "enabled": False,
            "api_key": "new-key-probe",
        },
        headers=headers,
    )
    assert patched.status_code == 200, patched.text
    body = patched.json()
    assert body["model"] == "new-model"
    assert body["base_url"] == "http://127.0.0.1:9/v1"
    assert body["enabled"] is False
    assert "secret" not in body
    assert "new-key-probe" not in patched.text
    async with db.connect() as conn:
        row = (
            await conn.execute(
                text("SELECT secret, user_id FROM ai_providers WHERE id = :id"),
                {"id": provider["id"]},
            )
        ).one()
    plain = decrypt_secret(base64.b64decode(TEST_MASTER_KEY), bytes(row[0]), f"{row[1]}|openai")
    assert plain == "new-key-probe"
    asked = await ai_client.post(
        "/v1/ai/ask",
        json={"question": "hi", "provider_id": provider["id"]},
        headers=headers,
    )
    assert asked.status_code == 503
    assert "disabled" in asked.json()["error"]["message"]
