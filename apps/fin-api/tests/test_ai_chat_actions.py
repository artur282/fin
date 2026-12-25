"""AI Ask chat: attachments, history, draft actions and formatted context."""

from __future__ import annotations

import base64
import io
import json
from collections.abc import AsyncIterator, Callable
from typing import Any
from uuid import uuid4

import httpx
import pytest
from fastapi import FastAPI
from PIL import Image
from py_core.ai.types import ChatResponse, Usage
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import getSampleStyleSheet
from reportlab.platypus import Paragraph, SimpleDocTemplate
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncEngine, AsyncSession

from fin_api.models import AIUsage, PlannedEvent
from fin_api.services import ai_gateway
from tests.helpers import (
    auth_headers,
    create_account,
    create_category,
    create_transaction,
)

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
        json={"provider": "openai", "model": "gpt-4.1-mini", "api_key": "sk-test"},
        headers=headers,
    )
    assert response.status_code == 201, response.text


def _png() -> bytes:
    image = Image.new("RGB", (16, 12), color=(20, 120, 200))
    buffer = io.BytesIO()
    image.save(buffer, format="PNG")
    return buffer.getvalue()


def _pdf_text(lines: list[str]) -> bytes:
    buffer = io.BytesIO()
    document = SimpleDocTemplate(buffer, pagesize=A4)
    style = getSampleStyleSheet()["BodyText"]
    document.build([Paragraph(line, style) for line in lines])
    return buffer.getvalue()


def _usage(total: int = 15) -> Usage:
    return Usage(input_tokens=total - 5, output_tokens=5, total_tokens=total)


def _action(
    *,
    kind: str = "create_transaction",
    direction: str = "expense",
    amount_minor: int = 1200,
    currency: str = "USD",
    account_id: str | None,
    date: str | None = "2026-12-24",
    counterparty: str | None = "Bodega",
    description: str | None = "Compra semanal",
    category_id: str | None = None,
    name: str | None = None,
    recurrence: str | None = None,
) -> dict[str, Any]:
    return {
        "kind": kind,
        "direction": direction,
        "amount_minor": amount_minor,
        "currency": currency,
        "account_id": account_id,
        "date": date,
        "counterparty": counterparty,
        "description": description,
        "category_id": category_id,
        "name": name,
        "recurrence": recurrence,
        "notes": None,
    }


