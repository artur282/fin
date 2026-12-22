"""FX rates: integer conversion, CRUD, sync/export and report integration."""

from __future__ import annotations

import calendar
from datetime import date, timedelta
from typing import Any
from uuid import uuid4

import httpx
from py_core.ids import uuid7
from sqlalchemy.ext.asyncio import AsyncEngine, async_sessionmaker

from fin_api.models import Budget, Subscription
from fin_api.services.fx import (
    FxResolver,
    RateQuote,
    ResolvedRate,
    convert_minor,
)
from fin_api.services.periods import add_months
from tests.helpers import (
    auth_headers,
    create_account,
    create_category,
    create_transaction,
)

CURRENT = date.today().replace(day=1)


def _fx_payload(**overrides: Any) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "from_currency": "USD",
        "to_currency": "EUR",
        "rate_date": "2026-05-01",
        "rate_micros": 800_000,
    }
    payload.update(overrides)
    return payload


async def create_fx_rate(
    client: httpx.AsyncClient, headers: dict[str, str], **overrides: Any
) -> dict[str, Any]:
    response = await client.post("/v1/fx-rates", json=_fx_payload(**overrides), headers=headers)
    assert response.status_code == 201, response.text
    body: dict[str, Any] = response.json()
    return body


async def _push(
    client: httpx.AsyncClient,
    headers: dict[str, str],
    entity_id: str,
    payload: dict[str, Any],
    *,
    op: str = "create",
    base_version: int = 0,
) -> dict[str, Any]:
    response = await client.post(
        "/v1/sync/push",
        headers=headers,
        json={
            "mutations": [
                {
                    "mutation_id": str(uuid4()),
                    "client_id": str(uuid4()),
                    "entity": "fx_rate",
                    "entity_id": entity_id,
                    "op": op,
                    "base_version": base_version,
                    "payload": payload,
                }
            ]
        },
    )
    assert response.status_code == 200, response.text
    body: dict[str, Any] = response.json()
    return body


async def _seed(db: AsyncEngine, *rows: object) -> None:
    factory = async_sessionmaker(db, expire_on_commit=False)
    async with factory() as session:
        session.add_all(rows)
        await session.commit()


def _day(month: date, day: int) -> str:
    return month.replace(day=day).isoformat()


def _add_months_clamped(value: date, months: int) -> date:
    total = value.year * 12 + (value.month - 1) + months
    year, month_index = divmod(total, 12)
    month = month_index + 1
    return date(year, month, min(value.day, calendar.monthrange(year, month)[1]))


# --- pure integer helpers --------------------------------------------------


def test_convert_minor_direct_and_reciprocal_round_half_away_from_zero() -> None:
    assert convert_minor(100, 1_250_000) == 125
    assert convert_minor(1, 500_000) == 1
    assert convert_minor(-1, 500_000) == -1
    assert convert_minor(3, 500_000) == 2
    assert convert_minor(-3, 500_000) == -2
    assert convert_minor(1, 333_333) == 0
    assert convert_minor(-1, 333_333) == 0

    assert convert_minor(1, 2_000_000, reciprocal=True) == 1
    assert convert_minor(-1, 2_000_000, reciprocal=True) == -1
    assert convert_minor(3, 2_000_000, reciprocal=True) == 2
    assert convert_minor(-3, 2_000_000, reciprocal=True) == -2
    assert convert_minor(1, 3_000_000, reciprocal=True) == 0
    assert convert_minor(-1, 3_000_000, reciprocal=True) == 0


