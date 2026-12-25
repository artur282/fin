"""Tests for the financial framework features (issue #82)."""

from __future__ import annotations

from datetime import date, timedelta

import pytest

from .helpers import auth_headers as _auth_headers
from .helpers import create_account as _create_account
from .helpers import create_category as _create_category
from .helpers import create_transaction as _create_transaction


async def auth_headers(client, email: str, password: str = "password123"):
    return await _auth_headers(client, email=email, password=password)


async def create_account(client, headers, payload: dict):
    return await _create_account(client, headers, **payload)


async def create_category(client, headers, payload: dict):
    return await _create_category(client, headers, **payload)


async def create_transaction(client, headers, account_id: str, payload: dict):
    return await _create_transaction(client, headers, account_id, **payload)


def _iso(offset: int = 0) -> str:
    return (date.today() + timedelta(days=offset)).isoformat()


@pytest.mark.asyncio
async def test_currency_codes_accept_stablecoins_and_reject_invalid(client):
    headers = await auth_headers(client, "usdc@example.com", "password123")
    account = await client.post(
        "/v1/accounts",
        headers=headers,
        json={"name": "Simple Earn", "type": "savings", "currency": "USDC"},
    )
    assert account.status_code == 201, account.text
    account_id = account.json()["id"]
    tx = await client.post(
        "/v1/transactions",
        headers=headers,
        json={
            "account_id": account_id,
            "date": "2026-12-10",
            "amount_minor": -1250,
            "currency": "USDC",
        },
    )
    assert tx.status_code == 201, tx.text
    fx = await client.post(
        "/v1/fx-rates",
        headers=headers,
        json={
            "from_currency": "VES",
            "to_currency": "USDT",
            "rate_date": "2026-12-10",
            "rate_micros": 934880,
        },
    )
    assert fx.status_code == 201, fx.text
    bad = await client.post(
        "/v1/accounts",
        headers=headers,
        json={"name": "Bad", "type": "cash", "currency": "12"},
    )
    assert bad.status_code == 400, bad.text
    bad2 = await client.post(
        "/v1/fx-rates",
        headers=headers,
        json={
            "from_currency": "TOOLONGCODE1",
            "to_currency": "EUR",
            "rate_date": "2026-12-10",
            "rate_micros": 1000000,
        },
    )
    assert bad2.status_code == 400, bad2.text


@pytest.mark.asyncio
async def test_transfer_creates_linked_transactions_and_excludes_reports(client):
    headers = await auth_headers(client, "transfer@example.com", "password123")
    eur = await create_account(
        client, headers, {"name": "BCV", "currency": "EUR", "opening_balance_minor": 100000}
    )
    usd = await create_account(client, headers, {"name": "USDT", "currency": "USD"})
    await client.post(
        "/v1/fx-rates",
        headers=headers,
        json={
            "from_currency": "EUR",
            "to_currency": "USD",
            "rate_date": "2026-12-01",
            "rate_micros": 1250000,
        },
    )
    response = await client.post(
        "/v1/transfers",
        headers=headers,
        json={
            "from_account_id": eur["id"],
            "to_account_id": usd["id"],
            "date": "2026-12-10",
            "amount_minor": 10000,
            "description": "Pase a USDT",
        },
    )
    assert response.status_code == 201, response.text
    transfer = response.json()
    assert transfer["rate_micros"] == 1250000
    assert transfer["to_amount_minor"] == 12500
    transfer_id = transfer["id"]

    tx_page = await client.get("/v1/transactions?limit=50", headers=headers)
    items = tx_page.json()["items"]
    linked = [t for t in items if t.get("transfer_id") == transfer_id]
    assert len(linked) == 2
    assert sorted(t["amount_minor"] for t in linked) == [-10000, 12500]

    balances = {
        row["account_id"]: row["balance_minor"]
        for row in (await client.get("/v1/accounts/balances", headers=headers)).json()
    }
    assert balances[eur["id"]] == 90000
    assert balances[usd["id"]] == 12500

    report = (
        await client.get("/v1/reports/monthly?month=2026-12&currency=EUR", headers=headers)
    ).json()
    assert report["income_minor"] == 0
    assert report["expenses_minor"] == 0

    # Cross-currency without to_amount_minor and without a rate fails cleanly.
    missing_rate = await client.post(
        "/v1/transfers",
        headers=headers,
        json={
            "from_account_id": eur["id"],
            "to_account_id": usd["id"],
            "date": "2026-02-01",
            "amount_minor": 5000,
        },
    )
    assert missing_rate.status_code == 400, missing_rate.text

    deleted = await client.delete(f"/v1/transfers/{transfer_id}", headers=headers)
    assert deleted.status_code == 204, deleted.text
    remaining = (await client.get("/v1/transactions?limit=50", headers=headers)).json()["items"]
    assert not [t for t in remaining if t.get("transfer_id") == transfer_id]
    balances = {
        row["account_id"]: row["balance_minor"]
        for row in (await client.get("/v1/accounts/balances", headers=headers)).json()
    }
    assert balances[eur["id"]] == 100000
    assert balances[usd["id"]] == 0


