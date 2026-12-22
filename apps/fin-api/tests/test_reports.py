"""Monthly reports and cashflow forecast: totals, breakdowns and projections."""

from __future__ import annotations

import calendar
from datetime import UTC, date, datetime, timedelta
from typing import Any
from uuid import UUID

import httpx
from py_core.ids import uuid7
from sqlalchemy.ext.asyncio import AsyncEngine, async_sessionmaker

import fin_api.routes.reports as reports_route
import fin_api.services.reports as reports_service
from fin_api.models import Budget, Subscription
from fin_api.services.periods import add_months, month_label
from tests.helpers import (
    DEFAULT_PASSWORD,
    create_account,
    create_category,
    create_transaction,
    register,
)

CURRENT = date.today().replace(day=1)


async def _sign_up(
    client: httpx.AsyncClient,
    *,
    email: str = "reports@example.com",
    base_currency: str = "EUR",
) -> tuple[dict[str, Any], dict[str, str]]:
    registration = await register(client, email=email, base_currency=base_currency)
    response = await client.post(
        "/v1/auth/login",
        json={"email": email, "password": DEFAULT_PASSWORD, "device_name": "pytest"},
    )
    assert response.status_code == 200, response.text
    token = response.json()["tokens"]["access_token"]
    return registration["user"], {"Authorization": f"Bearer {token}"}


async def _seed(db: AsyncEngine, *rows: object) -> None:
    factory = async_sessionmaker(db, expire_on_commit=False)
    async with factory() as session:
        session.add_all(rows)
        await session.commit()


async def _seed_budget(
    db: AsyncEngine,
    user_id: str,
    *,
    amount_minor: int = 100_000,
    currency: str = "EUR",
    period: str = "month",
) -> None:
    await _seed(
        db,
        Budget(
            id=uuid7(),
            user_id=UUID(user_id),
            amount_minor=amount_minor,
            currency=currency,
            period=period,
            rollover=False,
        ),
    )


async def _seed_subscription(
    db: AsyncEngine,
    user_id: str,
    *,
    merchant: str = "Netflix",
    amount_minor: int = 1_000,
    currency: str = "EUR",
    cadence: str = "monthly",
    next_renewal: date | None = None,
    status: str = "confirmed",
    deleted: bool = False,
) -> UUID:
    subscription_id = uuid7()
    await _seed(
        db,
        Subscription(
            id=subscription_id,
            user_id=UUID(user_id),
            merchant=merchant,
            amount_minor=amount_minor,
            currency=currency,
            cadence=cadence,
            next_renewal=next_renewal or CURRENT,
            status=status,
            confidence=90,
            deleted_at=datetime.now(UTC) if deleted else None,
        ),
    )
    return subscription_id


def _day(month: date, day: int) -> str:
    return month.replace(day=day).isoformat()


def _add_months_clamped(value: date, months: int) -> date:
    total = value.year * 12 + (value.month - 1) + months
    year, month_index = divmod(total, 12)
    month = month_index + 1
    return date(year, month, min(value.day, calendar.monthrange(year, month)[1]))


def _note(currency: str, excluded: int) -> str:
    return (
        f"Only {currency} transactions are included; {excluded} transactions in other currencies "
        "are excluded because v1 has no FX conversion."
    )


def _renewals(body: dict[str, Any]) -> list[dict[str, Any]]:
    return [renewal for month in body["months"] for renewal in month["renewals"]]


async def test_reports_require_auth(client: httpx.AsyncClient) -> None:
    monthly = await client.get("/v1/reports/monthly")
    assert monthly.status_code == 401
    assert monthly.json()["error"]["code"] == "unauthorized"

    forecast_response = await client.get("/v1/forecast")
    assert forecast_response.status_code == 401
    assert forecast_response.json()["error"]["code"] == "unauthorized"


