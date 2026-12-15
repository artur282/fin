"""Cost caps, usage ledger and master-key rotation for the AI gateway (issue #49)."""

from __future__ import annotations

import asyncio
import base64
import json
import threading
from collections.abc import AsyncIterator, Callable, Iterator
from contextlib import asynccontextmanager, contextmanager
from datetime import UTC, datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from uuid import UUID

import httpx
import pytest
from fastapi import FastAPI
from py_core.ai.pricing import estimate_request_cost_micros, resolve_model_pricing
from py_core.ai.types import ChatResponse, Message, Role, Usage
from py_core.errors import AppError, ErrorCode
from sqlalchemy import select, text
from sqlalchemy.ext.asyncio import AsyncEngine, AsyncSession
from typer.testing import CliRunner

from fin_api.cli import app as cli_app
from fin_api.config import Settings, get_settings
from fin_api.crypto import decrypt_secret, encrypt_secret
from fin_api.models import AIProvider, AIUsage, User
from fin_api.services import ai_gateway
from fin_api.services.ai_usage import utc_day_bounds
from fin_api.services.key_rotation import rotate_master_key, rotate_master_key_from_env
from tests.conftest import TEST_DATABASE_URL
from tests.helpers import auth_headers, create_account, create_category, create_transaction

TEST_MASTER_KEY = base64.b64encode(b"a" * 32).decode()
NEW_MASTER_KEY = base64.b64encode(b"n" * 32).decode()
RUNNER = CliRunner()


@contextmanager
def _provider_server(payload: dict[str, Any] | None = None) -> Iterator[tuple[Any, str]]:
    state = {"requests": 0}
    body_payload = payload or {
        "model": "gpt-4.1-mini",
        "choices": [{"message": {"content": "pong"}, "finish_reason": "stop"}],
        "usage": {"prompt_tokens": 10, "completion_tokens": 5, "total_tokens": 15},
    }

    class Handler(BaseHTTPRequestHandler):
        def do_POST(self) -> None:
            state["requests"] += 1
            length = int(self.headers.get("content-length") or 0)
            if length:
                self.rfile.read(length)
            body = json.dumps(body_payload).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *args: Any) -> None:
            return

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        yield state, f"http://127.0.0.1:{server.server_port}"
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=2)


@asynccontextmanager
async def _client_for(
    make_app: Callable[..., FastAPI], **overrides: Any
) -> AsyncIterator[httpx.AsyncClient]:
    app = make_app(**overrides)
    transport = httpx.ASGITransport(app=app, raise_app_exceptions=False)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        yield client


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
    base_url: str = "http://127.0.0.1:1",
    model: str = "gpt-4.1-mini",
) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "provider": "openai",
        "model": model,
        "api_key": api_key,
        "base_url": base_url,
    }
    response = await client.post("/v1/ai/providers", json=payload, headers=headers)
    assert response.status_code == 201, response.text
    return response.json()


async def _add_mock(client: httpx.AsyncClient, headers: dict[str, str]) -> dict[str, Any]:
    response = await client.post(
        "/v1/ai/providers",
        json={"provider": "mock", "model": "mock-1"},
        headers=headers,
    )
    assert response.status_code == 201, response.text
    return response.json()


async def _usage_rows(db: AsyncEngine) -> list[AIUsage]:
    async with AsyncSession(db) as session:
        return list(await session.scalars(select(AIUsage).order_by(AIUsage.created_at, AIUsage.id)))


def _fake_chat(
    payload: dict[str, Any],
    usage: Usage,
    calls: list[int] | None = None,
) -> Any:
    async def _fake(
        settings: Any,
        row: Any,
        messages: Any,
        *,
        model: Any,
        response_schema: Any,
        max_tokens: Any,
    ) -> ChatResponse:
        if calls is not None:
            calls.append(1)
        return ChatResponse(
            provider=row.provider,
            model=model or row.model,
            text=json.dumps(payload),
            usage=usage,
            finish_reason="stop",
        )

    return _fake


