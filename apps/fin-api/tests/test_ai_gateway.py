"""AI gateway: encrypted providers, status, ask citations and categorization."""

from __future__ import annotations

import base64
from collections.abc import AsyncIterator, Callable

import httpx
import pytest
from fastapi import FastAPI
from py_core.errors import AppError, ErrorCode
from sqlalchemy import text
from sqlalchemy.ext.asyncio import AsyncEngine

from fin_api.crypto import decrypt_secret, encrypt_secret, master_key_bytes
from fin_api.services.ai_gateway import _safe_provider_error, parse_answer
from tests.helpers import auth_headers, create_account, create_category, create_transaction

TEST_MASTER_KEY = base64.b64encode(b"a" * 32).decode()


def test_provider_error_details_drop_the_response_body() -> None:
    exc = AppError(
        ErrorCode.AI_UNAVAILABLE,
        "openai rejected the request",
        details={
            "provider": "openai",
            "status": 400,
            "body": "Incorrect API key: sk-secret",
        },
    )

    safe = _safe_provider_error(exc, "openai")

    assert safe.code == ErrorCode.AI_UNAVAILABLE
    assert safe.details == {"provider": "openai", "status": 400}
    assert "sk-secret" not in str(safe.to_dict())
    assert "body" not in safe.details


@pytest.fixture
async def ai_client(make_app: Callable[..., FastAPI]) -> AsyncIterator[httpx.AsyncClient]:
    app = make_app(master_key=TEST_MASTER_KEY)
    transport = httpx.ASGITransport(app=app, raise_app_exceptions=False)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        yield client


async def _add_mock(client: httpx.AsyncClient, headers: dict[str, str]) -> dict:
    response = await client.post(
        "/v1/ai/providers",
        json={"provider": "mock", "model": "mock-1"},
        headers=headers,
    )
    assert response.status_code == 201, response.text
    return response.json()


def test_crypto_round_trip_and_aad_binding() -> None:
    key = b"k" * 32
    blob = encrypt_secret(key, "super-secret", "user|openai")
    assert b"super-secret" not in blob
    assert decrypt_secret(key, blob, "user|openai") == "super-secret"
    with pytest.raises(AppError):
        decrypt_secret(key, blob, "other|openai")


def test_master_key_validation() -> None:
    from fin_api.config import Settings

    assert master_key_bytes(Settings(master_key=None)) is None
    with pytest.raises(AppError):
        master_key_bytes(Settings(master_key="not-base64"))
    with pytest.raises(AppError):
        master_key_bytes(Settings(master_key=base64.b64encode(b"short").decode()))


def test_parse_answer_accepts_fenced_json_and_rejects_garbage() -> None:
    parsed = parse_answer(
        'Here it is: {"answer": "You spent 10", "insufficient_data": false, '
        '"citations": {"transaction_ids": ["t1"], "aggregate_ids": ["month.net"]}}'
    )
    assert parsed.answer == "You spent 10"
    assert parsed.citations.transaction_ids == ["t1"]
    with pytest.raises(AppError):
        parse_answer("not json at all")


async def test_ai_routes_require_auth(client: httpx.AsyncClient) -> None:
    assert (await client.get("/v1/ai/status")).status_code == 401
    assert (await client.get("/v1/ai/providers")).status_code == 401
    assert (await client.post("/v1/ai/ask", json={"question": "hi"})).status_code == 401
    assert (
        await client.post(
            "/v1/ai/categorize",
            json={"transaction_id": "00000000-0000-0000-0000-000000000001"},
        )
    ).status_code == 401