async def test_monthly_report_totals_and_top_categories(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    _, headers = await _sign_up(client)
    account = await create_account(client, headers)
    parent = await create_category(client, headers, name="Food", kind="expense")
    child = await create_category(
        client, headers, name="Groceries", kind="expense", parent_id=parent["id"]
    )
    month = CURRENT
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_day(month, 5),
        amount_minor=500_000,
        currency="EUR",
        counterparty="Employer",
        description="Salary",
    )
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_day(month, 6),
        amount_minor=-125_000,
        currency="EUR",
        counterparty="Mercadona",
        category_id=child["id"],
    )
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_day(month, 7),
        amount_minor=-75_000,
        currency="EUR",
        counterparty=None,
        description="Unknown shop",
    )
    previous = add_months(month, -1)
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_day(previous, 10),
        amount_minor=-999_999,
        currency="EUR",
        counterparty="Mercadona",
    )

    response = await client.get(
        "/v1/reports/monthly", params={"month": month_label(month)}, headers=headers
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["month"] == month_label(month)
    assert body["currency"] == "EUR"
    assert body["income_minor"] == 500_000
    assert body["expenses_minor"] == 200_000
    assert body["net_minor"] == 300_000
    assert body["top_categories"] == [
        {"category_id": child["id"], "name": "Groceries", "amount_minor": 125_000},
        {"category_id": None, "name": "Uncategorized", "amount_minor": 75_000},
    ]
    assert body["excluded_transactions"] == 0
    assert body["note"] == _note("EUR", 0)


async def test_monthly_report_limits_top_categories_to_five(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    _, headers = await _sign_up(client)
    account = await create_account(client, headers)
    month = CURRENT
    expected: list[dict[str, Any]] = []
    for index in range(6):
        category = await create_category(client, headers, name=f"Category {index}")
        amount = 60_000 - index * 10_000
        await create_transaction(
            client,
            headers,
            account["id"],
            date=_day(month, 10 + index),
            amount_minor=-amount,
            currency="EUR",
            counterparty="Shop",
            category_id=category["id"],
        )
        expected.append(
            {"category_id": category["id"], "name": f"Category {index}", "amount_minor": amount}
        )

    response = await client.get(
        "/v1/reports/monthly", params={"month": month_label(month)}, headers=headers
    )
    assert response.status_code == 200, response.text
    assert response.json()["top_categories"] == expected[:5]


async def test_monthly_report_top_counterparties(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    _, headers = await _sign_up(client)
    account = await create_account(client, headers)
    month = CURRENT
    rows = [
        (-40_000, "Alpha"),
        (-20_000, None),
        (-10_000, ""),
        (-20_000, "Zeta"),
        (-5_000, "Beta"),
        (100_000, "Employer"),
    ]
    for offset, (amount, counterparty) in enumerate(rows):
        await create_transaction(
            client,
            headers,
            account["id"],
            date=_day(month, offset + 1),
            amount_minor=amount,
            currency="EUR",
            counterparty=counterparty,
        )

    response = await client.get(
        "/v1/reports/monthly", params={"month": month_label(month)}, headers=headers
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["expenses_minor"] == 95_000
    assert body["top_counterparties"] == [
        {"counterparty": "Alpha", "amount_minor": 40_000},
        {"counterparty": "Unknown", "amount_minor": 30_000},
        {"counterparty": "Zeta", "amount_minor": 20_000},
        {"counterparty": "Beta", "amount_minor": 5_000},
    ]


async def test_monthly_report_excludes_foreign_currency(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    _, headers = await _sign_up(client)
    account = await create_account(client, headers)
    month = CURRENT
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_day(month, 4),
        amount_minor=-10_000,
        currency="EUR",
        counterparty="Shop",
    )
    dollar_account = await create_account(client, headers, name="Dollar", currency="USD")
    await create_transaction(
        client,
        headers,
        dollar_account["id"],
        date=_day(month, 5),
        amount_minor=-50_000,
        currency="USD",
        counterparty="Shop",
    )

    response = await client.get(
        "/v1/reports/monthly", params={"month": month_label(month)}, headers=headers
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["income_minor"] == 0
    assert body["expenses_minor"] == 10_000
    assert body["excluded_transactions"] == 1
    assert body["note"] == _note("EUR", 1)

    response = await client.get(
        "/v1/reports/monthly",
        params={"month": month_label(month), "currency": "USD"},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    usd = response.json()
    assert usd["currency"] == "USD"
    assert usd["expenses_minor"] == 50_000
    assert usd["excluded_transactions"] == 1
    assert usd["note"] == _note("USD", 1)


async def test_monthly_report_budget_variance_for_currency(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    user, headers = await _sign_up(client)
    await _seed_budget(db, user["id"], amount_minor=100_000, currency="EUR")
    await _seed_budget(db, user["id"], amount_minor=200_000, currency="USD")
    account = await create_account(client, headers)
    month = CURRENT
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_day(month, 8),
        amount_minor=-60_000,
        currency="EUR",
        counterparty="Shop",
    )

    response = await client.get(
        "/v1/reports/monthly", params={"month": month_label(month)}, headers=headers
    )
    assert response.status_code == 200, response.text
    variance = response.json()["budget_variance"]
    assert len(variance) == 1
    entry = variance[0]
    assert entry["currency"] == "EUR"
    assert entry["period"] == "month"
    assert entry["category_id"] is None
    assert entry["category_name"] is None
    assert entry["window_start"] == month.isoformat()
    assert entry["window_end"] == add_months(month, 1).isoformat()
    assert entry["amount_minor"] == 100_000
    assert entry["spent_minor"] == 60_000
    assert entry["remaining_minor"] == 40_000
    assert entry["percent"] == 60
    assert entry["alert"] == "ok"


async def test_monthly_report_normalizes_subscriptions(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    user, headers = await _sign_up(client)
    await _seed_subscription(
        db, user["id"], merchant="Weekly", amount_minor=12_000, cadence="weekly"
    )
    await _seed_subscription(
        db, user["id"], merchant="Monthly", amount_minor=3_000, cadence="monthly"
    )
    await _seed_subscription(
        db, user["id"], merchant="Quarterly", amount_minor=9_000, cadence="quarterly"
    )
    await _seed_subscription(
        db, user["id"], merchant="Yearly", amount_minor=120_000, cadence="yearly"
    )
    await _seed_subscription(
        db, user["id"], merchant="Ignored", amount_minor=999_999, status="ignored"
    )
    await _seed_subscription(db, user["id"], merchant="Dollar", amount_minor=50_000, currency="USD")
    await _seed_subscription(db, user["id"], merchant="Deleted", amount_minor=70_000, deleted=True)

    response = await client.get(
        "/v1/reports/monthly", params={"month": month_label(CURRENT)}, headers=headers
    )
    assert response.status_code == 200, response.text
    assert response.json()["subscriptions"] == {"count": 4, "monthly_minor": 68_000}


async def test_monthly_report_empty_month_returns_zeros(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    _, headers = await _sign_up(client)
    month = add_months(CURRENT, 2)

    response = await client.get(
        "/v1/reports/monthly", params={"month": month_label(month)}, headers=headers
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["income_minor"] == 0
    assert body["expenses_minor"] == 0
    assert body["net_minor"] == 0
    assert body["top_categories"] == []
    assert body["top_counterparties"] == []
    assert body["subscriptions"] == {"count": 0, "monthly_minor": 0}
    assert body["budget_variance"] == []
    assert body["excluded_transactions"] == 0
    assert body["note"] == _note("EUR", 0)


async def test_monthly_report_defaults_to_current_month_and_base_currency(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    _, headers = await _sign_up(client, base_currency="USD")
    account = await create_account(client, headers, currency="USD")
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_day(CURRENT, 4),
        amount_minor=2_500,
        currency="USD",
        counterparty="Employer",
    )

    response = await client.get("/v1/reports/monthly", headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["month"] == month_label(CURRENT)
    assert body["currency"] == "USD"
    assert body["income_minor"] == 2_500


async def test_monthly_report_rejects_invalid_input(client: httpx.AsyncClient) -> None:
    _, headers = await _sign_up(client)

    bad_month = await client.get(
        "/v1/reports/monthly", params={"month": "December"}, headers=headers
    )
    assert bad_month.status_code == 400
    assert bad_month.json()["error"]["code"] == "invalid_input"

    overflow_month = await client.get(
        "/v1/reports/monthly", params={"month": "9999-12"}, headers=headers
    )
    assert overflow_month.status_code == 400
    assert overflow_month.json()["error"]["code"] == "invalid_input"

    bad_currency = await client.get(
        "/v1/reports/monthly", params={"currency": "TOOLONGCODE1"}, headers=headers
    )
    assert bad_currency.status_code == 400
    assert bad_currency.json()["error"]["code"] == "invalid_input"


async def test_forecast_insufficient_history(client: httpx.AsyncClient, db: AsyncEngine) -> None:
    user, headers = await _sign_up(client)
    account = await create_account(client, headers)
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_day(CURRENT, 3),
        amount_minor=100_000,
        currency="EUR",
        counterparty="Employer",
    )
    await _seed_subscription(db, user["id"], merchant="Netflix", amount_minor=1_500)

    response = await client.get("/v1/forecast", headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["currency"] == "EUR"
    assert body["method"] == "insufficient_history"
    assert body["based_on_months"] == 0
    assert [month["month"] for month in body["months"]] == [
        month_label(add_months(CURRENT, offset)) for offset in range(6)
    ]
    for month in body["months"]:
        assert month["expected_income_minor"] == 0
        assert month["expected_expenses_minor"] == 0
        assert month["expected_net_minor"] == 0
        assert month["lower_minor"] == 0
        assert month["upper_minor"] == 0
        assert month["renewals"] == []


async def test_forecast_averages_last_three_months(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    _, headers = await _sign_up(client)
    account = await create_account(client, headers)
    history = [
        (1, 300_000, 100_000),
        (2, 100_000, 100_000),
        (3, 200_000, 400_000),
    ]
    for offset, income, expenses in history:
        month = add_months(CURRENT, -offset)
        await create_transaction(
            client,
            headers,
            account["id"],
            date=_day(month, 10),
            amount_minor=income,
            currency="EUR",
            counterparty="Employer",
        )
        await create_transaction(
            client,
            headers,
            account["id"],
            date=_day(month, 11),
            amount_minor=-expenses,
            currency="EUR",
            counterparty="Shop",
        )
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_day(CURRENT, 9),
        amount_minor=999_999,
        currency="EUR",
        counterparty="Employer",
    )

    response = await client.get("/v1/forecast", params={"months": 3}, headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["method"] == "average_of_last_3_months"
    assert body["based_on_months"] == 3
    assert [month["month"] for month in body["months"]] == [
        month_label(add_months(CURRENT, offset)) for offset in range(3)
    ]
    for month in body["months"]:
        assert month["expected_income_minor"] == 200_000
        assert month["expected_expenses_minor"] == 200_000
        assert month["expected_net_minor"] == 0
        assert month["lower_minor"] == -200_000
        assert month["upper_minor"] == 200_000


async def test_forecast_ignores_months_without_transactions(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    _, headers = await _sign_up(client)
    account = await create_account(client, headers)
    history = [(1, 300_000, 100_000), (3, 100_000, 100_000)]
    for offset, income, expenses in history:
        month = add_months(CURRENT, -offset)
        await create_transaction(
            client,
            headers,
            account["id"],
            date=_day(month, 10),
            amount_minor=income,
            currency="EUR",
            counterparty="Employer",
        )
        await create_transaction(
            client,
            headers,
            account["id"],
            date=_day(month, 11),
            amount_minor=-expenses,
            currency="EUR",
            counterparty="Shop",
        )

    response = await client.get("/v1/forecast", params={"months": 3}, headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["method"] == "average_of_last_3_months"
    assert body["based_on_months"] == 2
    first = body["months"][0]
    assert first["expected_income_minor"] == 200_000
    assert first["expected_expenses_minor"] == 100_000
    assert first["expected_net_minor"] == 100_000
    assert first["lower_minor"] == 0
    assert first["upper_minor"] == 200_000


async def test_forecast_steps_weekly_and_monthly_renewals(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    user, headers = await _sign_up(client)
    account = await create_account(client, headers)
    previous = add_months(CURRENT, -1)
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_day(previous, 12),
        amount_minor=300_000,
        currency="EUR",
        counterparty="Employer",
    )
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_day(previous, 13),
        amount_minor=-100_000,
        currency="EUR",
        counterparty="Shop",
    )
    weekly_anchor = CURRENT - timedelta(days=10)
    weekly_id = await _seed_subscription(
        db,
        user["id"],
        merchant="Weekly",
        amount_minor=1_000,
        cadence="weekly",
        next_renewal=weekly_anchor,
    )
    await _seed_subscription(
        db,
        user["id"],
        merchant="Monthly",
        amount_minor=2_500,
        cadence="monthly",
        next_renewal=date(2024, 1, 31),
    )

    response = await client.get("/v1/forecast", params={"months": 3}, headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    window_end = add_months(CURRENT, 3)

    expected_weekly: list[str] = []
    occurrence = weekly_anchor
    while occurrence < window_end:
        if occurrence >= CURRENT:
            expected_weekly.append(occurrence.isoformat())
        occurrence += timedelta(days=7)

    expected_monthly: list[str] = []
    occurrence = date(2024, 1, 31)
    while occurrence < window_end:
        if occurrence >= CURRENT:
            expected_monthly.append(occurrence.isoformat())
        occurrence = _add_months_clamped(occurrence, 1)

    renewals = _renewals(body)
    weekly = [item for item in renewals if item["merchant"] == "Weekly"]
    monthly = [item for item in renewals if item["merchant"] == "Monthly"]
    assert [item["expected_date"] for item in weekly] == expected_weekly
    assert [item["expected_date"] for item in monthly] == expected_monthly
    assert {item["subscription_id"] for item in weekly} == {str(weekly_id)}
    assert [item["amount_minor"] for item in weekly] == [1_000] * len(expected_weekly)
    assert [item["amount_minor"] for item in monthly] == [2_500] * len(expected_monthly)
    for month in body["months"]:
        for renewal in month["renewals"]:
            assert renewal["expected_date"].startswith(month["month"])
    assert body["months"][0]["expected_expenses_minor"] == 100_000


async def test_forecast_renewal_stepping_handles_month_length_clamping(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    user, headers = await _sign_up(client)
    account = await create_account(client, headers)
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_day(add_months(CURRENT, -1), 5),
        amount_minor=-10_000,
        currency="EUR",
        counterparty="Shop",
    )
    await _seed_subscription(
        db,
        user["id"],
        merchant="Clamped",
        amount_minor=3_000,
        cadence="monthly",
        next_renewal=date(2024, 1, 31),
    )

    response = await client.get("/v1/forecast", params={"months": 3}, headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    window_end = add_months(CURRENT, 3)

    expected: list[str] = []
    occurrence = date(2024, 1, 31)
    while occurrence < window_end:
        if occurrence >= CURRENT:
            expected.append(occurrence.isoformat())
        occurrence = _add_months_clamped(occurrence, 1)

    assert [item["expected_date"] for item in _renewals(body)] == expected
    assert body["method"] == "average_of_last_3_months"


async def test_forecast_rejects_months_outside_range(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    _, headers = await _sign_up(client)

    for months in (2, 13):
        response = await client.get("/v1/forecast", params={"months": months}, headers=headers)
        assert response.status_code == 400, response.text
        assert response.json()["error"]["code"] == "invalid_input"

    bad_currency = await client.get("/v1/forecast", params={"currency": "eu"}, headers=headers)
    assert bad_currency.status_code == 400
    assert bad_currency.json()["error"]["code"] == "invalid_input"


async def test_reports_are_isolated_between_users(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    user_a, headers_a = await _sign_up(client, email="alpha@example.com")
    _, headers_b = await _sign_up(client, email="beta@example.com")
    account_a = await create_account(client, headers_a)
    await create_transaction(
        client,
        headers_a,
        account_a["id"],
        date=_day(CURRENT, 6),
        amount_minor=500_000,
        currency="EUR",
        counterparty="Employer",
    )
    await create_transaction(
        client,
        headers_a,
        account_a["id"],
        date=_day(CURRENT, 7),
        amount_minor=-200_000,
        currency="EUR",
        counterparty="Shop",
    )
    await create_transaction(
        client,
        headers_a,
        account_a["id"],
        date=_day(add_months(CURRENT, -1), 6),
        amount_minor=100_000,
        currency="EUR",
        counterparty="Employer",
    )
    await _seed_budget(db, user_a["id"], amount_minor=100_000)
    await _seed_subscription(db, user_a["id"], merchant="Netflix", amount_minor=1_500)

    report_a = await client.get(
        "/v1/reports/monthly", params={"month": month_label(CURRENT)}, headers=headers_a
    )
    assert report_a.status_code == 200, report_a.text
    body_a = report_a.json()
    assert body_a["income_minor"] == 500_000
    assert body_a["expenses_minor"] == 200_000
    assert len(body_a["budget_variance"]) == 1
    assert body_a["subscriptions"]["count"] == 1

    report_b = await client.get(
        "/v1/reports/monthly", params={"month": month_label(CURRENT)}, headers=headers_b
    )
    assert report_b.status_code == 200, report_b.text
    body_b = report_b.json()
    assert body_b["income_minor"] == 0
    assert body_b["expenses_minor"] == 0
    assert body_b["top_categories"] == []
    assert body_b["top_counterparties"] == []
    assert body_b["budget_variance"] == []
    assert body_b["subscriptions"] == {"count": 0, "monthly_minor": 0}
    assert body_b["excluded_transactions"] == 0

    forecast_a = await client.get("/v1/forecast", params={"months": 3}, headers=headers_a)
    assert forecast_a.status_code == 200, forecast_a.text
    assert forecast_a.json()["based_on_months"] == 1

    forecast_b = await client.get("/v1/forecast", params={"months": 3}, headers=headers_b)
    assert forecast_b.status_code == 200, forecast_b.text
    assert forecast_b.json()["method"] == "insufficient_history"
    assert forecast_b.json()["based_on_months"] == 0


async def test_report_and_forecast_defaults_use_utc_today(
    client: httpx.AsyncClient, monkeypatch
) -> None:
    fixed = date(2026, 2, 15)
    monkeypatch.setattr(reports_route, "utc_today", lambda: fixed)
    monkeypatch.setattr(reports_service, "utc_today", lambda: fixed)
    _, headers = await _sign_up(client)
    account = await create_account(client, headers)
    await create_transaction(
        client,
        headers,
        account["id"],
        date="2026-02-10",
        amount_minor=2_500,
        currency="EUR",
        counterparty="Employer",
    )

    response = await client.get("/v1/reports/monthly", headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["month"] == "2026-02"
    assert body["income_minor"] == 2_500

    response = await client.get("/v1/forecast", params={"months": 3}, headers=headers)
    assert response.status_code == 200, response.text
    assert [month["month"] for month in response.json()["months"]] == [
        "2026-02",
        "2026-03",
        "2026-04",
    ]