ANSWER_PAYLOAD = {
    "answer": "You spent 12.50",
    "insufficient_data": False,
    "citations": {"transaction_ids": [], "aggregate_ids": ["month.net"]},
}


# --- S1: pricing, usage and ledger ----------------------------------------


async def test_ask_usage_exposes_zero_cost_for_mock_and_persists_ledger(
    ai_client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    headers = await auth_headers(ai_client)
    await _add_mock(ai_client, headers)

    response = await ai_client.post(
        "/v1/ai/ask", json={"question": "How much did I spend?"}, headers=headers
    )
    assert response.status_code == 200, response.text
    body = response.json()
    usage = body["usage"]
    assert usage["input_tokens"] > 0
    assert usage["total_tokens"] > 0
    assert usage["estimated_cost_micros"] == 0

    rows = await _usage_rows(db)
    assert len(rows) == 1
    row = rows[0]
    assert row.kind == "ask"
    assert row.provider == "mock"
    assert row.provider_id is not None
    assert row.input_tokens == usage["input_tokens"]
    assert row.output_tokens == usage["output_tokens"]
    assert row.total_tokens == usage["total_tokens"]
    assert row.cost_micros == 0
    assert row.created_at is not None


async def test_probe_mock_records_a_zero_cost_ledger_entry(
    ai_client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    headers = await auth_headers(ai_client)
    mock = await _add_mock(ai_client, headers)

    response = await ai_client.post(f"/v1/ai/providers/{mock['id']}/test", headers=headers)
    assert response.status_code == 200, response.text
    assert response.json()["ok"] is True

    rows = await _usage_rows(db)
    assert len(rows) == 1
    assert rows[0].kind == "probe"
    assert rows[0].provider == "mock"
    assert rows[0].cost_micros == 0
    assert rows[0].total_tokens == 0


async def test_ask_records_estimated_cost_micros_for_a_real_provider(
    ai_client: httpx.AsyncClient,
    db: AsyncEngine,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    headers = await auth_headers(ai_client)
    await _add_real_provider(ai_client, headers)
    monkeypatch.setattr(
        ai_gateway,
        "_call_provider",
        _fake_chat(ANSWER_PAYLOAD, Usage(input_tokens=1000, output_tokens=1000, total_tokens=2000)),
    )

    response = await ai_client.post("/v1/ai/ask", json={"question": "spend?"}, headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["usage"]["estimated_cost_micros"] == 2_000

    rows = await _usage_rows(db)
    assert len(rows) == 1
    assert rows[0].kind == "ask"
    assert rows[0].provider == "openai"
    assert rows[0].cost_micros == 2_000
    assert rows[0].total_tokens == 2_000


async def test_ai_pricing_settings_override_estimated_cost(
    make_app: Callable[..., FastAPI],
    db: AsyncEngine,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    pricing = {
        "openai": {
            "gpt-4.1-mini": {
                "input_micros_per_million": 1_000,
                "output_micros_per_million": 2_000,
            }
        }
    }
    async with _client_for(make_app, master_key=TEST_MASTER_KEY, ai_pricing=pricing) as client:
        headers = await auth_headers(client)
        await _add_real_provider(client, headers)
        monkeypatch.setattr(
            ai_gateway,
            "_call_provider",
            _fake_chat(
                ANSWER_PAYLOAD, Usage(input_tokens=1000, output_tokens=500, total_tokens=1500)
            ),
        )
        response = await client.post("/v1/ai/ask", json={"question": "spend?"}, headers=headers)
    assert response.status_code == 200, response.text
    assert response.json()["usage"]["estimated_cost_micros"] == 2

    rows = await _usage_rows(db)
    assert len(rows) == 1
    assert rows[0].cost_micros == 2


def test_settings_read_ai_cost_caps_and_pricing_from_env(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setenv("FIN_AI_MAX_COST_MICROS_PER_REQUEST", "125")
    monkeypatch.setenv("FIN_AI_DAILY_COST_CAP_MICROS", "5000")
    monkeypatch.setenv(
        "FIN_AI_PRICING",
        json.dumps(
            {
                "openai": {
                    "gpt-4.1-mini": {
                        "input_micros_per_million": 111,
                        "output_micros_per_million": 222,
                    }
                }
            }
        ),
    )
    settings = Settings(_env_file=None)
    assert settings.ai_max_cost_micros_per_request == 125
    assert settings.ai_daily_cost_cap_micros == 5000
    pricing = settings.ai_pricing["openai"]["gpt-4.1-mini"]
    assert pricing.input_micros_per_million == 111
    assert pricing.output_micros_per_million == 222


# --- S2: caps and UTC ledger boundaries -----------------------------------


async def test_per_request_cap_rejects_ask_before_provider_call(
    make_app: Callable[..., FastAPI],
    db: AsyncEngine,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    async with _client_for(
        make_app, master_key=TEST_MASTER_KEY, ai_max_cost_micros_per_request=1
    ) as client:
        headers = await auth_headers(client)
        provider = await _add_real_provider(client, headers)
        calls: list[int] = []

        async def _spy(*args: Any, **kwargs: Any) -> ChatResponse:
            calls.append(1)
            raise AssertionError("provider must not be called when the cap is exceeded")

        monkeypatch.setattr(ai_gateway, "_call_provider", _spy)
        response = await client.post("/v1/ai/ask", json={"question": "hi"}, headers=headers)

    assert response.status_code == 429, response.text
    error = response.json()["error"]
    assert error["code"] == "cost_cap_exceeded"
    assert error["details"]["scope"] == "request"
    assert error["details"]["limit_micros"] == 1
    assert error["details"]["estimated_micros"] > 1
    assert calls == []
    assert await _usage_rows(db) == []
    async with AsyncSession(db) as session:
        row = await session.get(AIProvider, UUID(provider["id"]))
        assert row is not None
        assert row.last_used_at is None
        assert row.last_error is None


async def test_per_request_cap_rejects_categorize_without_provider_call(
    make_app: Callable[..., FastAPI],
    db: AsyncEngine,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    async with _client_for(
        make_app, master_key=TEST_MASTER_KEY, ai_max_cost_micros_per_request=1
    ) as client:
        headers = await auth_headers(client)
        account = await create_account(client, headers)
        await create_category(client, headers, name="Misc")
        pending = await create_transaction(
            client,
            headers,
            account["id"],
            counterparty="Unknown shop",
            description="Something",
        )
        await _add_real_provider(client, headers)
        calls: list[int] = []

        async def _spy(*args: Any, **kwargs: Any) -> ChatResponse:
            calls.append(1)
            raise AssertionError("provider must not be called when the cap is exceeded")

        monkeypatch.setattr(ai_gateway, "_call_provider", _spy)
        response = await client.post(
            "/v1/ai/categorize",
            json={"transaction_id": pending["id"]},
            headers=headers,
        )

    assert response.status_code == 429, response.text
    assert response.json()["error"]["code"] == "cost_cap_exceeded"
    assert response.json()["error"]["details"]["scope"] == "request"
    assert calls == []
    assert await _usage_rows(db) == []


async def test_per_request_cap_boundary_allows_exact_estimate_and_zero_http_when_over(
    make_app: Callable[..., FastAPI], db: AsyncEngine
) -> None:
    messages = [Message(role=Role.USER, content="ping")]
    pricing = resolve_model_pricing("openai", "gpt-4.1-mini")
    estimate = estimate_request_cost_micros(pricing, messages, 1)
    assert estimate > 1

    with _provider_server() as (state, base_url):
        async with _client_for(
            make_app,
            master_key=TEST_MASTER_KEY,
            ai_max_cost_micros_per_request=estimate,
        ) as allowed:
            headers = await auth_headers(allowed)
            provider = await _add_real_provider(allowed, headers, base_url=base_url)
            response = await allowed.post(
                f"/v1/ai/providers/{provider['id']}/test", headers=headers
            )
        assert response.status_code == 200, response.text
        assert response.json()["ok"] is True
        assert state["requests"] == 1
        assert len(await _usage_rows(db)) == 1

        async with _client_for(
            make_app,
            master_key=TEST_MASTER_KEY,
            ai_max_cost_micros_per_request=estimate - 1,
        ) as rejected:
            response = await rejected.post(
                f"/v1/ai/providers/{provider['id']}/test", headers=headers
            )
        assert response.status_code == 429, response.text
        error = response.json()["error"]
        assert error["code"] == "cost_cap_exceeded"
        assert error["details"]["scope"] == "request"
        assert error["details"]["estimated_micros"] == estimate
        assert state["requests"] == 1
        assert len(await _usage_rows(db)) == 1


async def test_daily_cap_accumulates_todays_ledger_and_rejects_next_call(
    make_app: Callable[..., FastAPI], db: AsyncEngine
) -> None:
    payload = {
        "model": "gpt-4.1-mini",
        "choices": [{"message": {"content": "pong"}, "finish_reason": "stop"}],
        "usage": {"prompt_tokens": 1000, "completion_tokens": 1000, "total_tokens": 2000},
    }
    with _provider_server(payload) as (state, base_url):
        async with _client_for(
            make_app,
            master_key=TEST_MASTER_KEY,
            ai_daily_cost_cap_micros=2_000,
        ) as client:
            headers = await auth_headers(client)
            provider = await _add_real_provider(client, headers, base_url=base_url)
            first = await client.post(f"/v1/ai/providers/{provider['id']}/test", headers=headers)
            assert first.status_code == 200, first.text
            assert first.json()["ok"] is True
            assert state["requests"] == 1
            rows = await _usage_rows(db)
            assert len(rows) == 1
            assert rows[0].kind == "probe"
            assert rows[0].cost_micros == 2_000

            second = await client.post(f"/v1/ai/providers/{provider['id']}/test", headers=headers)
        assert second.status_code == 429, second.text
        error = second.json()["error"]
        assert error["code"] == "cost_cap_exceeded"
        assert error["details"]["scope"] == "daily"
        assert error["details"]["spent_micros"] == 2_000
        assert error["details"]["limit_micros"] == 2_000
        assert error["details"]["estimated_micros"] > 0
        assert state["requests"] == 1
        assert len(await _usage_rows(db)) == 1


async def test_daily_cap_ignores_previous_utc_day_rows(
    make_app: Callable[..., FastAPI], db: AsyncEngine
) -> None:
    pricing = resolve_model_pricing("openai", "gpt-4.1-mini")
    estimate = estimate_request_cost_micros(pricing, [Message(role=Role.USER, content="ping")], 1)
    with _provider_server() as (state, base_url):
        async with _client_for(
            make_app,
            master_key=TEST_MASTER_KEY,
            ai_daily_cost_cap_micros=estimate,
        ) as client:
            headers = await auth_headers(client)
            provider = await _add_real_provider(client, headers, base_url=base_url)
            async with AsyncSession(db) as session:
                user = await session.scalar(select(User).where(User.email == "user@example.com"))
                assert user is not None
                session.add(
                    AIUsage(
                        user_id=user.id,
                        provider="mock",
                        kind="ask",
                        input_tokens=0,
                        output_tokens=0,
                        total_tokens=0,
                        cost_micros=1_000_000,
                        created_at=datetime.now(UTC) - timedelta(days=1),
                    )
                )
                await session.commit()
            response = await client.post(f"/v1/ai/providers/{provider['id']}/test", headers=headers)
        assert response.status_code == 200, response.text
        assert response.json()["ok"] is True
        assert state["requests"] == 1


def test_utc_day_bounds_reset_at_utc_midnight() -> None:
    start, end = utc_day_bounds(datetime(2026, 12, 14, 23, 59, 59, 999999, tzinfo=UTC))
    assert start == datetime(2026, 12, 14, 0, 0, 0, tzinfo=UTC)
    assert end == datetime(2026, 12, 15, 0, 0, 0, tzinfo=UTC)
    shifted_start, shifted_end = utc_day_bounds(
        datetime(2026, 12, 15, 1, 0, 0, tzinfo=timezone(timedelta(hours=2)))
    )
    assert shifted_start == datetime(2026, 12, 14, 0, 0, 0, tzinfo=UTC)
    assert shifted_end == datetime(2026, 12, 15, 0, 0, 0, tzinfo=UTC)


# --- S3: master-key rotation ----------------------------------------------


async def test_rotate_master_key_re_encrypts_every_secret_and_verifies_round_trip(
    ai_client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    headers = await auth_headers(ai_client)
    openai = await _add_real_provider(ai_client, headers, api_key="sk-rotation-openai")
    assert openai["provider"] == "openai"
    anthropic_response = await ai_client.post(
        "/v1/ai/providers",
        json={
            "provider": "anthropic",
            "model": "claude-sonnet-4-5",
            "api_key": "sk-rotation-anthropic",
        },
        headers=headers,
    )
    assert anthropic_response.status_code == 201, anthropic_response.text
    await _add_mock(ai_client, headers)

    async with db.connect() as conn:
        before = {
            provider: secret
            for provider, secret in (
                await conn.execute(text("select provider, encode(secret, 'hex') from ai_providers"))
            ).all()
        }
    assert before["mock"] is None

    old_key = base64.b64decode(TEST_MASTER_KEY)
    new_key = base64.b64decode(NEW_MASTER_KEY)
    async with AsyncSession(db) as session:
        result = await rotate_master_key(session, old_key=old_key, new_key=new_key)
    assert result.rotated == 2
    assert result.skipped == 1

    async with AsyncSession(db) as session:
        rows = list(await session.scalars(select(AIProvider).order_by(AIProvider.provider)))
        by_provider = {row.provider: row for row in rows}
        assert by_provider["mock"].secret is None
        for provider, plaintext in (
            ("openai", "sk-rotation-openai"),
            ("anthropic", "sk-rotation-anthropic"),
        ):
            row = by_provider[provider]
            assert row.secret is not None
            assert row.secret.hex() != before[provider]
            aad = f"{row.user_id}|{provider}"
            assert decrypt_secret(new_key, row.secret, aad) == plaintext
            with pytest.raises(AppError):
                decrypt_secret(old_key, row.secret, aad)


async def test_rotate_master_key_rolls_back_when_a_row_is_corrupted(
    ai_client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    await auth_headers(ai_client)
    async with AsyncSession(db) as session:
        user = await session.scalar(select(User).where(User.email == "user@example.com"))
        assert user is not None
        user_id = user.id
    old_key = base64.b64decode(TEST_MASTER_KEY)
    new_key = base64.b64decode(NEW_MASTER_KEY)
    good = encrypt_secret(old_key, "sk-good", f"{user_id}|openai")
    bad = b"corrupted-secret-that-cannot-be-decrypted"
    async with AsyncSession(db) as session:
        session.add(
            AIProvider(
                id=UUID("00000000-0000-0000-0000-000000000001"),
                user_id=user_id,
                provider="openai",
                model="gpt-4.1-mini",
                base_url=None,
                secret=good,
                enabled=True,
            )
        )
        session.add(
            AIProvider(
                id=UUID("00000000-0000-0000-0000-000000000002"),
                user_id=user_id,
                provider="anthropic",
                model="claude-sonnet-4-5",
                base_url=None,
                secret=bad,
                enabled=True,
            )
        )
        await session.commit()

    async with db.connect() as conn:
        before = dict(
            (
                await conn.execute(text("select provider, encode(secret, 'hex') from ai_providers"))
            ).all()
        )
    async with AsyncSession(db) as session:
        with pytest.raises(AppError) as info:
            await rotate_master_key(session, old_key=old_key, new_key=new_key)
    assert info.value.code == ErrorCode.INTERNAL_ERROR
    assert "sk-good" not in info.value.message
    async with db.connect() as conn:
        after = dict(
            (
                await conn.execute(text("select provider, encode(secret, 'hex') from ai_providers"))
            ).all()
        )
    assert after == before
    assert decrypt_secret(old_key, good, f"{user_id}|openai") == "sk-good"


async def test_rotate_master_key_on_empty_database_is_success(db: AsyncEngine) -> None:
    old_key = base64.b64decode(TEST_MASTER_KEY)
    new_key = base64.b64decode(NEW_MASTER_KEY)
    async with AsyncSession(db) as session:
        result = await rotate_master_key(session, old_key=old_key, new_key=new_key)
    assert result.rotated == 0
    assert result.skipped == 0


async def test_rotate_master_key_from_env_refuses_missing_and_invalid_keys(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    settings = Settings(database_url=TEST_DATABASE_URL, environment="test")
    monkeypatch.setenv("FIN_MASTER_KEY", TEST_MASTER_KEY)
    monkeypatch.delenv("FIN_MASTER_KEY_NEW", raising=False)
    with pytest.raises(AppError) as info:
        await rotate_master_key_from_env(settings)
    assert "FIN_MASTER_KEY_NEW" in info.value.message
    assert TEST_MASTER_KEY not in info.value.message

    monkeypatch.setenv("FIN_MASTER_KEY_NEW", "not-base64!!")
    with pytest.raises(AppError) as info:
        await rotate_master_key_from_env(settings)
    assert "FIN_MASTER_KEY_NEW" in info.value.message
    assert "not-base64!!" not in info.value.message

    short_key = base64.b64encode(b"short").decode()
    monkeypatch.setenv("FIN_MASTER_KEY_NEW", short_key)
    with pytest.raises(AppError) as info:
        await rotate_master_key_from_env(settings)
    assert "FIN_MASTER_KEY_NEW" in info.value.message
    assert short_key not in info.value.message

    monkeypatch.delenv("MY_OLD_KEY", raising=False)
    monkeypatch.setenv("MY_NEW_KEY", NEW_MASTER_KEY)
    with pytest.raises(AppError) as info:
        await rotate_master_key_from_env(settings, old_env="MY_OLD_KEY", new_env="MY_NEW_KEY")
    assert "MY_OLD_KEY" in info.value.message
    assert NEW_MASTER_KEY not in info.value.message


def test_cli_rotate_master_key_help_and_missing_env(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    help_result = RUNNER.invoke(cli_app, ["rotate-master-key", "--help"])
    assert help_result.exit_code == 0, help_result.output
    assert "FIN_MASTER_KEY" in help_result.output
    assert "FIN_MASTER_KEY_NEW" in help_result.output
    assert "--old-key" not in help_result.output
    assert "--new-key" not in help_result.output

    monkeypatch.delenv("FIN_MASTER_KEY_NEW", raising=False)
    missing = RUNNER.invoke(cli_app, ["rotate-master-key"], env={"FIN_MASTER_KEY": TEST_MASTER_KEY})
    assert missing.exit_code != 0
    assert "FIN_MASTER_KEY_NEW" in missing.output
    assert TEST_MASTER_KEY not in missing.output


async def test_cli_rotate_master_key_success_prints_counts_and_rotates(
    ai_client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    headers = await auth_headers(ai_client)
    await _add_real_provider(ai_client, headers, api_key="sk-cli-rotation")
    get_settings.cache_clear()
    result = await asyncio.to_thread(
        RUNNER.invoke,
        cli_app,
        ["rotate-master-key"],
        env={
            "FIN_DATABASE_URL": TEST_DATABASE_URL,
            "FIN_MASTER_KEY": TEST_MASTER_KEY,
            "FIN_MASTER_KEY_NEW": NEW_MASTER_KEY,
        },
    )
    get_settings.cache_clear()
    assert result.exit_code == 0, result.output
    assert "1" in result.output
    assert TEST_MASTER_KEY not in result.output
    assert NEW_MASTER_KEY not in result.output
    assert "sk-cli-rotation" not in result.output

    new_key = base64.b64decode(NEW_MASTER_KEY)
    async with AsyncSession(db) as session:
        row = await session.scalar(select(AIProvider).where(AIProvider.provider == "openai"))
        assert row is not None
        assert row.secret is not None
        assert decrypt_secret(new_key, row.secret, f"{row.user_id}|openai") == "sk-cli-rotation"