def test_resolver_direct_reciprocal_cutoff_and_missing() -> None:
    rates = [
        RateQuote("EUR", "USD", date(2026, 5, 1), 2_000_000),
        RateQuote("EUR", "USD", date(2026, 5, 20), 4_000_000),
    ]
    resolver = FxResolver(rates)

    assert resolver.resolve("USD", "EUR", date(2026, 4, 30)) is None
    first = resolver.resolve("USD", "EUR", date(2026, 5, 10))
    assert first == ResolvedRate(
        from_currency="EUR",
        to_currency="USD",
        rate_date=date(2026, 5, 1),
        rate_micros=2_000_000,
        reciprocal=True,
    )
    later = resolver.resolve("USD", "EUR", date(2026, 5, 20))
    assert later is not None
    assert later.rate_micros == 4_000_000
    assert later.rate_date == date(2026, 5, 20)

    direct = FxResolver(
        [
            RateQuote("USD", "EUR", date(2026, 5, 1), 800_000),
            RateQuote("EUR", "USD", date(2026, 5, 2), 2_000_000),
        ]
    ).resolve("USD", "EUR", date(2026, 5, 10))
    assert direct == ResolvedRate(
        from_currency="USD",
        to_currency="EUR",
        rate_date=date(2026, 5, 1),
        rate_micros=800_000,
        reciprocal=False,
    )

    identity = resolver.resolve("EUR", "EUR", date(2026, 5, 10))
    assert identity is not None
    assert identity.rate_micros == 1_000_000 and identity.reciprocal is False


# --- CRUD and validation ---------------------------------------------------


async def test_fx_rates_require_authentication(client: httpx.AsyncClient) -> None:
    assert (await client.get("/v1/fx-rates")).status_code == 401
    assert (await client.post("/v1/fx-rates", json=_fx_payload())).status_code == 401
    patch = await client.patch(f"/v1/fx-rates/{uuid4()}", json={"rate_micros": 1})
    assert patch.status_code == 401
    assert (await client.delete(f"/v1/fx-rates/{uuid4()}")).status_code == 401