async def test_status_without_providers(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    response = await client.get("/v1/ai/status", headers=headers)
    assert response.status_code == 200
    assert response.json() == {"available": False, "providers": 0, "master_key": False}


async def test_provider_storage_requires_master_key(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    response = await client.post(
        "/v1/ai/providers",
        json={"provider": "openai", "model": "gpt-4.1-mini", "api_key": "sk-test"},
        headers=headers,
    )
    assert response.status_code == 503
    assert response.json()["error"]["code"] == "ai_unavailable"
    assert "FIN_MASTER_KEY" in response.json()["error"]["message"]


async def test_provider_crud_encrypts_and_never_returns_the_key(
    ai_client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    headers = await auth_headers(ai_client)
    created = await ai_client.post(
        "/v1/ai/providers",
        json={
            "provider": "openai",
            "model": "gpt-4.1-mini",
            "api_key": "sk-test-secret-value",
            "base_url": "https://api.openai.com/v1",
        },
        headers=headers,
    )
    assert created.status_code == 201, created.text
    body = created.json()
    assert body["provider"] == "openai"
    assert "sk-test-secret-value" not in created.text
    assert "secret" not in body

    async with db.connect() as connection:
        stored = (
            await connection.execute(
                text("select secret from ai_providers where provider = 'openai'")
            )
        ).scalar()
    assert stored is not None
    assert b"sk-test-secret-value" not in bytes(stored)

    duplicate = await ai_client.post(
        "/v1/ai/providers",
        json={"provider": "openai", "model": "gpt-4.1", "api_key": "sk-other"},
        headers=headers,
    )
    assert duplicate.status_code == 409

    patched = await ai_client.patch(
        f"/v1/ai/providers/{body['id']}",
        json={"model": "gpt-4.1", "api_key": "sk-rotated"},
        headers=headers,
    )
    assert patched.status_code == 200
    assert patched.json()["model"] == "gpt-4.1"
    assert "sk-rotated" not in patched.text

    listed = await ai_client.get("/v1/ai/providers", headers=headers)
    assert [item["provider"] for item in listed.json()] == ["openai"]

    status = await ai_client.get("/v1/ai/status", headers=headers)
    assert status.json() == {"available": True, "providers": 1, "master_key": True}

    deleted = await ai_client.delete(f"/v1/ai/providers/{body['id']}", headers=headers)
    assert deleted.status_code == 204
    assert (await ai_client.get("/v1/ai/providers", headers=headers)).json() == []


async def test_provider_isolation_and_mock_test(ai_client: httpx.AsyncClient) -> None:
    alice = await auth_headers(ai_client, email="alice-ai@example.com")
    bob = await auth_headers(ai_client, email="bob-ai@example.com")
    mock = await _add_mock(ai_client, alice)

    tested = await ai_client.post(f"/v1/ai/providers/{mock['id']}/test", headers=alice)
    assert tested.status_code == 200
    assert tested.json()["ok"] is True

    assert (
        await ai_client.patch(
            f"/v1/ai/providers/{mock['id']}", json={"enabled": False}, headers=bob
        )
    ).status_code == 404
    assert (
        await ai_client.delete(f"/v1/ai/providers/{mock['id']}", headers=bob)
    ).status_code == 404
    assert (await ai_client.get("/v1/ai/providers", headers=bob)).json() == []


async def test_provider_test_reports_an_unreachable_provider(
    ai_client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(ai_client)
    created = await ai_client.post(
        "/v1/ai/providers",
        json={
            "provider": "openai",
            "model": "gpt-4.1-mini",
            "api_key": "sk-test",
            "base_url": "http://127.0.0.1:1",
        },
        headers=headers,
    )
    assert created.status_code == 201, created.text

    response = await ai_client.post(
        f"/v1/ai/providers/{created.json()['id']}/test",
        headers=headers,
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["ok"] is False
    assert body["message"]


async def test_ask_without_provider(ai_client: httpx.AsyncClient) -> None:
    headers = await auth_headers(ai_client)
    response = await ai_client.post(
        "/v1/ai/ask", json={"question": "How much did I spend?"}, headers=headers
    )
    assert response.status_code == 503
    assert response.json()["error"]["code"] == "ai_unavailable"


async def test_ask_with_mock_provider_cites_real_data(ai_client: httpx.AsyncClient) -> None:
    headers = await auth_headers(ai_client)
    account = await create_account(ai_client, headers)
    await create_transaction(ai_client, headers, account["id"], amount_minor=-1250)
    await _add_mock(ai_client, headers)

    response = await ai_client.post(
        "/v1/ai/ask", json={"question": "How much did I spend?"}, headers=headers
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["provider"] == "mock"
    assert body["answer"].startswith("(mock)")
    assert body["insufficient_data"] is False
    assert body["citations"]["aggregate_ids"] == ["month.net"]
    assert len(body["citations"]["transaction_ids"]) == 1
    assert len(body["cited_transactions"]) == 1
    assert body["cited_transactions"][0]["amount_minor"] == -1250
    assert body["usage"]["total_tokens"] > 0
    assert body["context_summary"].startswith("1 account, month ")
    assert "1 recent transaction." in body["context_summary"]


async def test_categorize_history_rules_then_apply(ai_client: httpx.AsyncClient) -> None:
    headers = await auth_headers(ai_client)
    account = await create_account(ai_client, headers)
    groceries = await create_category(ai_client, headers, name="Groceries")
    await create_transaction(
        ai_client,
        headers,
        account["id"],
        amount_minor=-1000,
        counterparty="Mercadona",
        category_id=groceries["id"],
    )
    await create_transaction(
        ai_client,
        headers,
        account["id"],
        amount_minor=-2000,
        counterparty="Mercadona",
        category_id=groceries["id"],
    )
    pending = await create_transaction(
        ai_client, headers, account["id"], amount_minor=-3000, counterparty="Mercadona"
    )

    suggestion = await ai_client.post(
        "/v1/ai/categorize",
        json={"transaction_id": pending["id"]},
        headers=headers,
    )
    assert suggestion.status_code == 200, suggestion.text
    body = suggestion.json()
    assert body["source"] == "history"
    assert body["category_id"] == groceries["id"]
    assert body["confidence"] == 99
    assert body["applied"] is False

    unchanged = (await ai_client.get("/v1/transactions", headers=headers)).json()["items"]
    assert next(item for item in unchanged if item["id"] == pending["id"])["category_id"] is None

    applied = await ai_client.post(
        "/v1/ai/categorize",
        json={"transaction_id": pending["id"], "apply": True},
        headers=headers,
    )
    assert applied.status_code == 200
    assert applied.json()["applied"] is True
    updated = (await ai_client.get("/v1/transactions", headers=headers)).json()["items"]
    assert (
        next(item for item in updated if item["id"] == pending["id"])["category_id"]
        == groceries["id"]
    )


async def test_categorize_without_history_or_provider_returns_none(
    ai_client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(ai_client)
    account = await create_account(ai_client, headers)
    pending = await create_transaction(
        ai_client,
        headers,
        account["id"],
        counterparty="Unknown shop",
        description="Something",
    )
    response = await ai_client.post(
        "/v1/ai/categorize",
        json={"transaction_id": pending["id"]},
        headers=headers,
    )
    assert response.status_code == 200
    assert response.json()["source"] == "none"
    assert response.json()["category_id"] is None


async def test_categorize_ai_fallback_with_mock(ai_client: httpx.AsyncClient) -> None:
    headers = await auth_headers(ai_client)
    account = await create_account(ai_client, headers)
    category = await create_category(ai_client, headers, name="Misc")
    pending = await create_transaction(
        ai_client,
        headers,
        account["id"],
        counterparty="Unknown shop",
        description="Something",
    )
    await _add_mock(ai_client, headers)

    response = await ai_client.post(
        "/v1/ai/categorize",
        json={"transaction_id": pending["id"]},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["source"] == "ai"
    assert body["category_id"] == category["id"]
    assert body["confidence"] == 50
    assert body["applied"] is False


async def test_categorize_degrades_when_the_provider_fails(
    ai_client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(ai_client)
    account = await create_account(ai_client, headers)
    await create_category(ai_client, headers, name="Misc")
    pending = await create_transaction(
        ai_client,
        headers,
        account["id"],
        counterparty="Unknown shop",
        description="Something",
    )
    created = await ai_client.post(
        "/v1/ai/providers",
        json={
            "provider": "openai",
            "model": "gpt-4.1-mini",
            "api_key": "sk-test",
            "base_url": "http://127.0.0.1:1",
        },
        headers=headers,
    )
    assert created.status_code == 201, created.text

    response = await ai_client.post(
        "/v1/ai/categorize",
        json={"transaction_id": pending["id"]},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    assert response.json()["source"] == "none"
    assert response.json()["applied"] is False


async def test_categorize_foreign_transaction_is_not_found(
    ai_client: httpx.AsyncClient,
) -> None:
    alice = await auth_headers(ai_client, email="alice-cat@example.com")
    bob = await auth_headers(ai_client, email="bob-cat@example.com")
    account = await create_account(ai_client, alice)
    pending = await create_transaction(ai_client, alice, account["id"])
    response = await ai_client.post(
        "/v1/ai/categorize",
        json={"transaction_id": pending["id"]},
        headers=bob,
    )
    assert response.status_code == 404


async def test_invalid_master_key_fails_without_echoing_it(
    make_app: Callable[..., FastAPI],
) -> None:
    app = make_app(master_key="not-a-valid-key")
    transport = httpx.ASGITransport(app=app, raise_app_exceptions=False)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        headers = await auth_headers(client)
        response = await client.post(
            "/v1/ai/providers",
            json={"provider": "openai", "model": "gpt-4.1-mini", "api_key": "sk-x"},
            headers=headers,
        )
    assert response.status_code == 500
    assert response.json()["error"]["code"] == "internal_error"
    assert "FIN_MASTER_KEY" in response.json()["error"]["message"]
    assert "not-a-valid-key" not in response.text