@pytest.mark.asyncio
async def test_planned_events_projection_settle_and_plan_vs_real(client):
    headers = await auth_headers(client, "plan@example.com", "password123")
    account = await create_account(client, headers, {"opening_balance_minor": 100000})
    income = await client.post(
        "/v1/planned-events",
        headers=headers,
        json={
            "name": "Moto",
            "date": _iso(5),
            "direction": "income",
            "amount_minor": 65000,
            "currency": "EUR",
            "scenario": "moto",
        },
    )
    assert income.status_code == 201, income.text
    event_id = income.json()["id"]
    expense = await client.post(
        "/v1/planned-events",
        headers=headers,
        json={
            "name": "Comida",
            "date": _iso(10),
            "direction": "expense",
            "amount_minor": 8000,
            "currency": "EUR",
        },
    )
    assert expense.status_code == 201, expense.text
    recurring = await client.post(
        "/v1/planned-events",
        headers=headers,
        json={
            "name": "Sueldo",
            "date": _iso(1),
            "direction": "income",
            "amount_minor": 50000,
            "currency": "EUR",
            "recurrence": "monthly",
            "include_in_projection": True,
        },
    )
    assert recurring.status_code == 201, recurring.text

    projection = await client.get(
        f"/v1/planning/projection?to={_iso(70)}&scenario=moto", headers=headers
    )
    assert projection.status_code == 200, projection.text
    body = projection.json()
    eur = next(c for c in body["currencies"] if c["currency"] == "EUR")
    assert eur["projected_minor"] == 100000 + 65000

    base_projection = await client.get(f"/v1/planning/projection?to={_iso(70)}", headers=headers)
    eur_base = next(c for c in base_projection.json()["currencies"] if c["currency"] == "EUR")
    assert eur_base["projected_minor"] >= 200000
    assert eur_base["projected_minor"] != eur["projected_minor"]

    pvr = await client.get(
        "/v1/planning/plan-vs-real?from=2026-12&to=2027-02&currency=EUR", headers=headers
    )
    assert pvr.status_code == 200, pvr.text
    rows = pvr.json()["rows"]
    assert len(rows) == 3
    assert all("planned_income_minor" in row for row in rows)

    patched = await client.patch(
        f"/v1/planned-events/{event_id}", headers=headers, json={"account_id": account["id"]}
    )
    assert patched.status_code == 200, patched.text
    settled = await client.post(f"/v1/planned-events/{event_id}/settle", headers=headers)
    assert settled.status_code == 200, settled.text
    assert settled.json()["event"]["status"] == "settled"
    again = await client.post(f"/v1/planned-events/{event_id}/settle", headers=headers)
    assert again.status_code == 409, again.text

    invalid = await client.post(
        "/v1/planned-events",
        headers=headers,
        json={
            "name": "Bad",
            "date": _iso(1),
            "direction": "expense",
            "amount_minor": 0,
            "currency": "EUR",
        },
    )
    assert invalid.status_code == 422 or invalid.status_code == 400


