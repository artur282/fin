"""AI Ask chat: attachments, history, draft actions and formatted context."""

from __future__ import annotations

import base64
import io
import json
from collections.abc import AsyncIterator, Callable
from datetime import date, timedelta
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

from fin_api.models import (
    AIUsage,
    FxRate,
    Investment,
    PlannedEvent,
    PlanningSettings,
    Reminder,
    User,
)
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
    period: str | None = None,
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
        "period": period,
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


async def test_ask_accepts_text_and_markdown_attachments(
    ai_client: httpx.AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    headers = await auth_headers(ai_client, email="chat-text@example.com")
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
                    "answer": "Resumen de los archivos listo.",
                    "insufficient_data": False,
                    "citations": {"transaction_ids": [], "aggregate_ids": ["month.net"]},
                    "tool_calls": [],
                    "proposed_actions": [],
                }
            ),
            usage=_usage(),
            finish_reason="stop",
        )

    monkeypatch.setattr(ai_gateway, "_call_provider", fake)
    markdown_text = "# Plan\n\n- Ahorro 20%\n"
    notes_text = "Notas de la transferencia"
    response = await ai_client.post(
        "/v1/ai/ask",
        json={
            "question": "Resumí los archivos",
            "attachments": [
                {
                    "filename": "plan.md",
                    "media_type": "text/markdown",
                    "data_base64": base64.b64encode(markdown_text.encode()).decode("ascii"),
                },
                {
                    "filename": "notas.txt",
                    "media_type": "text/plain",
                    "data_base64": base64.b64encode(notes_text.encode()).decode("ascii"),
                },
            ],
        },
        headers=headers,
    )
    assert response.status_code == 200, response.text
    payload = json.loads(captured[0][-1].content)
    facts = payload["data"]["attachments"]
    assert [fact["filename"] for fact in facts] == ["plan.md", "notas.txt"]
    assert [fact["kind"] for fact in facts] == ["markdown", "text"]
    assert facts[0]["text"] == markdown_text.strip()
    assert facts[1]["text"] == notes_text
    assert facts[0]["truncated"] is False
    assert facts[0]["chars"] == len(markdown_text.strip())


