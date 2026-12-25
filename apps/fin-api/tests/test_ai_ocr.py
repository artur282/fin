"""Receipt OCR endpoint: validation, provider gating, schema and cost path."""

from __future__ import annotations

import base64
import io
import json
from collections.abc import AsyncIterator, Callable
from contextlib import asynccontextmanager
from typing import Any
from uuid import UUID

import httpx
import pytest
from fastapi import FastAPI
from PIL import Image
from py_core.ai.types import ChatResponse, Usage
from py_core.errors import AppError, ErrorCode
from py_core.ids import uuid7
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncEngine, AsyncSession

from fin_api.config import Settings
from fin_api.models import AIProvider, AIUsage, User
from fin_api.services import ai_gateway
from fin_api.services.ai_gateway import _call_provider
from fin_api.services.ocr import normalize_image_bytes, parse_receipt
from tests.helpers import auth_headers, create_account, create_category, create_transaction

TEST_MASTER_KEY = base64.b64encode(b"a" * 32).decode()
MAX_OCR_IMAGE_BYTES = 5 * 1024 * 1024


def _image_bytes_format(fmt: str) -> bytes:
    image = Image.new("RGB", (16, 12), color=(180, 40, 40))
    buffer = io.BytesIO()
    image.save(buffer, format=fmt)
    return buffer.getvalue()


def _image_bytes(fmt: str = "PNG") -> bytes:
    return _image_bytes_format(fmt)


def _jpeg_with_exif() -> bytes:
    image = Image.new("RGB", (16, 12), color=(10, 120, 200))
    exif = Image.Exif()
    exif[0x0112] = 1
    exif[0x010E] = "sensitive camera note"
    buffer = io.BytesIO()
    image.save(buffer, format="JPEG", exif=exif.tobytes())
    return buffer.getvalue()


def _ocr_body(raw: bytes, **overrides: Any) -> dict[str, Any]:
    body: dict[str, Any] = {"image_base64": base64.b64encode(raw).decode("ascii")}
    body.update(overrides)
    return body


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
    async with _client_for(make_app, master_key=TEST_MASTER_KEY) as client:
        yield client


async def _add_mock(
    client: httpx.AsyncClient,
    headers: dict[str, str],
    *,
    enabled: bool = True,
) -> dict[str, Any]:
    response = await client.post(
        "/v1/ai/providers",
        json={"provider": "mock", "model": "mock-1", "enabled": enabled},
        headers=headers,
    )
    assert response.status_code == 201, response.text
    return response.json()


async def _add_real_provider(
    client: httpx.AsyncClient,
    headers: dict[str, str],
    *,
    provider: str = "openai",
    model: str = "gpt-4.1-mini",
    api_key: str = "sk-test-secret",
    base_url: str | None = None,
) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "provider": provider,
        "model": model,
        "api_key": api_key,
    }
    if base_url is not None:
        payload["base_url"] = base_url
    response = await client.post("/v1/ai/providers", json=payload, headers=headers)
    assert response.status_code == 201, response.text
    return response.json()


async def _usage_rows(db: AsyncEngine) -> list[AIUsage]:
    async with AsyncSession(db) as session:
        return list(await session.scalars(select(AIUsage).order_by(AIUsage.created_at, AIUsage.id)))


async def test_ocr_requires_auth(client: httpx.AsyncClient) -> None:
    response = await client.post("/v1/ai/ocr", json=_ocr_body(_image_bytes()))
    assert response.status_code == 401