@pytest.mark.asyncio
async def test_budget_week_buckets_allocation_and_settings(client):
    headers = await auth_headers(client, "budget@example.com", "password123")
    account = await create_account(client, headers, {"opening_balance_minor": 0})
    groceries = await create_category(client, headers, {"name": "Mercado", "kind": "expense"})
    patched = await client.patch(
        f"/v1/categories/{groceries['id']}", headers=headers, json={"bucket": "needs"}
    )
    assert patched.status_code == 200, patched.text
    assert patched.json()["bucket"] == "needs"

    income_cat = await create_category(client, headers, {"name": "Sueldo", "kind": "income"})
    await create_transaction(
        client,
        headers,
        account["id"],
        {
            "date": "2026-12-05",
            "amount_minor": 100000,
            "category_id": income_cat["id"],
        },
    )
    await create_transaction(
        client,
        headers,
        account["id"],
        {
            "date": "2026-12-06",
            "amount_minor": -20000,
            "category_id": groceries["id"],
        },
    )
    bucket_budget = await client.post(
        "/v1/budgets",
        headers=headers,
        json={
            "category_id": groceries["id"],
            "period": "week",
            "amount_minor": 15000,
            "currency": "EUR",
        },
    )
    assert bucket_budget.status_code == 201, bucket_budget.text
    status = await client.get("/v1/budgets/status?month=2026-12&period=week", headers=headers)
    assert status.status_code == 200, status.text
    assert len(status.json()) == 1
    assert status.json()[0]["window_end"] > status.json()[0]["window_start"]

    settings = await client.get("/v1/planning/settings", headers=headers)
    assert settings.status_code == 200, settings.text
    assert settings.json()["needs_pct"] == 50
    bad_settings = await client.patch(
        "/v1/planning/settings",
        headers=headers,
        json={"needs_pct": 60, "wants_pct": 30, "savings_pct": 20},
    )
    assert bad_settings.status_code == 400, bad_settings.text
    updated = await client.patch(
        "/v1/planning/settings",
        headers=headers,
        json={
            "needs_pct": 60,
            "wants_pct": 20,
            "savings_pct": 20,
            "expected_monthly_income_minor": 120000,
        },
    )
    assert updated.status_code == 200, updated.text

    allocation = await client.get(
        "/v1/planning/allocation?month=2026-12&currency=EUR", headers=headers
    )
    assert allocation.status_code == 200, allocation.text
    body = allocation.json()
    assert body["needs"]["spent_minor"] == 20000
    assert body["needs"]["target_minor"] == 60000
    assert body["pocket_minor"] >= 0


@pytest.mark.asyncio
async def test_goal_priority_metrics_and_milestones(client):
    headers = await auth_headers(client, "goal@example.com", "password123")
    account = await create_account(client, headers, {"opening_balance_minor": 50000})
    goal = await client.post(
        "/v1/goals",
        headers=headers,
        json={
            "name": "Mudanza",
            "target_minor": 120000,
            "currency": "EUR",
            "target_date": _iso(180),
            "account_id": account["id"],
            "priority": 10,
        },
    )
    assert goal.status_code == 201, goal.text
    goal_body = goal.json()
    assert goal_body["priority"] == 10
    assert goal_body["progress_minor"] == 50000
    assert goal_body["months_left"] >= 5
    assert goal_body["required_monthly_minor"] > 0
    assert "buffer_minor" in goal_body

    first = await client.post(
        f"/v1/goals/{goal_body['id']}/milestones",
        headers=headers,
        json={"name": "Primer hito", "target_minor": 30000},
    )
    assert first.status_code == 201, first.text
    assert first.json()["reached"] is True
    second = await client.post(
        f"/v1/goals/{goal_body['id']}/milestones",
        headers=headers,
        json={"name": "Segundo hito", "target_minor": 80000, "target_date": _iso(120)},
    )
    assert second.status_code == 201, second.text
    assert second.json()["reached"] is False
    listed = await client.get(f"/v1/goals/{goal_body['id']}/milestones", headers=headers)
    assert listed.status_code == 200
    assert len(listed.json()) == 2
    patched = await client.patch(
        f"/v1/goals/{goal_body['id']}",
        headers=headers,
        json={"priority": 5},
    )
    assert patched.status_code == 200 and patched.json()["priority"] == 5