async def test_ask_rejects_invalid_text_attachment(
    ai_client: httpx.AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    headers = await auth_headers(ai_client, email="chat-bad-text@example.com")
    await _add_provider(ai_client, headers)

    async def must_not_call(*args: Any, **kwargs: Any) -> ChatResponse:
        raise AssertionError("provider must not be called for invalid attachments")

    monkeypatch.setattr(ai_gateway, "_call_provider", must_not_call)
    invalid_utf8 = await ai_client.post(
        "/v1/ai/ask",
        json={
            "question": "Leé este archivo",
            "attachments": [
                {
                    "filename": "bad.txt",
                    "media_type": "text/plain",
                    "data_base64": base64.b64encode(b"\xff\xfe").decode("ascii"),
                }
            ],
        },
        headers=headers,
    )
    assert invalid_utf8.status_code == 400, invalid_utf8.text
    assert invalid_utf8.json()["error"]["message"] == "attachment is not valid UTF-8 text"

    empty = await ai_client.post(
        "/v1/ai/ask",
        json={
            "question": "Leé este archivo",
            "attachments": [
                {
                    "filename": "empty.md",
                    "media_type": "text/markdown",
                    "data_base64": base64.b64encode(b"  \n\t ").decode("ascii"),
                }
            ],
        },
        headers=headers,
    )
    assert empty.status_code == 400, empty.text
    assert empty.json()["error"]["message"] == "attachment text is empty"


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


async def test_ask_finalizes_subscription_goal_and_budget_drafts(
    ai_client: httpx.AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    headers = await auth_headers(ai_client, email="chat-plan-drafts@example.com")
    account = await create_account(
        ai_client, headers, name="Wallet", currency="USD", opening_balance_minor=25000
    )
    category = await create_category(ai_client, headers, name="Comida", kind="expense")
    target_date = (date.today() + timedelta(days=180)).isoformat()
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
                    "answer": "Preparé los borradores.",
                    "insufficient_data": False,
                    "citations": {"transaction_ids": [], "aggregate_ids": []},
                    "tool_calls": [],
                    "proposed_actions": [
                        _action(
                            kind="create_subscription",
                            direction="expense",
                            amount_minor=1299,
                            currency="USD",
                            account_id=None,
                            date="2027-01-15",
                            counterparty="Netflix",
                            description=None,
                            name=None,
                            recurrence="monthly",
                        ),
                        _action(
                            kind="create_goal",
                            direction="expense",
                            amount_minor=200000,
                            currency="USD",
                            account_id=account["id"],
                            date=target_date,
                            counterparty=None,
                            description="Ahorro para vacaciones",
                            name="Vacation",
                        ),
                        _action(
                            kind="create_budget",
                            direction="expense",
                            amount_minor=50000,
                            currency="USD",
                            account_id=None,
                            date=None,
                            counterparty=None,
                            description=None,
                            category_id=category["id"],
                            name="Weekly food",
                            period="week",
                        ),
                    ],
                }
            ),
            usage=_usage(30),
            finish_reason="stop",
        )

    monkeypatch.setattr(ai_gateway, "_call_provider", fake)
    response = await ai_client.post(
        "/v1/ai/ask",
        json={"question": "Registrá Netflix, una meta y un presupuesto"},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    actions = response.json()["proposed_actions"]
    assert len(actions) == 3
    subscription, goal, budget = actions

    assert subscription["kind"] == "create_subscription"
    assert subscription["direction"] == "expense"
    assert subscription["amount_minor"] == -1299
    assert subscription["amount_formatted"] == "-12.99 USD"
    assert subscription["currency"] == "USD"
    assert subscription["account_id"] is None
    assert subscription["account_name"] is None
    assert subscription["date"] == "2027-01-15"
    assert subscription["counterparty"] == "Netflix"
    assert subscription["name"] == "Netflix"
    assert subscription["recurrence"] == "monthly"
    assert subscription["period"] is None
    assert subscription["duplicate_transactions"] == []

    assert goal["kind"] == "create_goal"
    assert goal["direction"] == "expense"
    assert goal["amount_minor"] == 200000
    assert goal["amount_formatted"] == "2,000.00 USD"
    assert goal["account_id"] == account["id"]
    assert goal["account_name"] == "Wallet"
    assert goal["date"] == target_date
    assert goal["counterparty"] is None
    assert goal["name"] == "Vacation"
    assert goal["recurrence"] is None
    assert goal["category_id"] is None

    assert budget["kind"] == "create_budget"
    assert budget["direction"] == "expense"
    assert budget["amount_minor"] == 50000
    assert budget["amount_formatted"] == "500.00 USD"
    assert budget["period"] == "week"
    assert budget["category_id"] == category["id"]
    assert budget["category_name"] == "Comida"
    assert budget["name"] == "Weekly food"
    assert budget["date"] is None
    assert budget["account_id"] is None
    assert budget["recurrence"] is None
    assert budget["duplicate_transactions"] == []

    schema = captured[0]["schema"]
    assert set(schema["properties"]["proposed_actions"]["items"]["properties"]["kind"]["enum"]) == {
        "create_transaction",
        "create_planned_event",
        "create_subscription",
        "create_goal",
        "create_budget",
        "create_account",
        "create_category",
    }
    assert "period" in schema["properties"]["proposed_actions"]["items"]["properties"]


async def test_ask_clamps_planning_draft_defaults_and_invalid_references(
    ai_client: httpx.AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    headers = await auth_headers(ai_client, email="chat-plan-edges@example.com")
    account = await create_account(ai_client, headers, name="Wallet", currency="USD")
    income_category = await create_category(ai_client, headers, name="Salary", kind="income")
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
                    "answer": "Preparé los borradores.",
                    "insufficient_data": False,
                    "citations": {"transaction_ids": [], "aggregate_ids": []},
                    "tool_calls": [],
                    "proposed_actions": [
                        _action(
                            kind="create_subscription",
                            direction="income",
                            amount_minor=5000,
                            currency="USD",
                            account_id=None,
                            date="2027-01-15",
                            counterparty="Employer",
                            name=None,
                            recurrence="none",
                        ),
                        _action(
                            kind="create_goal",
                            direction="expense",
                            amount_minor=100000,
                            currency="EUR",
                            account_id=account["id"],
                            date="2027-06-01",
                            counterparty=None,
                            description=None,
                            name="Trip",
                        ),
                        _action(
                            kind="create_budget",
                            direction="income",
                            amount_minor=25000,
                            currency="USD",
                            account_id=None,
                            date=None,
                            counterparty=None,
                            description=None,
                            category_id=income_category["id"],
                            name="Budget",
                            period=None,
                        ),
                    ],
                }
            ),
            usage=_usage(30),
            finish_reason="stop",
        )

    monkeypatch.setattr(ai_gateway, "_call_provider", fake)
    response = await ai_client.post(
        "/v1/ai/ask", json={"question": "Planificá mi mes"}, headers=headers
    )
    assert response.status_code == 200, response.text
    actions = response.json()["proposed_actions"]
    assert len(actions) == 3
    subscription, goal, budget = actions

    assert subscription["kind"] == "create_subscription"
    assert subscription["direction"] == "income"
    assert subscription["amount_minor"] == 5000
    assert subscription["amount_formatted"] == "50.00 USD"
    assert subscription["recurrence"] == "monthly"

    assert goal["kind"] == "create_goal"
    assert goal["amount_minor"] == 100000
    assert goal["amount_formatted"] == "1,000.00 EUR"
    assert goal["account_id"] is None
    assert goal["account_name"] is None

    assert budget["kind"] == "create_budget"
    assert budget["direction"] == "expense"
    assert budget["period"] == "month"
    assert budget["category_id"] is None
    assert budget["category_name"] is None


