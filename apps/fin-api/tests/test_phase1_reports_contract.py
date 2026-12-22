"""Independent Phase 1 contract tests (odd/tasks/fin-phase1-reports.md S1-S6).

Derived from the spec text, not from the implementation tests.
"""

from __future__ import annotations

import hashlib
from datetime import date, timedelta
from typing import Any
from uuid import uuid4

import httpx
from sqlalchemy import text
from sqlalchemy.ext.asyncio import AsyncEngine

from tests.helpers import auth_headers, create_account, create_category, create_transaction

TODAY = date.today()
CURRENT = TODAY.replace(day=1)


def _days_ago(value: int) -> str:
    return (TODAY - timedelta(days=value)).isoformat()


def _add_months(value: date, months: int) -> date:
    total = value.year * 12 + (value.month - 1) + months
    return date(total // 12, total % 12 + 1, 1)


def _sub(**overrides: Any) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "merchant": "Netflix",
        "amount_minor": 1299,
        "currency": "EUR",
        "cadence": "monthly",
        "next_renewal": (TODAY + timedelta(days=5)).isoformat(),
        "status": "detected",
        "confidence": 100,
    }
    payload.update(overrides)
    return payload


async def _push(
    client: httpx.AsyncClient,
    headers: dict[str, str],
    entity: str,
    payload: dict[str, Any],
    *,
    entity_id: str | None = None,
    op: str = "create",
    base_version: int = 0,
) -> dict[str, Any]:
    response = await client.post(
        "/v1/sync/push",
        json={
            "mutations": [
                {
                    "mutation_id": str(uuid4()),
                    "entity": entity,
                    "entity_id": entity_id or str(uuid4()),
                    "op": op,
                    "base_version": base_version,
                    "payload": payload,
                }
            ]
        },
        headers=headers,
    )
    assert response.status_code == 200, response.text
    return response.json()


async def _detect(client: httpx.AsyncClient, headers: dict[str, str]) -> dict[str, int]:
    response = await client.post("/v1/subscriptions/detect", headers=headers)
    assert response.status_code == 200, response.text
    return response.json()


def _csv(header: list[str], rows: list[list[str]]) -> str:
    import csv
    import io

    buffer = io.StringIO()
    writer = csv.writer(buffer, lineterminator="\n")
    writer.writerow(header)
    writer.writerows(rows)
    return buffer.getvalue()


def _mapping(**overrides: Any) -> dict[str, Any]:
    mapping: dict[str, Any] = {
        "delimiter": ",",
        "date_column": "date",
        "amount_column": "amount",
        "description_column": "description",
        "counterparty_column": "counterparty",
        "currency_column": "currency",
        "external_id_column": "ext",
        "date_format": "%Y-%m-%d",
    }
    mapping.update(overrides)
    return mapping