@pytest.mark.asyncio
async def test_runway_reminders_and_investments(client):
    headers = await auth_headers(client, "runway@example.com", "password123")
    account = await create_account(client, headers, {"opening_balance_minor": 300000})
    cat = await create_category(client, headers, {"name": "Casa", "kind": "expense"})
    await client.patch(f"/v1/categories/{cat['id']}", headers=headers, json={"bucket": "needs"})
    for month in ("2026-10", "2026-11", "2026-12"):
        await create_transaction(
            client,
            headers,
            account["id"],
            {
                "date": f"{month}-05",
                "amount_minor": -30000,
                "category_id": cat["id"],
            },
        )
    runway = await client.get("/v1/planning/runway?currency=EUR", headers=headers)
    assert runway.status_code == 200, runway.text
    data = runway.json()
    assert data["monthly_essential_minor"] == 30000
    assert data["target_6_months_minor"] == 180000
    assert data["total_assets_minor"] == 300000 - 90000
    assert data["months_covered"] == 7.0

    reminder = await client.post(
        "/v1/reminders",
        headers=headers,
        json={"title": "Auditar suscripciones", "due_date": _iso(10), "cadence": "quarterly"},
    )
    assert reminder.status_code == 201, reminder.text
    reminder_id = reminder.json()["id"]
    completed = await client.post(f"/v1/reminders/{reminder_id}/complete", headers=headers)
    assert completed.status_code == 200, completed.text
    payload = completed.json()
    assert payload["due_date"] > _iso(10)
    assert payload["completed_at"] is None

    investment = await client.post(
        "/v1/investments",
        headers=headers,
        json={
            "name": "MSCI World",
            "asset_class": "fund",
            "invested_minor": 10000,
            "current_value_minor": 12500,
            "currency": "EUR",
        },
    )
    assert investment.status_code == 201, investment.text
    listed = await client.get("/v1/investments", headers=headers)
    assert listed.status_code == 200
    body = listed.json()
    assert body["items"][0]["gain_minor"] == 2500
    assert body["totals"][0]["gain_minor"] == 2500


@pytest.mark.asyncio
async def test_fx_source_allows_distinct_sources_same_pair_and_date(client):
    headers = await auth_headers(client, "fxs@example.com", "password123")
    base = {
        "from_currency": "EUR",
        "to_currency": "USD",
        "rate_date": "2026-12-01",
        "rate_micros": 1250000,
    }
    default = await client.post("/v1/fx-rates", headers=headers, json=base)
    assert default.status_code == 201, default.text
    assert default.json()["source"] == "manual"
    bcv = await client.post(
        "/v1/fx-rates", headers=headers, json={**base, "source": "bcv", "rate_micros": 1100000}
    )
    assert bcv.status_code == 201, bcv.text
    assert bcv.json()["source"] == "bcv"
    duplicate = await client.post("/v1/fx-rates", headers=headers, json={**base, "source": "bcv"})
    assert duplicate.status_code in (400, 409), duplicate.text