async def test_ask_proposes_transaction_draft_and_never_writes(
    ai_client: httpx.AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    headers = await auth_headers(ai_client, email="chat-draft@example.com")
    account = await create_account(ai_client, headers, name="Wallet", currency="USD")
    category = await create_category(ai_client, headers, name="Comida", kind="expense")
    await _add_provider(ai_client, headers)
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
        captured.append({"messages": messages, "schema": response_schema})
        return ChatResponse(
            provider=row.provider,
            model=model or row.model,
            text=json.dumps(
                {
                    "answer": "Preparé el borrador del gasto en Bodega por 12.00 USD.",
                    "insufficient_data": False,
                    "citations": {"transaction_ids": [], "aggregate_ids": []},
                    "tool_calls": [],
                    "proposed_actions": [
                        _action(account_id=account["id"], category_id=category["id"])
                    ],
                }
            ),
            usage=_usage(),
            finish_reason="stop",
        )

    monkeypatch.setattr(ai_gateway, "_call_provider", fake)
    response = await ai_client.post(
        "/v1/ai/ask",
        json={"question": "Registrá un gasto de $12 en Bodega el 24 de diciembre"},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["insufficient_data"] is False
    assert body["context_summary"].endswith("1 draft proposed.")
    assert len(body["proposed_actions"]) == 1
    draft = body["proposed_actions"][0]
    assert draft["kind"] == "create_transaction"
    assert draft["direction"] == "expense"
    assert draft["amount_minor"] == -1200
    assert draft["amount_formatted"] == "-12.00 USD"
    assert draft["account_id"] == account["id"]
    assert draft["account_name"] == "Wallet"
    assert draft["category_id"] == category["id"]
    assert draft["category_name"] == "Comida"
    assert draft["date"] == "2026-12-24"
    assert draft["duplicate_transactions"] == []

    schema = captured[0]["schema"]
    assert "proposed_actions" in schema["required"]
    assert set(schema["properties"]["proposed_actions"]["items"]["required"]) >= {
        "kind",
        "direction",
        "amount_minor",
        "currency",
        "account_id",
        "date",
    }
    assert "proposed_actions" in captured[0]["messages"][0].content

    # Nothing was written by the model/API: the draft only lives in the response.
    listed = await ai_client.get("/v1/transactions", headers=headers)
    assert listed.json()["items"] == []


async def test_ask_validates_drafts_flags_duplicates_and_proposes_recurring_events(
    ai_client: httpx.AsyncClient, db: AsyncEngine, monkeypatch: pytest.MonkeyPatch
) -> None:
    headers = await auth_headers(ai_client, email="chat-validate@example.com")
    account = await create_account(ai_client, headers, name="Wallet", currency="USD")
    existing = await create_transaction(
        ai_client,
        headers,
        account["id"],
        date="2026-12-24",
        amount_minor=-1200,
        currency="USD",
        counterparty="Bodega",
    )
    await _add_provider(ai_client, headers)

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
                    "answer": "Tengo dos borradores para revisar.",
                    "insufficient_data": False,
                    "citations": {"transaction_ids": [], "aggregate_ids": []},
                    "tool_calls": [],
                    "proposed_actions": [
                        _action(account_id=account["id"]),
                        # No EUR account exists: this draft must be dropped.
                        _action(
                            account_id=str(uuid4()),
                            currency="EUR",
                            amount_minor=500,
                            counterparty="Unknown",
                        ),
                        _action(
                            kind="create_planned_event",
                            direction="income",
                            amount_minor=50000,
                            account_id=account["id"],
                            date="2027-01-01",
                            counterparty=None,
                            description="Sueldo mensual",
                            name="Sueldo",
                            recurrence="monthly",
                        ),
                    ],
                }
            ),
            usage=_usage(),
            finish_reason="stop",
        )

    monkeypatch.setattr(ai_gateway, "_call_provider", fake)
    response = await ai_client.post(
        "/v1/ai/ask",
        json={"question": "Registrá el gasto de Bodega y mi sueldo mensual"},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    actions = response.json()["proposed_actions"]
    assert len(actions) == 2
    assert actions[0]["kind"] == "create_transaction"
    assert [item["id"] for item in actions[0]["duplicate_transactions"]] == [existing["id"]]
    planned = actions[1]
    assert planned["kind"] == "create_planned_event"
    assert planned["direction"] == "income"
    assert planned["amount_minor"] == 50000
    assert planned["amount_formatted"] == "500.00 USD"
    assert planned["name"] == "Sueldo"
    assert planned["recurrence"] == "monthly"
    assert planned["date"] == "2027-01-01"

    async with AsyncSession(db) as session:
        events = list(await session.scalars(select(PlannedEvent)))
        assert events == []
    listed = await ai_client.get("/v1/transactions", headers=headers)
    assert len(listed.json()["items"]) == 1


async def test_ask_sends_history_and_income_transfer_attachment_facts(
    ai_client: httpx.AsyncClient,
    db: AsyncEngine,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    headers = await auth_headers(ai_client, email="chat-image@example.com")
    wallet = await create_account(ai_client, headers, name="Wallet", currency="USD")
    ves_account = await create_account(ai_client, headers, name="BCV", currency="VES")
    await create_transaction(
        ai_client,
        headers,
        ves_account["id"],
        date="2026-12-12",
        amount_minor=-1540000,
        currency="VES",
        counterparty="Mercado BCV",
    )
    await _add_provider(ai_client, headers)
    calls: list[dict[str, Any]] = []

    async def fake(
        settings: Any,
        row: Any,
        messages: Any,
        *,
        model: Any,
        response_schema: Any,
        max_tokens: Any,
    ) -> ChatResponse:
        calls.append({"messages": messages, "schema": response_schema})
        if any(message.images for message in messages):
            return ChatResponse(
                provider=row.provider,
                model=model or row.model,
                text=json.dumps(
                    {
                        "merchant": "BANCO DE VENEZUELA",
                        "date": "2026-12-24",
                        "amount_minor": 15000,
                        "currency": "USD",
                        "direction": "income",
                    }
                ),
                usage=_usage(20),
                finish_reason="stop",
            )
        return ChatResponse(
            provider=row.provider,
            model=model or row.model,
            text=json.dumps(
                {
                    "answer": "Preparé el ingreso por la transferencia recibida.",
                    "insufficient_data": False,
                    "citations": {"transaction_ids": [], "aggregate_ids": []},
                    "tool_calls": [],
                    "proposed_actions": [
                        _action(
                            direction="income",
                            amount_minor=15000,
                            account_id=wallet["id"],
                            date="2026-12-24",
                            counterparty="Maria Perez",
                            description="Transferencia recibida",
                        )
                    ],
                }
            ),
            usage=_usage(30),
            finish_reason="stop",
        )

    monkeypatch.setattr(ai_gateway, "_call_provider", fake)
    response = await ai_client.post(
        "/v1/ai/ask",
        json={
            "question": "Registrá esta transferencia recibida como ingreso",
            "history": [
                {"role": "user", "content": "Hola"},
                {"role": "assistant", "content": "Hola, ¿qué querés registrar?"},
            ],
            "attachments": [
                {
                    "filename": "transfer.png",
                    "media_type": "image/png",
                    "data_base64": base64.b64encode(_png()).decode("ascii"),
                }
            ],
        },
        headers=headers,
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert len(body["proposed_actions"]) == 1
    action = body["proposed_actions"][0]
    assert action["direction"] == "income"
    assert action["amount_minor"] == 15000
    assert action["amount_formatted"] == "150.00 USD"
    assert action["account_id"] == wallet["id"]

    assert len(calls) == 2
    ocr_messages = calls[0]["messages"]
    assert sum(len(message.images) for message in ocr_messages) == 1
    ask_messages = calls[1]["messages"]
    assert [message.role.value for message in ask_messages[:4]] == [
        "system",
        "user",
        "assistant",
        "user",
    ]
    assert ask_messages[1].content == "Hola"
    assert ask_messages[2].content == "Hola, ¿qué querés registrar?"
    payload = json.loads(ask_messages[3].content)
    attachments = payload["data"]["attachments"]
    assert attachments[0]["direction"] == "income"
    assert attachments[0]["amount_formatted"] == "150.00 USD"
    assert attachments[0]["merchant"] == "BANCO DE VENEZUELA"
    assert attachments[0]["duplicate_transactions"] == []
    serialized = json.dumps(payload["data"])
    assert "-15,400.00 VES" in serialized
    assert "-15,400.00 VES" in json.dumps(payload)
    assert "categories" in payload["data"]
    assert payload["data"]["accounts"][0]["balance_formatted"] == "0.00 USD"

    async with AsyncSession(db) as session:
        usages = list(await session.scalars(select(AIUsage).order_by(AIUsage.created_at)))
    assert sorted(row.kind for row in usages) == ["ask", "ocr"]


async def test_ask_accepts_pdf_text_attachment(
    ai_client: httpx.AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    headers = await auth_headers(ai_client, email="chat-pdf@example.com")
    await create_account(ai_client, headers, name="Wallet", currency="USD")
    await _add_provider(ai_client, headers)
    captured: list[Any] = []

    async def fake(
        settings: Any,
        row: Any,
        messages: Any,
        *,
        model: Any,
        response_schema: Any,
        max_tokens: Any,
    ) -> ChatResponse:
        captured.append(messages)
        return ChatResponse(
            provider=row.provider,
            model=model or row.model,
            text=json.dumps(
                {
                    "answer": "El comprobante muestra una transferencia recibida de 150.00 USD.",
                    "insufficient_data": False,
                    "citations": {"transaction_ids": [], "aggregate_ids": ["month.income"]},
                    "tool_calls": [],
                    "proposed_actions": [],
                }
            ),
            usage=_usage(),
            finish_reason="stop",
        )

    monkeypatch.setattr(ai_gateway, "_call_provider", fake)
    pdf = _pdf_text(
        [
            "Transferencia recibida",
            "De: Maria Perez",
            "Monto: + USD 150.00",
            "Fecha: 24/12/2026",
        ]
    )
    response = await ai_client.post(
        "/v1/ai/ask",
        json={
            "question": "¿Qué dice este PDF?",
            "attachments": [
                {
                    "filename": "transferencia.pdf",
                    "media_type": "application/pdf",
                    "data_base64": base64.b64encode(pdf).decode("ascii"),
                }
            ],
        },
        headers=headers,
    )
    assert response.status_code == 200, response.text
    payload = json.loads(captured[0][-1].content)
    attachment = payload["data"]["attachments"][0]
    assert attachment["filename"] == "transferencia.pdf"
    assert attachment["kind"] == "pdf"
    assert "Transferencia recibida" in attachment["text"]
    assert "Maria Perez" in attachment["text"]


async def test_ask_attachment_validation_errors(
    ai_client: httpx.AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    headers = await auth_headers(ai_client, email="chat-invalid@example.com")
    await create_account(ai_client, headers, name="Wallet", currency="USD")
    await _add_provider(ai_client, headers)

    async def must_not_call(*args: Any, **kwargs: Any) -> ChatResponse:
        raise AssertionError("provider must not be called for invalid attachments")

    monkeypatch.setattr(ai_gateway, "_call_provider", must_not_call)

    bad_base64 = await ai_client.post(
        "/v1/ai/ask",
        json={
            "question": "analizá",
            "attachments": [
                {"filename": "x.png", "media_type": "image/png", "data_base64": "not-base64!!"}
            ],
        },
        headers=headers,
    )
    assert bad_base64.status_code == 400, bad_base64.text
    assert bad_base64.json()["error"]["code"] == "invalid_input"

    not_pdf = await ai_client.post(
        "/v1/ai/ask",
        json={
            "question": "analizá",
            "attachments": [
                {
                    "filename": "x.pdf",
                    "media_type": "application/pdf",
                    "data_base64": base64.b64encode(b"plain text").decode("ascii"),
                }
            ],
        },
        headers=headers,
    )
    assert not_pdf.status_code == 400, not_pdf.text
    assert not_pdf.json()["error"]["message"] == "attachment is not a PDF"

    too_many = await ai_client.post(
        "/v1/ai/ask",
        json={
            "question": "analizá",
            "attachments": [
                {
                    "filename": f"{index}.png",
                    "media_type": "image/png",
                    "data_base64": base64.b64encode(_png()).decode("ascii"),
                }
                for index in range(5)
            ],
        },
        headers=headers,
    )
    assert too_many.status_code == 400

    empty = await ai_client.post("/v1/ai/ask", json={}, headers=headers)
    assert empty.status_code == 400
