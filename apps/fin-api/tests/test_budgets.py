"""Budgets: CRUD, period listing, computed status and per-user isolation."""

from __future__ import annotations

from datetime import date
from typing import Any
from uuid import uuid4

import httpx
from sqlalchemy import event

import fin_api.routes.budgets as budgets_route
from tests.helpers import auth_headers, create_account, create_category, create_transaction


async def create_budget(
    client: httpx.AsyncClient, headers: dict[str, str], **overrides: Any
) -> dict[str, Any]:
    payload: dict[str, Any] = {"period": "month", "amount_minor": 10000, "currency": "EUR"}
    payload.update(overrides)
    response = await client.post("/v1/budgets", json=payload, headers=headers)
    assert response.status_code == 201, response.text
    return response.json()


async def budget_statuses(
    client: httpx.AsyncClient, headers: dict[str, str], **params: Any
) -> list[dict[str, Any]]:
    response = await client.get("/v1/budgets/status", params=params, headers=headers)
    assert response.status_code == 200, response.text
    return response.json()


async def test_budgets_require_authentication(client: httpx.AsyncClient) -> None:
    payload = {"period": "month", "amount_minor": 1000, "currency": "EUR"}

    assert (await client.get("/v1/budgets")).status_code == 401
    assert (await client.get("/v1/budgets/status")).status_code == 401
    assert (await client.post("/v1/budgets", json=payload)).status_code == 401
    response = await client.patch(f"/v1/budgets/{uuid4()}", json={"amount_minor": 2000})
    assert response.status_code == 401
    assert (await client.delete(f"/v1/budgets/{uuid4()}")).status_code == 401