@pytest.mark.asyncio
async def test_framework_parse_and_apply(client):
    headers = await auth_headers(client, "framework@example.com", "password123")
    content = """# Marco de gestión financiera personal

*Documento vivo (v21, actualización 21-dic).*

## Números base

| Concepto | Valor |
|---|---|
| Saldo actual | 1.503,98 USDC en Simple Earn flexible |
| Sueldo mensual | $500/mes |
| Gastos BCV | gym $25 + internet $15 + comida $12/semana (~$48) = $88/mes |
| Meta | $2.400 al 31-ene |

- Factor neto actual: 0,93488 USDT por cada $1.

## Cobros y eventos conocidos

| Cuándo | Evento | Monto |
|---|---|---|
| Enero | Venta de la moto | +$650 |

## Próximos hitos

| Fecha | Checkpoint |
|---|---|
| 31-dic | ~$1.620 sin moto |
| 31-ene | **$2.013** sin moto |

## Checklist España (feb 2027)

- contrato de alquiler → DNI → Revolver → NUSS → empadronamiento → tarjeta sanitaria

## Reglas operativas

1. El fondo NUNCA financia compras.
"""
    parsed = await client.post(
        "/v1/ai/framework/parse",
        headers=headers,
        json={"filename": "marco.md", "content": content},
    )
    assert parsed.status_code == 201, parsed.text
    doc = parsed.json()
    assert doc["status"] == "parsed"
    draft = doc["draft"]
    assert draft["accounts"], draft
    assert draft["goal"] is not None
    assert draft["conversion"]["from_currency"] == "USD"
    assert any(item["name"] for item in draft["income"])
    assert doc["warnings"]

    applied = await client.post(f"/v1/ai/framework/{doc['id']}/apply", headers=headers, json={})
    assert applied.status_code == 200, applied.text
    result = applied.json()
    assert result["status"] == "applied"
    assert result["created_accounts"] >= 1
    assert result["created_goal_id"]
    events = await client.get("/v1/planned-events", headers=headers)
    assert events.status_code == 200, events.text
    moto = next(item for item in events.json() if "moto" in item["name"].lower())
    assert moto["account_id"] is not None
    settled = await client.post(f"/v1/planned-events/{moto['id']}/settle", headers=headers)
    assert settled.status_code == 200, settled.text
    assert settled.json()["event"]["status"] == "settled"
    again = await client.post(f"/v1/ai/framework/{doc['id']}/apply", headers=headers, json={})
    assert again.status_code == 409, again.text
    latest = await client.get("/v1/ai/framework/latest", headers=headers)
    assert latest.status_code == 200
    assert latest.json()["id"] == doc["id"]

    bad = await client.post(
        "/v1/ai/framework/parse",
        headers=headers,
        json={"filename": "marco.docx", "content": "hola"},
    )
    assert bad.status_code == 400, bad.text