async def test_ocr_rejects_invalid_base64_without_echoing_input(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    await _add_mock(client, headers)
    for value in (
        "not base64!!",
        f"data:image/png;base64,{base64.b64encode(_image_bytes()).decode()}",
    ):
        response = await client.post("/v1/ai/ocr", json={"image_base64": value}, headers=headers)
        assert response.status_code == 400, response.text
        error = response.json()["error"]
        assert error["code"] == "invalid_input"
        assert error["message"] == "image_base64 is not valid base64"
        assert value not in response.text


async def test_ocr_rejects_oversize_image_before_any_provider_call(
    ai_client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    headers = await auth_headers(ai_client)
    await _add_mock(ai_client, headers)
    raw = b"\x00" * (MAX_OCR_IMAGE_BYTES + 1)

    response = await ai_client.post("/v1/ai/ocr", json=_ocr_body(raw), headers=headers)

    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == "image is too large"
    assert error["details"] == {"bytes": len(raw), "max_bytes": MAX_OCR_IMAGE_BYTES}
    assert await _usage_rows(db) == []


@pytest.mark.parametrize(
    "raw",
    [b"GIF89a" + b"\x00" * 32, b"plain text is not an image"],
)
async def test_ocr_rejects_unsupported_image_types(client: httpx.AsyncClient, raw: bytes) -> None:
    headers = await auth_headers(client)
    response = await client.post("/v1/ai/ocr", json=_ocr_body(raw), headers=headers)
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == "unsupported image type"
    assert error["details"] == {"allowed": ["image/jpeg", "image/png", "image/webp"]}


async def test_ocr_rejects_corrupt_image_bytes(
    ai_client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    headers = await auth_headers(ai_client)
    await _add_mock(ai_client, headers)
    raw = b"\x89PNG\r\n\x1a\n" + b"not really a png"

    response = await ai_client.post("/v1/ai/ocr", json=_ocr_body(raw), headers=headers)

    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == "image could not be decoded"
    assert await _usage_rows(db) == []


def test_normalize_image_strips_exif_metadata() -> None:
    raw = _jpeg_with_exif()
    assert b"Exif" in raw
    assert b"sensitive camera note" in raw

    mime, cleaned = normalize_image_bytes(raw)

    assert mime == "image/jpeg"
    assert b"Exif" not in cleaned
    assert b"sensitive camera note" not in cleaned
    with Image.open(io.BytesIO(cleaned)) as decoded:
        assert len(decoded.getexif()) == 0
        assert decoded.format == "JPEG"


@pytest.mark.parametrize("image_format", ["PNG", "JPEG", "WEBP"])
async def test_ocr_with_mock_succeeds_for_supported_formats(
    ai_client: httpx.AsyncClient,
    db: AsyncEngine,
    image_format: str,
) -> None:
    headers = await auth_headers(ai_client)
    mock = await _add_mock(ai_client, headers)
    raw = _image_bytes(image_format)

    response = await ai_client.post("/v1/ai/ocr", json=_ocr_body(raw), headers=headers)

    assert response.status_code == 200, response.text
    body = response.json()
    assert body["merchant"] == "Mock Merchant"
    assert body["date"] == "2026-01-15"
    assert body["amount_minor"] == 1250
    assert body["currency"] == "EUR"
    assert body["provider"] == "mock"
    assert body["model"] == "mock-1"
    assert body["usage"]["input_tokens"] > 0
    assert body["usage"]["total_tokens"] > 0
    assert body["usage"]["estimated_cost_micros"] == 0
    assert base64.b64encode(raw).decode("ascii") not in response.text
    assert "base64" not in response.text
    rows = await _usage_rows(db)
    assert len(rows) == 1
    assert rows[0].kind == "ocr"
    assert rows[0].provider == "mock"
    assert rows[0].provider_id == UUID(mock["id"])
    assert rows[0].total_tokens == body["usage"]["total_tokens"]
    assert rows[0].cost_micros == 0
    providers = (await ai_client.get("/v1/ai/providers", headers=headers)).json()
    assert providers[0]["last_used_at"] is not None
    assert providers[0]["last_error"] is None
    assert (await ai_client.get("/v1/imports", headers=headers)).json() == []


async def test_ocr_without_vision_provider_is_typed(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    headers = await auth_headers(client)
    response = await client.post("/v1/ai/ocr", json=_ocr_body(_image_bytes()), headers=headers)
    assert response.status_code == 503, response.text
    error = response.json()["error"]
    assert error["code"] == "ai_unavailable"
    assert "vision" in error["message"]
    assert error["details"]["reason"] == "no_vision_provider"
    assert await _usage_rows(db) == []


async def test_ocr_with_disabled_provider_is_typed(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    headers = await auth_headers(client)
    await _add_mock(client, headers, enabled=False)
    response = await client.post("/v1/ai/ocr", json=_ocr_body(_image_bytes()), headers=headers)
    assert response.status_code == 503, response.text
    error = response.json()["error"]
    assert error["code"] == "ai_unavailable"
    assert "vision" in error["message"]
    assert await _usage_rows(db) == []


async def test_ocr_non_vision_provider_is_typed_and_explicit_mock_works(
    ai_client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(ai_client)
    deepseek = await _add_real_provider(
        ai_client,
        headers,
        provider="deepseek",
        model="deepseek-chat",
        api_key="sk-deepseek",
    )
    mock = await _add_mock(ai_client, headers)

    rejected = await ai_client.post(
        "/v1/ai/ocr",
        json=_ocr_body(_image_bytes(), provider_id=deepseek["id"]),
        headers=headers,
    )
    assert rejected.status_code == 400, rejected.text
    error = rejected.json()["error"]
    assert error["code"] == "unsupported_provider"
    assert "vision" in error["message"]
    assert error["details"]["provider"] == "deepseek"

    accepted = await ai_client.post(
        "/v1/ai/ocr",
        json=_ocr_body(_image_bytes(), provider_id=mock["id"]),
        headers=headers,
    )
    assert accepted.status_code == 200, accepted.text
    assert accepted.json()["provider"] == "mock"


async def test_ocr_missing_master_key_is_typed(
    make_app: Callable[..., FastAPI], db: AsyncEngine
) -> None:
    async with _client_for(make_app, master_key=None) as client:
        headers = await auth_headers(client)
        async with AsyncSession(db) as session:
            user = await session.scalar(select(User).where(User.email == "user@example.com"))
            assert user is not None
            session.add(
                AIProvider(
                    id=uuid7(),
                    user_id=user.id,
                    provider="openai",
                    model="gpt-4.1-mini",
                    base_url="https://api.openai.com/v1",
                    secret=b"opaque-encrypted-secret",
                    enabled=True,
                )
            )
            await session.commit()
        response = await client.post("/v1/ai/ocr", json=_ocr_body(_image_bytes()), headers=headers)
    assert response.status_code == 503, response.text
    error = response.json()["error"]
    assert error["code"] == "ai_unavailable"
    assert "FIN_MASTER_KEY" in error["message"]
    assert "opaque-encrypted-secret" not in response.text
    assert await _usage_rows(db) == []


async def test_call_provider_without_secret_is_missing_api_key() -> None:
    settings = Settings(
        database_url="postgresql+asyncpg://fin:fin@127.0.0.1:1/fin", master_key=TEST_MASTER_KEY
    )
    row = AIProvider(
        id=uuid7(),
        user_id=uuid7(),
        provider="openai",
        model="gpt-4.1-mini",
        base_url="https://api.openai.com/v1",
        secret=None,
        enabled=True,
    )
    with pytest.raises(AppError) as info:
        await _call_provider(
            settings,
            row,
            [],
            model=None,
            response_schema={"type": "object"},
            max_tokens=1,
        )
    assert info.value.code == ErrorCode.MISSING_API_KEY
    assert info.value.http_status == 503
    assert "no API key" in info.value.message


async def test_ocr_unreachable_provider_is_typed_and_redacted(
    ai_client: httpx.AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    headers = await auth_headers(ai_client)
    await _add_real_provider(
        ai_client,
        headers,
        api_key="sk-never-echo-this",
        base_url="http://127.0.0.1:1",
    )

    async def no_sleep(_seconds: float) -> None:
        return None

    monkeypatch.setattr("py_core.ai.adapters.base.asyncio.sleep", no_sleep)
    response = await ai_client.post("/v1/ai/ocr", json=_ocr_body(_image_bytes()), headers=headers)
    assert response.status_code == 502, response.text
    error = response.json()["error"]
    assert error["code"] == "network_error"
    assert error["details"]["provider"] == "openai"
    assert "sk-never-echo-this" not in response.text


def test_parse_receipt_accepts_fenced_json_and_rejects_invalid_payloads() -> None:
    parsed = parse_receipt(
        'Here it is: {"merchant": "Shop", "date": "2026-12-01", '
        '"amount_minor": 1234, "currency": "USD"}'
    )
    assert parsed.merchant == "Shop"
    assert parsed.date.isoformat() == "2026-12-01"
    assert parsed.amount_minor == 1234
    assert parsed.currency == "USD"
    assert parsed.direction == "expense"

    invalid = [
        "not json at all",
        '{"merchant": "Shop", "date": "2026-12-01", "amount_minor": 1234}',
        '{"merchant": "Shop", "date": "2026-12-01", "amount_minor": "12.34", "currency": "USD"}',
        '{"merchant": "Shop", "date": "01/12/2026", "amount_minor": 1234, "currency": "USD"}',
        '{"merchant": "Shop", "date": "2026-12-01", "amount_minor": 1234, "currency": "usd"}',
        '{"merchant": "  ", "date": "2026-12-01", "amount_minor": 1234, "currency": "USD"}',
        '{"merchant": "Shop", "date": "2026-12-01", "amount_minor": 1234, '
        '"currency": "USD", "extra": true}',
    ]
    for text in invalid:
        with pytest.raises(AppError) as info:
            parse_receipt(text)
        assert info.value.code == ErrorCode.AI_INVALID_RESPONSE
        assert info.value.http_status == 502
        assert info.value.message == "the AI provider returned an invalid receipt"
        assert text not in str(info.value.to_dict())


async def test_ocr_malformed_model_output_is_typed_and_records_usage(
    ai_client: httpx.AsyncClient,
    db: AsyncEngine,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    headers = await auth_headers(ai_client)
    await _add_real_provider(ai_client, headers)

    async def malformed(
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
            text="not json at all",
            usage=Usage(input_tokens=10, output_tokens=5, total_tokens=15),
            finish_reason="stop",
        )

    monkeypatch.setattr(ai_gateway, "_call_provider", malformed)
    response = await ai_client.post("/v1/ai/ocr", json=_ocr_body(_image_bytes()), headers=headers)
    assert response.status_code == 502, response.text
    error = response.json()["error"]
    assert error["code"] == "ai_invalid_response"
    assert error["message"] == "the AI provider returned an invalid receipt"
    assert "not json at all" not in response.text
    rows = await _usage_rows(db)
    assert len(rows) == 1
    assert rows[0].kind == "ocr"
    assert rows[0].total_tokens == 15


async def test_ocr_real_provider_call_uses_image_schema_cost_and_ledger(
    ai_client: httpx.AsyncClient,
    db: AsyncEngine,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    headers = await auth_headers(ai_client)
    await _add_real_provider(ai_client, headers)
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
        captured.append(
            {
                "messages": messages,
                "response_schema": response_schema,
                "max_tokens": max_tokens,
            }
        )
        return ChatResponse(
            provider=row.provider,
            model=model or row.model,
            text=json.dumps(
                {
                    "merchant": "Cafe Central",
                    "date": "2026-12-02",
                    "amount_minor": 450,
                    "currency": "USD",
                }
            ),
            usage=Usage(input_tokens=1000, output_tokens=1000, total_tokens=2000),
            finish_reason="stop",
        )

    monkeypatch.setattr(ai_gateway, "_call_provider", fake)
    raw = _jpeg_with_exif()
    response = await ai_client.post("/v1/ai/ocr", json=_ocr_body(raw), headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["merchant"] == "Cafe Central"
    assert body["date"] == "2026-12-02"
    assert body["amount_minor"] == 450
    assert body["currency"] == "USD"
    assert body["direction"] == "expense"
    assert body["provider"] == "openai"
    assert body["model"] == "gpt-4.1-mini"
    assert body["usage"]["estimated_cost_micros"] == 2000
    assert len(captured) == 1
    request_messages = captured[0]["messages"]
    images = [image for message in request_messages for image in message.images]
    assert len(images) == 1
    assert images[0].mime == "image/jpeg"
    assert b"Exif" not in base64.b64decode(images[0].data_base64)
    schema = captured[0]["response_schema"]
    assert set(schema["required"]) == {
        "merchant",
        "date",
        "amount_minor",
        "currency",
        "direction",
    }
    assert schema["properties"]["currency"]["pattern"] == r"^[A-Z0-9]{3,10}$"
    rows = await _usage_rows(db)
    assert len(rows) == 1
    assert rows[0].kind == "ocr"
    assert rows[0].provider == "openai"
    assert rows[0].cost_micros == 2000


async def test_ocr_per_request_cost_cap_rejects_before_provider_call(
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

        async def spy(
            settings: Any,
            row: Any,
            messages: Any,
            *,
            model: Any,
            response_schema: Any,
            max_tokens: Any,
        ) -> ChatResponse:
            calls.append(1)
            raise AssertionError("provider must not be called when the cap is exceeded")

        monkeypatch.setattr(ai_gateway, "_call_provider", spy)
        response = await client.post("/v1/ai/ocr", json=_ocr_body(_image_bytes()), headers=headers)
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


async def test_ocr_returns_rule_category_and_duplicate_transactions(
    ai_client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(ai_client, email="ocr-suggest@example.com")
    account = await create_account(ai_client, headers)
    category = await create_category(ai_client, headers, name="Groceries")
    existing = await create_transaction(
        ai_client,
        headers,
        account["id"],
        date="2026-01-15",
        amount_minor=-1250,
        counterparty="Mock Merchant",
    )
    patched = await ai_client.patch(
        f"/v1/transactions/{existing['id']}",
        json={"category_id": category["id"]},
        headers=headers,
    )
    assert patched.status_code == 200
    await _add_mock(ai_client, headers)

    response = await ai_client.post("/v1/ai/ocr", json=_ocr_body(_image_bytes()), headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["suggested_category_id"] == category["id"]
    assert body["suggested_category_name"] == "Groceries"
    assert body["suggested_category_source"] == "rule"
    assert body["suggested_category_confidence"] == 95
    assert [item["id"] for item in body["duplicate_transactions"]] == [existing["id"]]


async def test_ocr_returns_income_direction_for_received_transfer(
    ai_client: httpx.AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    headers = await auth_headers(ai_client, email="ocr-income@example.com")
    account = await create_account(ai_client, headers, name="Wallet", currency="USD")
    existing = await create_transaction(
        ai_client,
        headers,
        account["id"],
        date="2026-12-24",
        amount_minor=15000,
        currency="USD",
        counterparty="Maria Perez",
    )
    await _add_real_provider(ai_client, headers)

    async def fake(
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
            text=json.dumps(
                {
                    "merchant": "Maria Perez",
                    "date": "2026-12-24",
                    "amount_minor": 15000,
                    "currency": "USD",
                    "direction": "income",
                }
            ),
            usage=Usage(input_tokens=10, output_tokens=5, total_tokens=15),
            finish_reason="stop",
        )

    monkeypatch.setattr(ai_gateway, "_call_provider", fake)
    response = await ai_client.post("/v1/ai/ocr", json=_ocr_body(_image_bytes()), headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["direction"] == "income"
    assert body["merchant"] == "Maria Perez"
    assert body["amount_minor"] == 15000
    assert [item["id"] for item in body["duplicate_transactions"]] == [existing["id"]]