async def test_build_context_includes_goals_and_subscription_direction(
    ai_client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    headers = await auth_headers(ai_client, email="chat-plan-context@example.com")
    account = await create_account(
        ai_client, headers, name="Savings", currency="USD", opening_balance_minor=25000
    )
    target_date = (date.today() + timedelta(days=180)).isoformat()
    goal_response = await ai_client.post(
        "/v1/goals",
        json={
            "name": "Vacation",
            "target_minor": 200000,
            "currency": "USD",
            "target_date": target_date,
            "account_id": account["id"],
            "priority": 10,
        },
        headers=headers,
    )
    assert goal_response.status_code == 201, goal_response.text
    goal = goal_response.json()
    subscription_response = await ai_client.post(
        "/v1/subscriptions",
        json={
            "merchant": "Employer",
            "amount_minor": 100000,
            "currency": "USD",
            "cadence": "monthly",
            "next_renewal": (date.today() + timedelta(days=11)).isoformat(),
            "status": "confirmed",
            "direction": "income",
        },
        headers=headers,
    )
    assert subscription_response.status_code == 201, subscription_response.text

    async with AsyncSession(db) as session:
        user = await session.scalar(
            select(User).where(User.email == "chat-plan-context@example.com")
        )
        assert user is not None
        context, aggregates, _ = await ai_gateway.build_context(session, user)

    assert context["goals"] == [
        {
            "goal_id": goal["id"],
            "name": "Vacation",
            "target_minor": 200000,
            "target_formatted": "2,000.00 USD",
            "currency": "USD",
            "target_date": target_date,
            "priority": 10,
            "progress_minor": 25000,
            "progress_formatted": "250.00 USD",
        }
    ]
    assert aggregates[f"goal.{goal['id']}.progress"] == {
        "label": "Goal progress: Vacation",
        "amount_minor": 25000,
        "currency": "USD",
        "amount_formatted": "250.00 USD",
    }
    assert aggregates[f"goal.{goal['id']}.target"] == {
        "label": "Goal target: Vacation",
        "amount_minor": 200000,
        "currency": "USD",
        "amount_formatted": "2,000.00 USD",
    }
    assert context["subscriptions"][0]["direction"] == "income"


async def test_ask_proposes_create_account_and_category_drafts(
    ai_client: httpx.AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    headers = await auth_headers(ai_client, email="chat-create-drafts@example.com")
    await create_account(ai_client, headers, name="Wallet", currency="USD")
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
                    "answer": "Preparé el borrador de la cuenta en USDC y la categoría.",
                    "insufficient_data": False,
                    "citations": {"transaction_ids": [], "aggregate_ids": []},
                    "tool_calls": [],
                    "proposed_actions": [
                        {
                            **_action(
                                kind="create_account",
                                direction="income",
                                amount_minor=150000,
                                currency="usdc",
                                account_id=None,
                                date=None,
                                counterparty=None,
                                description="Ahorro en USDC",
                                name="Ahorro USDC",
                            ),
                            "account_type": "savings",
                        },
                        {
                            **_action(
                                kind="create_account",
                                direction="income",
                                amount_minor=0,
                                currency="BTC",
                                account_id=None,
                                date=None,
                                counterparty=None,
                                description=None,
                                name="Cartera BTC",
                            ),
                            "account_type": None,
                        },
                        {
                            **_action(
                                kind="create_category",
                                direction="expense",
                                amount_minor=0,
                                currency="USDC",
                                account_id=None,
                                date=None,
                                counterparty=None,
                                description=None,
                                name="Cripto",
                            ),
                            "bucket": "savings",
                        },
                        # No name: the draft must be dropped.
                        _action(
                            kind="create_account",
                            direction="income",
                            amount_minor=0,
                            currency="USDC",
                            account_id=None,
                            date=None,
                            counterparty=None,
                            description=None,
                            name=None,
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
        json={"question": "Registrá mi ahorro en USDC"},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    actions = response.json()["proposed_actions"]
    assert [item["kind"] for item in actions] == [
        "create_account",
        "create_account",
        "create_category",
    ]

    usdc = actions[0]
    assert usdc["direction"] == "income"
    assert usdc["amount_minor"] == 150000
    assert usdc["amount_formatted"] == "1,500.00 USDC"
    assert usdc["currency"] == "USDC"
    assert usdc["name"] == "Ahorro USDC"
    assert usdc["account_type"] == "savings"

    btc = actions[1]
    assert btc["amount_minor"] == 0
    assert btc["amount_formatted"] == "0.00 BTC"
    assert btc["account_type"] == "other"

    category = actions[2]
    assert category["direction"] == "expense"
    assert category["name"] == "Cripto"
    assert category["bucket"] == "savings"
    assert category["amount_minor"] == 0

    schema = captured[0]["schema"]
    kinds = schema["properties"]["proposed_actions"]["items"]["properties"]["kind"]["enum"]
    assert {"create_account", "create_category"} <= set(kinds)
    system_prompt = captured[0]["messages"][0].content
    assert "create_account" in system_prompt
    assert "USDC" in system_prompt
    assert "NOT a fixed list" in system_prompt

    # Nothing was written by the model/API: drafts live only in the response.
    accounts = await ai_client.get("/v1/accounts", headers=headers)
    assert [item["currency"] for item in accounts.json()] == ["USD"]


async def test_build_context_includes_whole_app_sections(
    ai_client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    headers = await auth_headers(ai_client, email="chat-whole-app@example.com")
    account = await create_account(ai_client, headers, name="Wallet", currency="USD")
    async with AsyncSession(db) as session:
        user = await session.scalar(select(User).where(User.email == "chat-whole-app@example.com"))
        assert user is not None
        user.base_currency = "USD"
        session.add(
            PlanningSettings(
                user_id=user.id,
                needs_pct=55,
                wants_pct=25,
                savings_pct=20,
                expected_monthly_income_minor=250000,
            )
        )
        session.add(
            PlannedEvent(
                user_id=user.id,
                name="Rent",
                date=date.today() + timedelta(days=5),
                direction="expense",
                amount_minor=80000,
                currency="USD",
                recurrence="monthly",
                account_id=account["id"],
            )
        )
        session.add(
            Investment(
                user_id=user.id,
                name="Index fund",
                symbol="VOO",
                asset_class="etf",
                invested_minor=100000,
                current_value_minor=110000,
                currency="USD",
            )
        )
        session.add(
            Reminder(
                user_id=user.id,
                title="Pay rent",
                due_date=date.today() + timedelta(days=2),
                cadence="monthly",
            )
        )
        session.add(
            FxRate(
                user_id=user.id,
                from_currency="USD",
                to_currency="USDC",
                rate_date=date.today(),
                rate_micros=1_000_000,
                source="manual",
            )
        )
        await session.flush()

        context, _, _ = await ai_gateway.build_context(session, user)

    assert context["planning"] == {
        "needs_pct": 55,
        "wants_pct": 25,
        "savings_pct": 20,
        "expected_monthly_income_minor": 250000,
        "expected_monthly_income_formatted": "2,500.00 USD",
    }
    assert context["planned_events"][0]["name"] == "Rent"
    assert context["planned_events"][0]["amount_formatted"] == "800.00 USD"
    assert context["planned_events"][0]["recurrence"] == "monthly"
    assert context["investments"][0]["name"] == "Index fund"
    assert context["investments"][0]["current_value_formatted"] == "1,100.00 USD"
    assert context["reminders"][0]["title"] == "Pay rent"
    assert context["fx_rates"][0]["from_currency"] == "USD"
    assert context["fx_rates"][0]["to_currency"] == "USDC"