def test_framework_deterministic_dates_pair_events_and_goal():
    from fin_api.services.framework import parse_framework_deterministic

    content = """# Marco de gestión financiera personal — Luis

*Documento vivo (v22, actualización 22-dic; fondo 1.558 USDC en Simple Earn flexible;
por cobrar $115; moto aún sin vender; proyección $2.067 al 31-ene sin moto).*

Meta mayor: mudanza a España en feb 2027.

## Números base (22-dic-2026)

| Concepto | Valor |
|---|---|
| Saldo actual | **1.558 USDC** en Simple Earn flexible ≈ **$1.559** (22-dic) |
| Por cobrar | **$115 USDT** — 110 + 5 |
| Pendiente pagar | ninguno |
| Moto | **sin vender** — venta de **$650** aún sin concretar (no contada en la proyección base) |
| Sueldo mensual | **$500/mes** |
| Gastos BCV | gym $25 + internet **$15** + comida $12/semana (~$48) = **$88/mes** |
| Gastos USDT | OpenCode **$5/mes** (compartido) |
| Meta | **$2.400** al 31-ene · faltan **$333** sin moto |

Factor neto actual: **0,93488 USDT por cada $1** comprado.

## Cobros y eventos conocidos

| Cuándo | Evento | Monto |
|---|---|---|
| Octubre | Cobrar préstamo (te lo devuelven) | **+$330** |
| Noviembre | Pagar deuda propia | **\u2212$95** |
| Diciembre | Venta de la moto | **+$650** — todavía sin vender; no se cuenta hasta cobrarla |
| Diciembre | Aguinaldo (neto de gastos) | **+$310** — ya en el fondo |
| Diciembre | Te deben | **+$115** (110 + 5) — pendientes |

## Próximos hitos

| Fecha | Checkpoint |
|---|---|
| 30-nov | **$900** ✅ (cerrado) |
| 31-dic | ~**$1.674** sin moto |
| 31-ene | **$2.067** sin moto |
"""
    draft, _warnings = parse_framework_deterministic(content, "marco.md")

    assert draft.goal is not None
    assert draft.goal.name == "Meta 2400.00 USDC"
    assert draft.goal.target_minor == 240000
    assert draft.goal.target_date == date(2027, 1, 31)

    assert draft.conversion is not None
    assert draft.conversion.from_currency == "USD"
    assert draft.conversion.to_currency == "USDT"
    assert draft.conversion.rate_micros == 934880
    assert draft.conversion.date == date(2026, 12, 22)

    milestones = {m.name: m for m in draft.milestones}
    assert milestones["Hito 30-nov"].target_date == date(2026, 11, 30)
    assert milestones["Hito 31-dic"].target_date == date(2026, 12, 31)
    assert milestones["Hito 31-ene"].target_date == date(2027, 1, 31)

    events = draft.planned_events
    by_name = {e.name: e for e in events}
    debt = by_name["Pagar deuda propia"]
    assert debt.direction == "expense"
    assert debt.amount_minor == 9500
    assert debt.date == date(2026, 11, 1)
    loan = by_name["Cobrar préstamo (te lo devuelven)"]
    assert loan.direction == "income"
    assert loan.amount_minor == 33000
    assert loan.date == date(2026, 10, 1)
    owed = by_name["Te deben"]
    assert owed.direction == "income"
    assert owed.date == date(2026, 12, 1)
    assert by_name["Aguinaldo (neto de gastos)"].date == date(2026, 12, 1)

    moto_events = [e for e in events if "moto" in e.name.lower() and "venta" in e.name.lower()]
    assert len(moto_events) == 1
    assert moto_events[0].amount_minor == 65000
    assert moto_events[0].include_in_projection is False

    por_cobrar = [e for e in events if e.name.lower() == "por cobrar"]
    assert len(por_cobrar) == 1
    assert por_cobrar[0].amount_minor == 11500
    assert por_cobrar[0].currency == "USDT"
    assert por_cobrar[0].direction == "income"

    expense_names = {e.name for e in draft.expenses}
    assert {"Gym", "Internet", "Comida", "OpenCode"} <= expense_names
    assert "Gastos BCV" not in expense_names
    comida = next(e for e in draft.expenses if e.name == "Comida")
    assert comida.amount_minor == 1200
    assert comida.note == "weekly"

    assert draft.accounts[0].name == "Simple Earn USDC"
    assert draft.accounts[0].balance_minor == 155800


def test_framework_ai_draft_requires_event_direction():
    from pydantic import ValidationError

    from fin_api.schemas import FrameworkEventDraft
    from fin_api.services.framework import _SYSTEM_PROMPT

    with pytest.raises(ValidationError):
        FrameworkEventDraft.model_validate(
            {
                "name": "Sueldo",
                "date": "2027-01-15",
                "amount_minor": 50000,
                "currency": "USD",
            }
        )
    event = FrameworkEventDraft.model_validate(
        {
            "name": "Sueldo",
            "date": "2027-01-15",
            "direction": "income",
            "amount_minor": 50000,
            "currency": "USD",
        }
    )
    assert event.direction == "income"
    assert "direction" in _SYSTEM_PROMPT
    assert "income" in _SYSTEM_PROMPT