async def test_fx_rate_crud_and_validation(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    created = await create_fx_rate(client, headers, from_currency="usd", to_currency="eur")
    assert created["from_currency"] == "USD"
    assert created["to_currency"] == "EUR"
    assert created["rate_date"] == "2026-05-01"
    assert created["rate_micros"] == 800_000
    assert created["version"] == 1
    assert created["id"]
    assert created["created_at"] and created["updated_at"]

    listed = await client.get("/v1/fx-rates", headers=headers)
    assert listed.status_code == 200
    assert [row["id"] for row in listed.json()] == [created["id"]]

    patched = await client.patch(
        f"/v1/fx-rates/{created['id']}", json={"rate_micros": 850_000}, headers=headers
    )
    assert patched.status_code == 200, patched.text
    assert patched.json()["rate_micros"] == 850_000
    assert patched.json()["version"] == 2
    assert patched.json()["from_currency"] == "USD"

    invalid_payloads = [
        _fx_payload(from_currency="US"),
        _fx_payload(to_currency="TOOLONGCODE1"),
        _fx_payload(from_currency="EUR", to_currency="eur"),
        _fx_payload(rate_micros=0),
        _fx_payload(rate_micros=-5),
        _fx_payload(rate_micros=9_223_372_036_854_775_808),
        {"from_currency": "USD"},
    ]
    for payload in invalid_payloads:
        response = await client.post("/v1/fx-rates", json=payload, headers=headers)
        assert response.status_code == 400, response.text
        assert response.json()["error"]["code"] == "invalid_input"

    same_pair = await client.patch(
        f"/v1/fx-rates/{created['id']}", json={"to_currency": "USD"}, headers=headers
    )
    assert same_pair.status_code == 400
    assert same_pair.json()["error"]["code"] == "invalid_input"

    negative_patch = await client.patch(
        f"/v1/fx-rates/{created['id']}", json={"rate_micros": 0}, headers=headers
    )
    assert negative_patch.status_code == 400
    overflow_patch = await client.patch(
        f"/v1/fx-rates/{created['id']}",
        json={"rate_micros": 9_223_372_036_854_775_808},
        headers=headers,
    )
    assert overflow_patch.status_code == 400

    unchanged = await client.get("/v1/fx-rates", headers=headers)
    assert unchanged.json()[0]["rate_micros"] == 850_000
    assert unchanged.json()[0]["version"] == 2

    deleted = await client.delete(f"/v1/fx-rates/{created['id']}", headers=headers)
    assert deleted.status_code == 204
    assert deleted.content == b""
    assert (await client.get("/v1/fx-rates", headers=headers)).json() == []
    missing = await client.patch(
        f"/v1/fx-rates/{created['id']}", json={"rate_micros": 900_000}, headers=headers
    )
    assert missing.status_code == 404
    assert missing.json()["error"]["code"] == "not_found"
    assert (
        await client.delete(f"/v1/fx-rates/{created['id']}", headers=headers)
    ).status_code == 404


async def test_fx_rate_duplicates_are_conflicts_and_soft_delete_frees_the_slot(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    first = await create_fx_rate(client, headers)

    duplicate = await client.post("/v1/fx-rates", json=_fx_payload(), headers=headers)
    assert duplicate.status_code == 409, duplicate.text
    assert duplicate.json()["error"]["code"] == "conflict"
    assert duplicate.json()["error"]["details"]["reason"] == "duplicate_fx_rate"

    reverse = await create_fx_rate(
        client, headers, from_currency="EUR", to_currency="USD", rate_date="2026-05-01"
    )
    assert reverse["id"] != first["id"]

    second = await create_fx_rate(client, headers, rate_date="2026-05-02")
    clash = await client.patch(
        f"/v1/fx-rates/{second['id']}",
        json={"rate_date": "2026-05-01"},
        headers=headers,
    )
    assert clash.status_code == 409, clash.text
    assert clash.json()["error"]["details"]["reason"] == "duplicate_fx_rate"

    assert (await client.delete(f"/v1/fx-rates/{first['id']}", headers=headers)).status_code == 204
    replacement = await create_fx_rate(client, headers)
    assert replacement["id"] != first["id"]
    listed = (await client.get("/v1/fx-rates", headers=headers)).json()
    assert len(listed) == 3

    sync_duplicate = await _push(
        client,
        headers,
        str(uuid4()),
        _fx_payload(from_currency="USD", to_currency="EUR", rate_date="2026-05-01"),
    )
    assert sync_duplicate["applied"] == []
    assert sync_duplicate["conflicts"][0]["reason"] == "duplicate_fx_rate"


async def test_fx_rates_are_isolated_per_user(client: httpx.AsyncClient) -> None:
    alice = await auth_headers(client, email="alice-fx@example.com")
    bob = await auth_headers(client, email="bob-fx@example.com")
    rate = await create_fx_rate(client, alice)

    assert (await client.get("/v1/fx-rates", headers=bob)).json() == []
    assert (
        await client.patch(f"/v1/fx-rates/{rate['id']}", json={"rate_micros": 900_000}, headers=bob)
    ).status_code == 404
    assert (await client.delete(f"/v1/fx-rates/{rate['id']}", headers=bob)).status_code == 404
    bob_rate = await create_fx_rate(client, bob)
    assert bob_rate["id"] != rate["id"]


# --- sync and export -------------------------------------------------------


async def test_fx_rate_sync_push_pull_bootstrap_and_export(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    entity_id = str(uuid4())
    payload = _fx_payload()
    created = await _push(client, headers, entity_id, payload)
    assert created["conflicts"] == []
    assert created["applied"][0]["version"] == 1

    pulled = (await client.get("/v1/sync/pull", headers=headers)).json()
    change = pulled["changes"][0]
    assert change["entity"] == "fx_rate"
    assert change["entity_id"] == entity_id
    assert change["payload"]["rate_micros"] == 800_000
    assert change["payload"]["from_currency"] == "USD"

    bootstrap = (await client.get("/v1/sync/bootstrap", headers=headers)).json()
    assert [row["id"] for row in bootstrap["fx_rates"]] == [entity_id]
    assert bootstrap["fx_rates"][0]["rate_micros"] == 800_000

    exported = (await client.get("/v1/export", headers=headers)).json()
    assert [row["id"] for row in exported["fx_rates"]] == [entity_id]

    updated = await _push(
        client,
        headers,
        entity_id,
        {"rate_micros": 950_000},
        op="update",
        base_version=1,
    )
    assert updated["conflicts"] == []
    assert updated["applied"][0]["version"] == 2
    bootstrap = (await client.get("/v1/sync/bootstrap", headers=headers)).json()
    assert bootstrap["fx_rates"][0]["rate_micros"] == 950_000

    invalid = await _push(
        client,
        headers,
        str(uuid4()),
        _fx_payload(from_currency="EUR", to_currency="eur"),
    )
    assert invalid["applied"] == []
    assert invalid["conflicts"][0]["reason"] == "invalid_input"

    deleted = await _push(client, headers, entity_id, {}, op="delete", base_version=2)
    assert deleted["conflicts"] == []
    bootstrap = (await client.get("/v1/sync/bootstrap", headers=headers)).json()
    assert bootstrap["fx_rates"] == []
    exported = (await client.get("/v1/export", headers=headers)).json()
    assert exported["fx_rates"] == []


# --- reports, budgets and forecast -----------------------------------------


async def test_monthly_report_converts_foreign_rows_at_transaction_date(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    euro = await create_account(client, headers, name="Euro")
    dollar = await create_account(client, headers, name="Dollar", currency="USD")
    ves = await create_account(client, headers, name="Bolivar", currency="VES")
    food = await create_category(client, headers, name="Food")
    rent = await create_category(client, headers, name="Rent")

    await create_fx_rate(
        client,
        headers,
        from_currency="EUR",
        to_currency="USD",
        rate_date="2026-05-01",
        rate_micros=2_000_000,
    )
    await create_fx_rate(
        client,
        headers,
        from_currency="EUR",
        to_currency="USD",
        rate_date="2026-05-20",
        rate_micros=4_000_000,
    )

    await create_transaction(
        client,
        headers,
        euro["id"],
        date="2026-05-05",
        amount_minor=-300,
        currency="EUR",
        counterparty="EuroShop",
        category_id=rent["id"],
    )
    await create_transaction(
        client,
        headers,
        dollar["id"],
        date="2026-05-10",
        amount_minor=-1_000,
        currency="USD",
        counterparty="DollarShop",
        category_id=food["id"],
    )
    await create_transaction(
        client,
        headers,
        dollar["id"],
        date="2026-05-11",
        amount_minor=2_000,
        currency="USD",
        counterparty="DollarEmployer",
    )
    await create_transaction(
        client,
        headers,
        dollar["id"],
        date="2026-05-21",
        amount_minor=-1_000,
        currency="USD",
        counterparty="DollarShop",
        category_id=food["id"],
    )
    await create_transaction(
        client,
        headers,
        ves["id"],
        date="2026-05-12",
        amount_minor=-100,
        currency="VES",
        counterparty="MissingShop",
        category_id=food["id"],
    )

    for merchant, amount, currency, status in (
        ("EuroSub", 1_000, "EUR", "confirmed"),
        ("DollarSub", 2_000, "USD", "detected"),
        ("BolivarSub", 500, "VES", "confirmed"),
        ("IgnoredDollarSub", 9_999, "USD", "ignored"),
    ):
        await client.post(
            "/v1/sync/push",
            headers=headers,
            json={
                "mutations": [
                    {
                        "mutation_id": str(uuid4()),
                        "entity": "subscription",
                        "entity_id": str(uuid4()),
                        "op": "create",
                        "base_version": 0,
                        "payload": {
                            "merchant": merchant,
                            "amount_minor": amount,
                            "currency": currency,
                            "cadence": "monthly",
                            "next_renewal": "2026-05-15",
                            "status": status,
                            "confidence": 90,
                        },
                    }
                ]
            },
        )
    budget = await client.post(
        "/v1/budgets",
        headers=headers,
        json={"period": "month", "amount_minor": 10_000, "currency": "EUR"},
    )
    assert budget.status_code == 201, budget.text

    response = await client.get("/v1/reports/monthly", params={"month": "2026-05"}, headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    assert (body["income_minor"], body["expenses_minor"], body["net_minor"]) == (
        1_000,
        1_050,
        -50,
    )
    assert body["top_categories"] == [
        {"category_id": food["id"], "name": "Food", "amount_minor": 750},
        {"category_id": rent["id"], "name": "Rent", "amount_minor": 300},
    ]
    assert body["top_counterparties"] == [
        {"counterparty": "DollarShop", "amount_minor": 750},
        {"counterparty": "EuroShop", "amount_minor": 300},
    ]
    assert body["subscriptions"] == {"count": 2, "monthly_minor": 2_000}
    assert body["excluded_transactions"] == 1
    assert body["converted_transactions"] == 3
    assert body["note"] == (
        "Converted 3 transactions to EUR using FX rates; 1 transactions in other currencies "
        "are excluded because no FX rate applies."
    )
    variance = body["budget_variance"]
    assert len(variance) == 1
    assert variance[0]["spent_minor"] == 1_050
    assert variance[0]["converted_transactions"] == 2
    assert variance[0]["excluded_transactions"] == 1
    applied = {
        (
            row["from_currency"],
            row["to_currency"],
            row["rate_date"],
            row["rate_micros"],
            row["reciprocal"],
        )
        for row in body["applied_rates"]
    }
    assert applied == {
        ("EUR", "USD", "2026-05-01", 2_000_000, True),
        ("EUR", "USD", "2026-05-20", 4_000_000, True),
    }
    status = await client.get("/v1/budgets/status", params={"month": "2026-05"}, headers=headers)
    assert status.status_code == 200, status.text
    entry = status.json()[0]
    assert entry["spent_minor"] == 1_050
    assert entry["converted_transactions"] == 2
    assert entry["excluded_transactions"] == 1


async def test_budget_status_converts_foreign_spending_with_direct_rate(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    euro = await create_account(client, headers, name="Euro")
    dollar = await create_account(client, headers, name="Dollar", currency="USD")
    ves = await create_account(client, headers, name="Bolivar", currency="VES")
    food = await create_category(client, headers, name="Food")
    rent = await create_category(client, headers, name="Rent")
    budget = await client.post(
        "/v1/budgets",
        headers=headers,
        json={
            "category_id": food["id"],
            "period": "month",
            "amount_minor": 10_000,
            "currency": "EUR",
        },
    )
    assert budget.status_code == 201

    await create_fx_rate(
        client,
        headers,
        from_currency="USD",
        to_currency="EUR",
        rate_date="2026-12-01",
        rate_micros=1_255_000,
    )
    await create_fx_rate(
        client,
        headers,
        from_currency="EUR",
        to_currency="USD",
        rate_date="2026-12-01",
        rate_micros=2_000_000,
    )

    await create_transaction(
        client,
        headers,
        dollar["id"],
        date="2026-12-05",
        amount_minor=-100,
        currency="USD",
        category_id=food["id"],
    )
    await create_transaction(
        client,
        headers,
        euro["id"],
        date="2026-12-06",
        amount_minor=-50,
        currency="EUR",
        category_id=food["id"],
    )
    await create_transaction(
        client,
        headers,
        ves["id"],
        date="2026-12-07",
        amount_minor=-999,
        currency="VES",
        category_id=food["id"],
    )
    await create_transaction(
        client,
        headers,
        dollar["id"],
        date="2026-12-08",
        amount_minor=-400,
        currency="USD",
        category_id=rent["id"],
    )

    response = await client.get("/v1/budgets/status", params={"month": "2026-12"}, headers=headers)
    assert response.status_code == 200, response.text
    status = response.json()[0]
    assert status["spent_minor"] == 176
    assert status["remaining_minor"] == 9_824
    assert status["percent"] == 1
    assert status["converted_transactions"] == 1
    assert status["excluded_transactions"] == 1
    assert status["applied_rates"] == [
        {
            "from_currency": "USD",
            "to_currency": "EUR",
            "rate_date": "2026-12-01",
            "rate_micros": 1_255_000,
            "reciprocal": False,
        }
    ]


async def test_forecast_converts_history_and_renewals_at_their_dates(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    headers = await auth_headers(client)
    euro = await create_account(client, headers, name="Euro")
    dollar = await create_account(client, headers, name="Dollar", currency="USD")
    ves = await create_account(client, headers, name="Bolivar", currency="VES")

    await create_fx_rate(
        client,
        headers,
        from_currency="EUR",
        to_currency="USD",
        rate_date="2020-01-01",
        rate_micros=2_000_000,
    )
    future_rate_date = CURRENT + timedelta(days=10)
    await create_fx_rate(
        client,
        headers,
        from_currency="EUR",
        to_currency="USD",
        rate_date=future_rate_date.isoformat(),
        rate_micros=4_000_000,
    )

    previous = add_months(CURRENT, -1)
    earlier = add_months(CURRENT, -2)
    await create_transaction(
        client,
        headers,
        dollar["id"],
        date=_day(previous, 10),
        amount_minor=200_000,
        currency="USD",
        counterparty="DollarEmployer",
    )
    await create_transaction(
        client,
        headers,
        dollar["id"],
        date=_day(previous, 11),
        amount_minor=-100_000,
        currency="USD",
        counterparty="DollarShop",
    )
    await create_transaction(
        client,
        headers,
        euro["id"],
        date=_day(previous, 12),
        amount_minor=10_000,
        currency="EUR",
        counterparty="EuroEmployer",
    )
    await create_transaction(
        client,
        headers,
        ves["id"],
        date=_day(previous, 13),
        amount_minor=-500,
        currency="VES",
        counterparty="MissingShop",
    )
    await create_transaction(
        client,
        headers,
        ves["id"],
        date=_day(earlier, 10),
        amount_minor=-700,
        currency="VES",
        counterparty="MissingShop",
    )

    user = (await client.get("/v1/me", headers=headers)).json()
    renewal = CURRENT + timedelta(days=5)
    await _seed(
        db,
        Subscription(
            id=uuid7(),
            user_id=user["id"],
            merchant="DollarSub",
            amount_minor=2_000,
            currency="USD",
            cadence="monthly",
            next_renewal=renewal,
            status="confirmed",
            confidence=95,
        ),
        Subscription(
            id=uuid7(),
            user_id=user["id"],
            merchant="EuroSub",
            amount_minor=1_000,
            currency="EUR",
            cadence="monthly",
            next_renewal=renewal,
            status="confirmed",
            confidence=95,
        ),
        Budget(
            id=uuid7(),
            user_id=user["id"],
            amount_minor=100_000,
            currency="EUR",
            period="month",
            rollover=False,
        ),
    )

    response = await client.get(
        "/v1/forecast", params={"months": 3, "currency": "EUR"}, headers=headers
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["method"] == "average_of_last_3_months"
    assert body["based_on_months"] == 1
    first = body["months"][0]
    assert first["expected_income_minor"] == 110_000
    assert first["expected_expenses_minor"] == 50_000
    assert first["expected_net_minor"] == 60_000
    assert first["lower_minor"] == 60_000
    assert first["upper_minor"] == 60_000
    assert body["converted_transactions"] == 2
    assert body["excluded_transactions"] == 2

    renewals = [item for month in body["months"] for item in month["renewals"]]
    dollar_renewals = [item for item in renewals if item["merchant"] == "DollarSub"]
    assert [item["amount_minor"] for item in dollar_renewals] == [1_000, 500, 500]
    expected_dates: list[str] = []
    occurrence = renewal
    window_end = add_months(CURRENT, 3)
    while occurrence < window_end:
        if occurrence >= CURRENT:
            expected_dates.append(occurrence.isoformat())
        occurrence = _add_months_clamped(occurrence, 1)
    assert [item["expected_date"] for item in dollar_renewals] == expected_dates
    euro_renewals = [item for item in renewals if item["merchant"] == "EuroSub"]
    assert [item["amount_minor"] for item in euro_renewals] == [1_000, 1_000, 1_000]

    applied = {
        (
            row["from_currency"],
            row["to_currency"],
            row["rate_date"],
            row["rate_micros"],
            row["reciprocal"],
        )
        for row in body["applied_rates"]
    }
    assert applied == {
        ("EUR", "USD", "2020-01-01", 2_000_000, True),
        ("EUR", "USD", future_rate_date.isoformat(), 4_000_000, True),
    }


async def test_monthly_report_without_rates_keeps_existing_note_and_excludes(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    euro = await create_account(client, headers, name="Euro")
    dollar = await create_account(client, headers, name="Dollar", currency="USD")
    await create_transaction(
        client,
        headers,
        euro["id"],
        date="2026-05-04",
        amount_minor=-1_000,
        currency="EUR",
        counterparty="EuroShop",
    )
    await create_transaction(
        client,
        headers,
        dollar["id"],
        date="2026-05-05",
        amount_minor=-2_000,
        currency="USD",
        counterparty="DollarShop",
    )
    response = await client.get("/v1/reports/monthly", params={"month": "2026-05"}, headers=headers)
    body = response.json()
    assert body["expenses_minor"] == 1_000
    assert body["excluded_transactions"] == 1
    assert body["converted_transactions"] == 0
    assert body["applied_rates"] == []
    assert body["note"] == (
        "Only EUR transactions are included; 1 transactions in other currencies are excluded "
        "because v1 has no FX conversion."
    )