async def test_budget_crud(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    category = await create_category(client, headers, name="Food")

    budget = await create_budget(
        client,
        headers,
        category_id=category["id"],
        period="month",
        amount_minor=10000,
        currency="eur",
    )
    assert budget["category_id"] == category["id"]
    assert budget["period"] == "month"
    assert budget["amount_minor"] == 10000
    assert budget["currency"] == "EUR"
    assert budget["rollover"] is False
    assert budget["version"] == 1

    response = await client.get("/v1/budgets", headers=headers)
    assert response.status_code == 200
    assert [item["id"] for item in response.json()] == [budget["id"]]

    response = await client.patch(
        f"/v1/budgets/{budget['id']}", json={"amount_minor": 25000}, headers=headers
    )
    assert response.status_code == 200, response.text
    patched = response.json()
    assert patched["amount_minor"] == 25000
    assert patched["category_id"] == category["id"]
    assert patched["version"] == 2

    response = await client.delete(f"/v1/budgets/{budget['id']}", headers=headers)
    assert response.status_code == 204
    assert response.content == b""

    response = await client.get("/v1/budgets", headers=headers)
    assert response.json() == []

    response = await client.patch(
        f"/v1/budgets/{budget['id']}", json={"amount_minor": 30000}, headers=headers
    )
    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"

    response = await client.delete(f"/v1/budgets/{budget['id']}", headers=headers)
    assert response.status_code == 404


async def test_list_filters_by_period(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    month = await create_budget(client, headers, period="month", amount_minor=1000)
    quarter = await create_budget(client, headers, period="quarter", amount_minor=3000)
    year = await create_budget(client, headers, period="year", amount_minor=12000)

    response = await client.get("/v1/budgets", headers=headers)
    assert response.status_code == 200
    assert [item["id"] for item in response.json()] == [
        month["id"],
        quarter["id"],
        year["id"],
    ]

    response = await client.get("/v1/budgets", params={"period": "month"}, headers=headers)
    assert [item["id"] for item in response.json()] == [month["id"]]

    response = await client.get("/v1/budgets", params={"period": "quarter"}, headers=headers)
    assert [item["id"] for item in response.json()] == [quarter["id"]]

    response = await client.get("/v1/budgets", params={"period": "year"}, headers=headers)
    assert [item["id"] for item in response.json()] == [year["id"]]


async def test_status_counts_category_subtree_in_same_currency(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    eur_account = await create_account(client, headers, name="Euro account")
    usd_account = await create_account(client, headers, name="Dollar account", currency="USD")
    parent = await create_category(client, headers, name="Food")
    child = await create_category(client, headers, name="Groceries", parent_id=parent["id"])
    budget = await create_budget(
        client, headers, category_id=parent["id"], amount_minor=10000, currency="EUR"
    )

    await create_transaction(
        client,
        headers,
        eur_account["id"],
        date="2026-12-05",
        amount_minor=-2500,
        category_id=child["id"],
    )
    await create_transaction(
        client,
        headers,
        eur_account["id"],
        date="2026-12-06",
        amount_minor=-1500,
        category_id=parent["id"],
    )
    # Uncategorized spending is outside the category subtree.
    await create_transaction(
        client, headers, eur_account["id"], date="2026-12-07", amount_minor=-900
    )
    # Same category, but another currency must not count.
    await create_transaction(
        client,
        headers,
        usd_account["id"],
        date="2026-12-08",
        amount_minor=-2000,
        currency="USD",
        category_id=child["id"],
    )
    # Outside the December window.
    await create_transaction(
        client,
        headers,
        eur_account["id"],
        date="2026-11-30",
        amount_minor=-700,
        category_id=child["id"],
    )
    # Income never counts as spending.
    income_category = await create_category(client, headers, name="Salary", kind="income")
    await create_transaction(
        client,
        headers,
        eur_account["id"],
        date="2026-12-09",
        amount_minor=5000,
        category_id=income_category["id"],
    )

    statuses = await budget_statuses(client, headers, month="2026-12")
    assert len(statuses) == 1
    status = statuses[0]
    assert status["budget_id"] == budget["id"]
    assert status["category_id"] == parent["id"]
    assert status["category_name"] == "Food"
    assert status["currency"] == "EUR"
    assert status["period"] == "month"
    assert status["window_start"] == "2026-12-01"
    assert status["window_end"] == "2027-01-01"
    assert status["amount_minor"] == 10000
    assert status["spent_minor"] == 4000
    assert status["remaining_minor"] == 6000
    assert status["percent"] == 40
    assert status["alert"] == "ok"


async def test_status_percent_alerts_and_total_expenses(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    food = await create_category(client, headers, name="Food")
    transport = await create_category(client, headers, name="Transport")
    await create_budget(client, headers, amount_minor=10000, currency="EUR")

    await create_transaction(
        client,
        headers,
        account["id"],
        date="2026-12-02",
        amount_minor=-3000,
        category_id=food["id"],
    )
    await create_transaction(
        client,
        headers,
        account["id"],
        date="2026-12-03",
        amount_minor=-2000,
        category_id=transport["id"],
    )

    statuses = await budget_statuses(client, headers, month="2026-12")
    assert statuses[0]["spent_minor"] == 5000
    assert statuses[0]["remaining_minor"] == 5000
    assert statuses[0]["percent"] == 50
    assert statuses[0]["alert"] == "ok"

    await create_transaction(client, headers, account["id"], date="2026-12-04", amount_minor=-3000)

    statuses = await budget_statuses(client, headers, month="2026-12")
    assert statuses[0]["spent_minor"] == 8000
    assert statuses[0]["remaining_minor"] == 2000
    assert statuses[0]["percent"] == 80
    assert statuses[0]["alert"] == "warning"

    await create_transaction(client, headers, account["id"], date="2026-12-05", amount_minor=-4000)

    statuses = await budget_statuses(client, headers, month="2026-12")
    assert statuses[0]["spent_minor"] == 12000
    assert statuses[0]["remaining_minor"] == -2000
    assert statuses[0]["percent"] == 120
    assert statuses[0]["alert"] == "over"


async def test_status_month_window(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await create_budget(client, headers, amount_minor=5000, currency="EUR")

    await create_transaction(client, headers, account["id"], date="2026-11-30", amount_minor=-100)
    await create_transaction(client, headers, account["id"], date="2026-12-01", amount_minor=-200)
    await create_transaction(client, headers, account["id"], date="2026-12-31", amount_minor=-300)
    await create_transaction(client, headers, account["id"], date="2027-01-01", amount_minor=-400)

    november = await budget_statuses(client, headers, month="2026-11")
    assert november[0]["spent_minor"] == 100
    assert november[0]["window_start"] == "2026-11-01"
    assert november[0]["window_end"] == "2026-12-01"

    december = await budget_statuses(client, headers, month="2026-12")
    assert december[0]["spent_minor"] == 500
    assert december[0]["window_start"] == "2026-12-01"
    assert december[0]["window_end"] == "2027-01-01"

    january = await budget_statuses(client, headers, month="2027-01")
    assert january[0]["spent_minor"] == 400


async def test_status_period_filter_uses_quarter_window(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    month = await create_budget(client, headers, period="month", amount_minor=1000)
    quarter = await create_budget(client, headers, period="quarter", amount_minor=10000)

    await create_transaction(client, headers, account["id"], date="2026-09-30", amount_minor=-100)
    await create_transaction(client, headers, account["id"], date="2026-10-01", amount_minor=-200)
    await create_transaction(client, headers, account["id"], date="2026-12-15", amount_minor=-300)
    await create_transaction(client, headers, account["id"], date="2027-01-01", amount_minor=-400)

    statuses = await budget_statuses(client, headers, month="2026-12")
    assert [item["budget_id"] for item in statuses] == [month["id"], quarter["id"]]
    assert statuses[0]["spent_minor"] == 300
    assert statuses[1]["spent_minor"] == 500
    assert statuses[1]["window_start"] == "2026-10-01"
    assert statuses[1]["window_end"] == "2027-01-01"

    monthly = await budget_statuses(client, headers, month="2026-12", period="month")
    assert [item["budget_id"] for item in monthly] == [month["id"]]

    quarterly = await budget_statuses(client, headers, month="2026-12", period="quarter")
    assert [item["budget_id"] for item in quarterly] == [quarter["id"]]
    assert quarterly[0]["spent_minor"] == 500


async def test_status_defaults_to_current_month(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await create_budget(client, headers, amount_minor=1000, currency="EUR")
    today = date.today()

    await create_transaction(
        client, headers, account["id"], date=today.isoformat(), amount_minor=-600
    )

    response = await client.get("/v1/budgets/status", headers=headers)
    assert response.status_code == 200, response.text
    status = response.json()[0]
    assert status["window_start"] == today.replace(day=1).isoformat()
    assert status["spent_minor"] == 600
    assert status["percent"] == 60
    assert status["alert"] == "ok"

    response = await client.get("/v1/budgets/status", params={"month": "2026-13"}, headers=headers)
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "invalid_input"

    response = await client.get("/v1/budgets/status", params={"month": "9999-12"}, headers=headers)
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "invalid_input"


async def test_budgets_are_isolated_per_user(client: httpx.AsyncClient) -> None:
    alice = await auth_headers(client, email="alice@example.com")
    bob = await auth_headers(client, email="bob@example.com")
    alice_category = await create_category(client, alice, name="Alice food")
    budget = await create_budget(
        client, alice, category_id=alice_category["id"], amount_minor=10000
    )

    response = await client.get("/v1/budgets", headers=bob)
    assert response.status_code == 200
    assert response.json() == []

    response = await client.get("/v1/budgets/status", params={"month": "2026-12"}, headers=bob)
    assert response.status_code == 200
    assert response.json() == []

    response = await client.patch(
        f"/v1/budgets/{budget['id']}", json={"amount_minor": 50000}, headers=bob
    )
    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"

    response = await client.delete(f"/v1/budgets/{budget['id']}", headers=bob)
    assert response.status_code == 404

    response = await client.post(
        "/v1/budgets",
        json={
            "category_id": alice_category["id"],
            "period": "month",
            "amount_minor": 10000,
            "currency": "EUR",
        },
        headers=bob,
    )
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "invalid_input"

    response = await client.get("/v1/budgets", headers=alice)
    assert [item["id"] for item in response.json()] == [budget["id"]]
    assert response.json()[0]["amount_minor"] == 10000
    assert response.json()[0]["version"] == 1


async def test_budget_amount_enforces_int64_bounds(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    max_value = 9_223_372_036_854_775_807

    response = await client.post(
        "/v1/budgets",
        json={"period": "month", "amount_minor": max_value + 1, "currency": "EUR"},
        headers=headers,
    )
    assert response.status_code == 400, response.text
    assert response.json()["error"]["code"] == "invalid_input"

    budget = await create_budget(client, headers, amount_minor=max_value)
    assert budget["amount_minor"] == max_value

    response = await client.patch(
        f"/v1/budgets/{budget['id']}",
        json={"amount_minor": max_value + 1},
        headers=headers,
    )
    assert response.status_code == 400, response.text
    assert response.json()["error"]["code"] == "invalid_input"


async def test_status_counts_grandchild_subtree_and_loads_categories_once(
    client: httpx.AsyncClient, db
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    parent = await create_category(client, headers, name="Food")
    child = await create_category(client, headers, name="Groceries", parent_id=parent["id"])
    grandchild = await create_category(client, headers, name="Fruit", parent_id=child["id"])
    other = await create_category(client, headers, name="Rent")
    parent_budget = await create_budget(
        client, headers, category_id=parent["id"], amount_minor=10000
    )
    child_budget = await create_budget(client, headers, category_id=child["id"], amount_minor=5000)
    other_budget = await create_budget(client, headers, category_id=other["id"], amount_minor=20000)
    await create_transaction(
        client,
        headers,
        account["id"],
        date="2026-12-05",
        amount_minor=-2000,
        category_id=grandchild["id"],
    )

    category_queries: list[str] = []

    def _capture(conn, cursor, statement, parameters, context, executemany) -> None:
        if "FROM categories" in statement:
            category_queries.append(statement)

    event.listen(db.sync_engine, "before_cursor_execute", _capture)
    try:
        statuses = await budget_statuses(client, headers, month="2026-12")
    finally:
        event.remove(db.sync_engine, "before_cursor_execute", _capture)

    by_id = {item["budget_id"]: item for item in statuses}
    assert by_id[parent_budget["id"]]["spent_minor"] == 2000
    assert by_id[child_budget["id"]]["spent_minor"] == 2000
    assert by_id[other_budget["id"]]["spent_minor"] == 0
    assert by_id[parent_budget["id"]]["category_name"] == "Food"
    assert by_id[child_budget["id"]]["category_name"] == "Groceries"
    assert len(category_queries) == 1, category_queries


async def test_status_default_month_uses_utc_today(client: httpx.AsyncClient, monkeypatch) -> None:
    monkeypatch.setattr(budgets_route, "utc_today", lambda: date(2026, 2, 15))
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await create_budget(client, headers, amount_minor=1000, currency="EUR")
    await create_transaction(client, headers, account["id"], date="2026-02-10", amount_minor=-600)

    statuses = await budget_statuses(client, headers)
    assert statuses[0]["window_start"] == "2026-02-01"
    assert statuses[0]["window_end"] == "2026-03-01"
    assert statuses[0]["spent_minor"] == 600
    assert statuses[0]["alert"] == "ok"


async def test_weekly_budget_sums_every_week_of_the_month(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client, email="budget-week@example.com")
    account = await create_account(client, headers)
    food = await create_category(client, headers, name="Comida", kind="expense")
    await create_budget(
        client,
        headers,
        category_id=food["id"],
        period="week",
        amount_minor=1200,
        currency="EUR",
    )

    # November 30 and January 1 are outside December; the four December weeks count.
    await create_transaction(
        client,
        headers,
        account["id"],
        date="2026-11-30",
        amount_minor=-1200,
        category_id=food["id"],
    )
    for day in ("2026-12-05", "2026-12-12", "2026-12-19", "2026-12-24"):
        await create_transaction(
            client,
            headers,
            account["id"],
            date=day,
            amount_minor=-1200,
            category_id=food["id"],
        )
    await create_transaction(
        client,
        headers,
        account["id"],
        date="2027-01-01",
        amount_minor=-1200,
        category_id=food["id"],
    )

    statuses = await budget_statuses(client, headers, month="2026-12", period="week")
    assert len(statuses) == 1
    row = statuses[0]
    assert row["period"] == "week"
    assert row["window_start"] == "2026-12-01"
    assert row["window_end"] == "2027-01-01"
    assert row["spent_minor"] == 4800
    assert row["remaining_minor"] == -3600
    assert row["percent"] == 400
    assert row["alert"] == "over"