async def test_s1_cadence_edges(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    cases = [
        ("Week6", 6, "weekly"),
        ("Week8", 8, "weekly"),
        ("Month27", 27, "monthly"),
        ("Month32", 32, "monthly"),
        ("Quarter85", 85, "quarterly"),
        ("Quarter95", 95, "quarterly"),
    ]
    for merchant, interval, _ in cases:
        for index in range(3):
            await create_transaction(
                client,
                headers,
                account["id"],
                date=_days_ago(1 + interval * (2 - index)),
                amount_minor=-1000,
                counterparty=merchant,
            )
    assert await _detect(client, headers) == {"detected": 6, "updated": 0, "skipped": 0}
    subs = {
        item["merchant"]: item
        for item in (await client.get("/v1/subscriptions", headers=headers)).json()
    }
    for merchant, interval, cadence in cases:
        assert subs[merchant]["cadence"] == cadence
        assert subs[merchant]["amount_minor"] == 1000
        assert (
            subs[merchant]["next_renewal"]
            == (TODAY - timedelta(days=1) + timedelta(days=interval)).isoformat()
        )


async def test_s1_window_band_and_protected(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    for index in range(3):
        await create_transaction(
            client,
            headers,
            account["id"],
            date=_days_ago(1 + 30 * (2 - index)),
            amount_minor=-1000,
            counterparty="Windowed",
        )
    # Outside the 36-month scan window: must not lower confidence.
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_days_ago(1200),
        amount_minor=-5000,
        counterparty="Windowed",
    )
    for index, amount in enumerate((-1000, -1000, -1000, -1000, -1200)):
        await create_transaction(
            client,
            headers,
            account["id"],
            date=_days_ago(1 + 30 * (4 - index)),
            amount_minor=amount,
            counterparty="EdgeIn",
        )
    for index, amount in enumerate((-1000, -1000, -1000, -1000, -1201)):
        await create_transaction(
            client,
            headers,
            account["id"],
            date=_days_ago(1 + 30 * (4 - index)),
            amount_minor=amount,
            counterparty="EdgeOut",
        )
    await _push(
        client,
        headers,
        "subscription",
        _sub(merchant="Protected", status="confirmed", amount_minor=999, confidence=90),
    )
    for index in range(3):
        await create_transaction(
            client,
            headers,
            account["id"],
            date=_days_ago(1 + 30 * (2 - index)),
            amount_minor=-1000,
            counterparty="Protected",
        )
    assert await _detect(client, headers) == {"detected": 3, "updated": 0, "skipped": 1}
    subs = {
        item["merchant"]: item
        for item in (await client.get("/v1/subscriptions", headers=headers)).json()
    }
    assert subs["Windowed"]["confidence"] == 100
    assert subs["EdgeIn"]["confidence"] == 100
    assert subs["EdgeOut"]["confidence"] == 80
    assert subs["Protected"]["status"] == "confirmed"
    assert subs["Protected"]["version"] == 1
    assert subs["Protected"]["amount_minor"] == 999


async def test_s2_budget_subtree_total_window_currency(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    eur = await create_account(client, headers, name="Euro")
    usd = await create_account(client, headers, name="Dollar", currency="USD")
    parent = await create_category(client, headers, name="Food")
    child = await create_category(client, headers, name="Fruit", parent_id=parent["id"])
    other = await create_category(client, headers, name="Rent")
    await create_transaction(
        client, headers, eur["id"], date="2026-05-01", amount_minor=-1000, category_id=child["id"]
    )
    await create_transaction(
        client, headers, eur["id"], date="2026-05-31", amount_minor=-2000, category_id=parent["id"]
    )
    await create_transaction(
        client, headers, eur["id"], date="2026-05-10", amount_minor=-4000, category_id=other["id"]
    )
    await create_transaction(client, headers, eur["id"], date="2026-05-11", amount_minor=-500)
    await create_transaction(client, headers, eur["id"], date="2026-05-12", amount_minor=100000)
    await create_transaction(
        client,
        headers,
        usd["id"],
        date="2026-05-13",
        amount_minor=-700,
        currency="USD",
        category_id=child["id"],
    )
    await create_transaction(
        client, headers, eur["id"], date="2026-04-30", amount_minor=-300, category_id=child["id"]
    )
    await create_transaction(
        client, headers, eur["id"], date="2026-06-01", amount_minor=-300, category_id=child["id"]
    )
    subtree = await client.post(
        "/v1/budgets",
        headers=headers,
        json={
            "category_id": parent["id"],
            "period": "month",
            "amount_minor": 10000,
            "currency": "EUR",
        },
    )
    total = await client.post(
        "/v1/budgets",
        headers=headers,
        json={"period": "month", "amount_minor": 8000, "currency": "EUR"},
    )
    assert subtree.status_code == total.status_code == 201
    response = await client.get("/v1/budgets/status", params={"month": "2026-05"}, headers=headers)
    assert response.status_code == 200, response.text
    statuses = {item["budget_id"]: item for item in response.json()}
    food = statuses[subtree.json()["id"]]
    assert (food["spent_minor"], food["percent"], food["alert"]) == (3000, 30, "ok")
    every = statuses[total.json()["id"]]
    assert (every["spent_minor"], every["percent"], every["alert"]) == (7500, 93, "warning")


async def test_s2_alert_edges_and_foreign_category(client: httpx.AsyncClient) -> None:
    alice = await auth_headers(client, email="alice-contract@example.com")
    bob = await auth_headers(client, email="bob-contract@example.com")
    account = await create_account(client, alice)
    bob_category = await create_category(client, bob, name="Bob category")
    rejected = await client.post(
        "/v1/budgets",
        headers=alice,
        json={
            "category_id": bob_category["id"],
            "period": "month",
            "amount_minor": 1000,
            "currency": "EUR",
        },
    )
    assert rejected.status_code == 400
    assert rejected.json()["error"]["code"] == "invalid_input"

    cases = [
        ("Below", 7999, 79, "ok"),
        ("Exactly80", 8000, 80, "warning"),
        ("ExactlyAmount", 10000, 100, "warning"),
        ("AboveAmount", 10001, 100, "over"),
    ]
    expected: dict[str, tuple[int, str]] = {}
    for name, spent, percent, alert in cases:
        category = await create_category(client, alice, name=f"Cat{name}")
        budget = await client.post(
            "/v1/budgets",
            headers=alice,
            json={
                "category_id": category["id"],
                "period": "month",
                "amount_minor": 10000,
                "currency": "EUR",
            },
        )
        assert budget.status_code == 201, budget.text
        await create_transaction(
            client,
            alice,
            account["id"],
            date="2026-05-05",
            amount_minor=-spent,
            category_id=category["id"],
        )
        expected[budget.json()["id"]] = (percent, alert)
    response = await client.get("/v1/budgets/status", params={"month": "2026-05"}, headers=alice)
    statuses = {item["budget_id"]: item for item in response.json()}
    for budget_id, (percent, alert) in expected.items():
        assert (statuses[budget_id]["percent"], statuses[budget_id]["alert"]) == (percent, alert)


async def test_s3_goal_progress_lifecycle(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers, opening_balance_minor=100000)
    goal = await client.post(
        "/v1/goals",
        headers=headers,
        json={
            "name": "Trip",
            "target_minor": 200000,
            "currency": "EUR",
            "target_date": "2027-06-01",
            "account_id": account["id"],
        },
    )
    assert goal.status_code == 201 and goal.json()["progress_minor"] == 100000
    await create_transaction(client, headers, account["id"], date="2026-05-01", amount_minor=5000)
    await create_transaction(client, headers, account["id"], date="2026-05-02", amount_minor=-2000)
    detail = await client.get(f"/v1/goals/{goal.json()['id']}", headers=headers)
    assert detail.json()["progress_minor"] == 103000
    unlinked = await client.post(
        "/v1/goals",
        headers=headers,
        json={
            "name": "Free",
            "target_minor": 1000,
            "currency": "EUR",
            "target_date": "2027-06-01",
        },
    )
    assert unlinked.json()["progress_minor"] == 0
    patched = await client.patch(
        f"/v1/goals/{goal.json()['id']}", json={"account_id": None}, headers=headers
    )
    assert patched.json()["progress_minor"] == 0
    await client.patch(
        f"/v1/goals/{goal.json()['id']}",
        json={"account_id": account["id"]},
        headers=headers,
    )
    assert (await client.get(f"/v1/goals/{goal.json()['id']}", headers=headers)).json()[
        "progress_minor"
    ] == 103000
    blocked_delete = await client.delete(f"/v1/accounts/{account['id']}", headers=headers)
    assert blocked_delete.status_code == 400
    assert blocked_delete.json()["error"]["message"] == (
        "cannot delete an account that has transactions; archive it instead"
    )
    listed = await client.get("/v1/transactions?limit=50", headers=headers)
    for row in listed.json()["items"]:
        if row["account_id"] == account["id"]:
            assert (
                await client.delete(f"/v1/transactions/{row['id']}", headers=headers)
            ).status_code == 204
    assert (
        await client.delete(f"/v1/accounts/{account['id']}", headers=headers)
    ).status_code == 204
    assert (await client.get(f"/v1/goals/{goal.json()['id']}", headers=headers)).json()[
        "progress_minor"
    ] == 0


async def test_s4_monthly_report_totals_note_and_subscriptions(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    usd = await create_account(client, headers, name="Dollar", currency="USD")
    categories = {
        name: await create_category(client, headers, name=name)
        for name in ("Food", "Rent", "Transport", "Leisure", "Misc", "Other")
    }
    rows = [
        (300000, "Employer", None),
        (-10000, "Market A", "Food"),
        (-5000, "Market B", "Food"),
        (-7000, "Landlord", "Rent"),
        (-3000, "Metro", "Transport"),
        (-2000, "Cinema", "Leisure"),
        (-1000, "Misc Shop", "Misc"),
        (-500, "Other Shop", "Other"),
        (-100, None, None),
    ]
    for index, (amount, counterparty, category) in enumerate(rows):
        await create_transaction(
            client,
            headers,
            account["id"],
            date=f"2026-05-{index + 1:02d}",
            amount_minor=amount,
            counterparty=counterparty,
            category_id=categories[category]["id"] if category else None,
        )
    await create_transaction(
        client,
        headers,
        usd["id"],
        date="2026-05-10",
        amount_minor=-999,
        currency="USD",
        counterparty="DollarShop",
    )
    for merchant, amount, cadence, status in (
        ("Weekly", 1200, "weekly", "detected"),
        ("Monthly", 2000, "monthly", "confirmed"),
        ("Quarterly", 3000, "quarterly", "detected"),
        ("Yearly", 12000, "yearly", "confirmed"),
        ("Ignored", 9999, "weekly", "ignored"),
    ):
        await _push(
            client,
            headers,
            "subscription",
            _sub(merchant=merchant, amount_minor=amount, cadence=cadence, status=status),
        )
    budget = await client.post(
        "/v1/budgets",
        headers=headers,
        json={"period": "month", "amount_minor": 10000, "currency": "EUR"},
    )
    assert budget.status_code == 201
    body = (
        await client.get("/v1/reports/monthly", params={"month": "2026-05"}, headers=headers)
    ).json()
    assert (body["income_minor"], body["expenses_minor"], body["net_minor"]) == (
        300000,
        28600,
        271400,
    )
    assert [item["name"] for item in body["top_categories"]] == [
        "Food",
        "Rent",
        "Transport",
        "Leisure",
        "Misc",
    ]
    assert [item["counterparty"] for item in body["top_counterparties"]] == [
        "Market A",
        "Landlord",
        "Market B",
        "Metro",
        "Cinema",
    ]
    assert body["subscriptions"] == {"count": 4, "monthly_minor": 9200}
    assert body["budget_variance"][0]["spent_minor"] == 28600
    assert body["excluded_transactions"] == 1
    assert body["note"] == (
        "Only EUR transactions are included; 1 transactions in other currencies are excluded "
        "because v1 has no FX conversion."
    )


async def test_s5_forecast_average_band_bounds_and_renewals(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_add_months(CURRENT, -1).replace(day=10).isoformat(),
        amount_minor=300000,
    )
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_add_months(CURRENT, -1).replace(day=11).isoformat(),
        amount_minor=-100000,
    )
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_add_months(CURRENT, -2).replace(day=10).isoformat(),
        amount_minor=100000,
    )
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_add_months(CURRENT, -2).replace(day=11).isoformat(),
        amount_minor=-50000,
    )
    weekly_anchor = CURRENT - timedelta(days=10)
    monthly_anchor = CURRENT - timedelta(days=40)
    await _push(
        client,
        headers,
        "subscription",
        _sub(merchant="Weekly", cadence="weekly", next_renewal=weekly_anchor.isoformat()),
    )
    await _push(
        client,
        headers,
        "subscription",
        _sub(merchant="Monthly", cadence="monthly", next_renewal=monthly_anchor.isoformat()),
    )
    await _push(
        client,
        headers,
        "subscription",
        _sub(
            merchant="Ignored",
            status="ignored",
            next_renewal=(CURRENT + timedelta(days=1)).isoformat(),
        ),
    )
    body = (await client.get("/v1/forecast", params={"months": 3}, headers=headers)).json()
    assert body["method"] == "average_of_last_3_months"
    assert body["based_on_months"] == 2
    for month in body["months"]:
        assert (
            month["expected_income_minor"],
            month["expected_expenses_minor"],
            month["expected_net_minor"],
            month["lower_minor"],
            month["upper_minor"],
        ) == (200000, 75000, 125000, 50000, 200000)
    window_end = _add_months(CURRENT, 3)
    expected_weekly: list[str] = []
    occurrence = weekly_anchor
    while occurrence < window_end:
        if occurrence >= CURRENT:
            expected_weekly.append(occurrence.isoformat())
        occurrence += timedelta(days=7)
    renewals = [item for month in body["months"] for item in month["renewals"]]
    assert [
        item["expected_date"] for item in renewals if item["merchant"] == "Weekly"
    ] == expected_weekly
    assert {item["merchant"] for item in renewals} == {"Weekly", "Monthly"}
    for months in (2, 13):
        assert (
            await client.get("/v1/forecast", params={"months": months}, headers=headers)
        ).status_code == 400


async def test_s6_import_preview_commit_and_idempotency(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    content = _csv(
        ["date", "amount", "description", "counterparty", "currency", "ext"],
        [
            ["2026-05-01", "-12.34", "Rent", "Landlord", "EUR", "e1"],
            ["2026-05-01", "-12.34", "Rent", "Landlord", "EUR", "e1"],
            ["2026-05-02", "0", "Zero", "", "EUR", ""],
            ["2026-05-03", "10", "Mismatch", "", "USD", ""],
            ["2026-05-04", "-10", "Ok", "", "EUR", ""],
        ],
    )
    preview = await client.post(
        "/v1/imports/preview",
        headers=headers,
        json={
            "account_id": account["id"],
            "filename": "s.csv",
            "content": content,
            "mapping": _mapping(),
        },
    )
    assert preview.status_code == 201, preview.text
    body = preview.json()
    assert (body["rows_ok"], body["rows_error"], body["duplicates"]) == (3, 2, 1)
    assert [row["duplicate"] for row in body["rows"]] == [False, True, False, False, False]
    derived = hashlib.sha256(b"2026-05-04|-1000|Ok|").hexdigest()[:32]
    assert body["rows"][4]["external_id"] == derived
    commit = await client.post(f"/v1/imports/{body['import_id']}/commit", headers=headers)
    assert commit.json() == {
        "import_id": body["import_id"],
        "created": 2,
        "skipped": 1,
        "errors": 2,
        "status": "committed",
    }
    again = await client.post(f"/v1/imports/{body['import_id']}/commit", headers=headers)
    assert again.json()["created"] == 0 and again.json()["skipped"] == 3
    assert again.json()["errors"] == 2
    missing = await client.post(
        "/v1/imports/preview",
        headers=headers,
        json={
            "account_id": account["id"],
            "filename": "s.csv",
            "content": "date,amount\n2026-05-01,10\n",
            "mapping": _mapping(date_column="when"),
        },
    )
    assert missing.status_code == 400
    assert missing.json()["error"]["message"] == "CSV is missing required columns"
    too_many = await client.post(
        "/v1/imports/preview",
        headers=headers,
        json={
            "account_id": account["id"],
            "filename": "s.csv",
            "content": _csv(["date", "amount"], [["2026-05-01", "1"] for _ in range(5001)]),
            "mapping": _mapping(
                description_column=None,
                counterparty_column=None,
                currency_column=None,
                external_id_column=None,
            ),
        },
    )
    assert too_many.status_code == 400
    assert too_many.json()["error"]["details"]["max_rows"] == 5000


async def test_sync_bootstrap_and_cross_user_no_payload(client: httpx.AsyncClient) -> None:
    alice = await auth_headers(client, email="alice-sync-contract@example.com")
    bob = await auth_headers(client, email="bob-sync-contract@example.com")
    sub_id, budget_id, goal_id = str(uuid4()), str(uuid4()), str(uuid4())
    for entity, entity_id, payload in (
        ("subscription", sub_id, _sub(merchant="ContractSub")),
        (
            "budget",
            budget_id,
            {"category_id": None, "period": "month", "amount_minor": 5000, "currency": "EUR"},
        ),
        (
            "goal",
            goal_id,
            {
                "name": "ContractGoal",
                "target_minor": 1000,
                "currency": "EUR",
                "target_date": "2027-06-01",
            },
        ),
    ):
        result = await _push(client, alice, entity, payload, entity_id=entity_id)
        assert len(result["applied"]) == 1
    bootstrap = (await client.get("/v1/sync/bootstrap", headers=alice)).json()
    assert [item["merchant"] for item in bootstrap["subscriptions"]] == ["ContractSub"]
    assert [item["amount_minor"] for item in bootstrap["budgets"]] == [5000]
    assert [item["name"] for item in bootstrap["goals"]] == ["ContractGoal"]
    audit = await _push(
        client,
        bob,
        "subscription",
        {"status": "confirmed"},
        entity_id=sub_id,
        op="update",
        base_version=1,
    )
    assert audit["applied"] == [] and audit["conflicts"]
    assert audit["conflicts"][0]["server_payload"] is None
    assert audit["conflicts"][0]["server_version"] is None
    assert (await client.get("/v1/sync/bootstrap", headers=bob)).json()["subscriptions"] == []
    invalid = await client.post(
        "/v1/sync/push",
        headers=bob,
        json={
            "mutations": [
                {
                    "mutation_id": str(uuid4()),
                    "entity": "import",
                    "entity_id": str(uuid4()),
                    "op": "create",
                    "base_version": 0,
                    "payload": {},
                }
            ]
        },
    )
    assert invalid.status_code == 400


async def _fingerprint(engine: AsyncEngine) -> dict[str, str]:
    result: dict[str, str] = {}
    async with engine.connect() as conn:
        for table in (
            "accounts",
            "categories",
            "transactions",
            "subscriptions",
            "budgets",
            "goals",
            "imports",
            "changes",
        ):
            value = (
                await conn.execute(
                    text(
                        f"select md5(coalesce(string_agg(row_to_json(t)::text, '|' "
                        f"order by row_to_json(t)::text), '')) from {table} t"
                    )
                )
            ).scalar()
            result[table] = str(value)
    return result


async def test_rejected_writes_leave_database_unchanged(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    alice = await auth_headers(client, email="alice-invariant@example.com")
    bob = await auth_headers(client, email="bob-invariant@example.com")
    alice_account = await create_account(client, alice, name="Alice")
    bob_account = await create_account(client, bob, name="Bob")
    bob_category = await create_category(client, bob, name="Bob cat")
    before = await _fingerprint(db)
    budget = await client.post(
        "/v1/budgets",
        headers=alice,
        json={
            "category_id": bob_category["id"],
            "period": "month",
            "amount_minor": 1000,
            "currency": "EUR",
        },
    )
    goal = await client.post(
        "/v1/goals",
        headers=alice,
        json={
            "name": "Foreign",
            "target_minor": 1000,
            "currency": "EUR",
            "target_date": "2027-06-01",
            "account_id": bob_account["id"],
        },
    )
    transaction = await client.post(
        "/v1/transactions",
        headers=alice,
        json={
            "account_id": bob_account["id"],
            "date": "2026-05-01",
            "amount_minor": -100,
            "currency": "EUR",
        },
    )
    preview = await client.post(
        "/v1/imports/preview",
        headers=alice,
        json={
            "account_id": alice_account["id"],
            "filename": "s.csv",
            "content": "date,amount\n2026-05-01,10\n",
            "mapping": _mapping(counterparty_column="missing"),
        },
    )
    assert budget.status_code == 400
    assert goal.status_code == 400
    assert transaction.status_code == 404
    assert preview.status_code == 400
    assert await _fingerprint(db) == before
