"""Subscriptions: listing, detection, update, delete and sync visibility."""

from __future__ import annotations

from datetime import date, timedelta
from uuid import uuid4

import httpx

import fin_api.routes.subscriptions as subscriptions_route
import fin_api.services.subscription_detection as subscription_detection
from tests.helpers import auth_headers, create_account, create_category, create_transaction


def _days_ago(days: int) -> str:
    return (date.today() - timedelta(days=days)).isoformat()


async def _create_recurring(
    client: httpx.AsyncClient,
    headers: dict[str, str],
    account_id: str,
    counterparty: str,
    *,
    count: int = 6,
    amount_minor: int = -1299,
    interval_days: int = 30,
    last_days_ago: int = 3,
) -> list[dict[str, object]]:
    created: list[dict[str, object]] = []
    for index in range(count):
        created.append(
            await create_transaction(
                client,
                headers,
                account_id,
                date=_days_ago(last_days_ago + interval_days * index),
                amount_minor=amount_minor,
                counterparty=counterparty,
            )
        )
    return created


async def _detect(client: httpx.AsyncClient, headers: dict[str, str]) -> dict[str, int]:
    response = await client.post("/v1/subscriptions/detect", headers=headers)
    assert response.status_code == 200, response.text
    return response.json()


async def _list(client: httpx.AsyncClient, headers: dict[str, str], **params: object) -> list[dict]:
    response = await client.get("/v1/subscriptions", params=params, headers=headers)
    assert response.status_code == 200, response.text
    return response.json()


async def _create_subscription(
    client: httpx.AsyncClient, headers: dict[str, str], **overrides: object
) -> dict:
    payload: dict[str, object] = {
        "merchant": "Netflix",
        "amount_minor": 1299,
        "currency": "EUR",
        "cadence": "monthly",
        "next_renewal": "2027-01-15",
        "status": "confirmed",
        "confidence": 100,
    }
    payload.update(overrides)
    response = await client.post("/v1/subscriptions", json=payload, headers=headers)
    assert response.status_code == 201, response.text
    return response.json()


async def test_subscriptions_require_auth(client: httpx.AsyncClient) -> None:
    missing = str(uuid4())

    response = await client.get("/v1/subscriptions")
    assert response.status_code == 401
    assert response.json()["error"]["code"] == "unauthorized"

    response = await client.post("/v1/subscriptions/detect")
    assert response.status_code == 401
    assert response.json()["error"]["code"] == "unauthorized"

    response = await client.post(
        "/v1/subscriptions",
        json={
            "merchant": "Netflix",
            "amount_minor": 1299,
            "currency": "EUR",
            "next_renewal": "2027-01-15",
        },
    )
    assert response.status_code == 401
    assert response.json()["error"]["code"] == "unauthorized"

    response = await client.patch(f"/v1/subscriptions/{missing}", json={"status": "confirmed"})
    assert response.status_code == 401
    assert response.json()["error"]["code"] == "unauthorized"

    response = await client.delete(f"/v1/subscriptions/{missing}")
    assert response.status_code == 401
    assert response.json()["error"]["code"] == "unauthorized"


async def test_detects_monthly_subscription(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    counterparties = ["  Netflix  ", "netflix", "NETFLIX", "Netflix", "netflix", "NETFLIX"]
    for index, name in enumerate(counterparties):
        await create_transaction(
            client,
            headers,
            account["id"],
            date=_days_ago(3 + 30 * (5 - index)),
            amount_minor=-1299,
            counterparty=name,
        )

    assert await _detect(client, headers) == {"detected": 1, "updated": 0, "skipped": 0}

    items = await _list(client, headers)
    assert len(items) == 1
    subscription = items[0]
    assert subscription["merchant"] == "Netflix"
    assert subscription["amount_minor"] == 1299
    assert subscription["currency"] == "EUR"
    assert subscription["cadence"] == "monthly"
    assert subscription["direction"] == "expense"
    assert subscription["status"] == "detected"
    assert subscription["confidence"] == 100
    assert subscription["version"] == 1
    expected = date.today() - timedelta(days=3) + timedelta(days=30)
    assert subscription["next_renewal"] == expected.isoformat()

    # Re-detection updates the detected row through the mutation path.
    assert await _detect(client, headers) == {"detected": 0, "updated": 1, "skipped": 0}
    items = await _list(client, headers)
    assert len(items) == 1
    assert items[0]["id"] == subscription["id"]
    assert items[0]["version"] == 2


async def test_one_off_group_is_ignored(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)

    # Only two charges: below the three-row minimum.
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_days_ago(10),
        amount_minor=-500,
        counterparty="Corner Shop",
    )
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_days_ago(200),
        amount_minor=-700,
        counterparty="Corner Shop",
    )
    # Three charges, but a ten-day interval matches no cadence.
    for offset in (5, 15, 25):
        await create_transaction(
            client,
            headers,
            account["id"],
            date=_days_ago(offset),
            amount_minor=-300,
            counterparty="Random",
        )
    # Income and counterparty-less rows are never scanned.
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_days_ago(5),
        amount_minor=1500,
        counterparty="Employer",
    )
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_days_ago(5),
        amount_minor=-800,
        counterparty=None,
    )
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_days_ago(6),
        amount_minor=-800,
        counterparty="   ",
    )

    assert await _detect(client, headers) == {"detected": 0, "updated": 0, "skipped": 2}
    assert await _list(client, headers) == []


async def test_amount_outlier_lowers_confidence_but_keeps_median(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    for offset in (123, 93, 63, 33, 3):
        await create_transaction(
            client,
            headers,
            account["id"],
            date=_days_ago(offset),
            amount_minor=-1000,
            counterparty="Gym",
        )
    await create_transaction(
        client,
        headers,
        account["id"],
        date=_days_ago(60),
        amount_minor=-5000,
        counterparty="Gym",
    )

    assert await _detect(client, headers) == {"detected": 1, "updated": 0, "skipped": 0}
    items = await _list(client, headers)
    assert len(items) == 1
    assert items[0]["amount_minor"] == 1000
    assert items[0]["confidence"] == 83


async def test_confirmed_subscription_survives_redetection(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    created = await _create_recurring(client, headers, account["id"], "Spotify")
    await _detect(client, headers)
    subscription = (await _list(client, headers))[0]

    response = await client.patch(
        f"/v1/subscriptions/{subscription['id']}",
        json={"status": "confirmed"},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    assert response.json()["status"] == "confirmed"

    # Change every charge so detection would compute a different amount.
    for row in created:
        response = await client.patch(
            f"/v1/transactions/{row['id']}", json={"amount_minor": -2000}, headers=headers
        )
        assert response.status_code == 200, response.text

    summary = await _detect(client, headers)
    assert summary["detected"] == 0
    assert summary["updated"] == 0
    assert summary["skipped"] >= 1

    items = await _list(client, headers)
    assert len(items) == 1
    assert items[0]["id"] == subscription["id"]
    assert items[0]["status"] == "confirmed"
    assert items[0]["amount_minor"] == 1299


async def test_detection_skips_essential_categories(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    rent = await create_category(client, headers, name="Housing")
    groceries = await create_category(client, headers, name="Groceries")
    transport = await create_category(client, headers, name="Transport")
    streaming = await create_category(client, headers, name="Streaming")

    for merchant, category, amount in (
        ("Landlord", rent, -95000),
        ("Mercadona", groceries, -21450),
        ("Metro", transport, -4500),
        ("Netflix", streaming, -1299),
    ):
        for index in range(4):
            await create_transaction(
                client,
                headers,
                account["id"],
                date=_days_ago(3 + 30 * index),
                amount_minor=amount,
                counterparty=merchant,
                category_id=category["id"],
            )

    summary = await _detect(client, headers)
    assert summary["detected"] == 1
    items = await _list(client, headers)
    assert [item["merchant"] for item in items] == ["Netflix"]


async def test_weekly_cadence(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await _create_recurring(
        client,
        headers,
        account["id"],
        "Laundry",
        count=4,
        amount_minor=-499,
        interval_days=7,
        last_days_ago=2,
    )

    assert await _detect(client, headers) == {"detected": 1, "updated": 0, "skipped": 0}
    items = await _list(client, headers)
    assert len(items) == 1
    assert items[0]["cadence"] == "weekly"
    expected = date.today() - timedelta(days=2) + timedelta(days=7)
    assert items[0]["next_renewal"] == expected.isoformat()


async def test_subscriptions_are_isolated_per_user(client: httpx.AsyncClient) -> None:
    alice = await auth_headers(client, email="alice@example.com")
    bob = await auth_headers(client, email="bob@example.com")
    alice_account = await create_account(client, alice, name="Alice checking")
    await _create_recurring(client, alice, alice_account["id"], "Netflix")
    await _detect(client, alice)
    subscription = (await _list(client, alice))[0]

    assert await _list(client, bob) == []
    assert await _detect(client, bob) == {"detected": 0, "updated": 0, "skipped": 0}

    response = await client.patch(
        f"/v1/subscriptions/{subscription['id']}",
        json={"status": "confirmed"},
        headers=bob,
    )
    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"

    response = await client.delete(f"/v1/subscriptions/{subscription['id']}", headers=bob)
    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"

    assert [item["id"] for item in await _list(client, alice)] == [subscription["id"]]


async def test_patch_and_delete_subscription(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await _create_recurring(client, headers, account["id"], "Netflix")
    await _detect(client, headers)
    subscription = (await _list(client, headers))[0]
    subscription_id = subscription["id"]

    response = await client.patch(
        f"/v1/subscriptions/{subscription_id}",
        json={"status": "confirmed", "amount_minor": 1499},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    patched = response.json()
    assert patched["status"] == "confirmed"
    assert patched["amount_minor"] == 1499
    assert patched["version"] == 2

    assert [item["id"] for item in await _list(client, headers, status="confirmed")] == [
        subscription_id
    ]
    assert await _list(client, headers, status="detected") == []

    mutation = str(uuid4())
    idempotent_headers = {**headers, "Idempotency-Key": mutation}
    response = await client.patch(
        f"/v1/subscriptions/{subscription_id}",
        json={"status": "ignored"},
        headers=idempotent_headers,
    )
    assert response.status_code == 200, response.text
    ignored = response.json()
    assert ignored["status"] == "ignored"
    assert ignored["version"] == 3

    replay = await client.patch(
        f"/v1/subscriptions/{subscription_id}",
        json={"status": "ignored"},
        headers=idempotent_headers,
    )
    assert replay.status_code == 200
    assert replay.json() == ignored

    assert [item["id"] for item in await _list(client, headers, status="ignored")] == [
        subscription_id
    ]

    response = await client.delete(f"/v1/subscriptions/{subscription_id}", headers=headers)
    assert response.status_code == 204

    assert await _list(client, headers) == []

    response = await client.delete(f"/v1/subscriptions/{subscription_id}", headers=headers)
    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"

    response = await client.patch(
        f"/v1/subscriptions/{subscription_id}",
        json={"status": "confirmed"},
        headers=headers,
    )
    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"


async def test_renewing_days_filter(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await _create_recurring(
        client,
        headers,
        account["id"],
        "Streaming",
        count=5,
        amount_minor=-500,
        interval_days=7,
        last_days_ago=2,
    )
    await _create_recurring(
        client,
        headers,
        account["id"],
        "Gym",
        count=5,
        amount_minor=-3000,
        interval_days=30,
        last_days_ago=12,
    )

    assert await _detect(client, headers) == {"detected": 2, "updated": 0, "skipped": 0}
    ordered = await _list(client, headers)
    assert [item["merchant"] for item in ordered] == ["Streaming", "Gym"]
    assert [item["next_renewal"] for item in ordered] == sorted(
        item["next_renewal"] for item in ordered
    )

    assert [item["merchant"] for item in await _list(client, headers, renewing_days=7)] == [
        "Streaming"
    ]
    assert await _list(client, headers, renewing_days=0) == []
    assert len(await _list(client, headers, renewing_days=365)) == 2


async def test_list_rejects_invalid_filters(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)

    response = await client.get("/v1/subscriptions", params={"status": "bogus"}, headers=headers)
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "invalid_input"

    response = await client.get("/v1/subscriptions", params={"renewing_days": 366}, headers=headers)
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "invalid_input"

    response = await client.get("/v1/subscriptions", params={"renewing_days": -1}, headers=headers)
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "invalid_input"


async def test_detects_yearly_subscription(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await _create_recurring(
        client,
        headers,
        account["id"],
        "Domain",
        count=3,
        amount_minor=-12000,
        interval_days=365,
        last_days_ago=10,
    )

    assert await _detect(client, headers) == {"detected": 1, "updated": 0, "skipped": 0}
    subscriptions = await _list(client, headers)
    assert len(subscriptions) == 1
    assert subscriptions[0]["cadence"] == "yearly"
    assert subscriptions[0]["amount_minor"] == 12000
    assert (
        subscriptions[0]["next_renewal"]
        == (date.today() - timedelta(days=10) + timedelta(days=365)).isoformat()
    )


async def test_detection_matches_a_spaced_sync_subscription(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    created = await client.post(
        "/v1/sync/push",
        json={
            "mutations": [
                {
                    "mutation_id": str(uuid4()),
                    "entity": "subscription",
                    "entity_id": str(uuid4()),
                    "op": "create",
                    "base_version": 0,
                    "payload": {
                        "merchant": "  Spaced   Merchant ",
                        "amount_minor": 999,
                        "currency": "EUR",
                        "cadence": "monthly",
                        "next_renewal": (date.today() + timedelta(days=5)).isoformat(),
                        "status": "detected",
                        "confidence": 100,
                    },
                }
            ]
        },
        headers=headers,
    )
    assert created.status_code == 200, created.text
    assert len(created.json()["applied"]) == 1

    await _create_recurring(
        client,
        headers,
        account["id"],
        "Spaced Merchant",
        count=3,
        amount_minor=-999,
        interval_days=30,
        last_days_ago=3,
    )

    assert await _detect(client, headers) == {"detected": 0, "updated": 1, "skipped": 0}
    subscriptions = await _list(client, headers)
    assert len(subscriptions) == 1
    assert subscriptions[0]["merchant"] == "Spaced Merchant"
    assert subscriptions[0]["amount_minor"] == 999


async def test_detection_appends_sync_changes(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await _create_recurring(client, headers, account["id"], "Netflix")
    await _detect(client, headers)

    response = await client.get("/v1/sync/pull", params={"since": 0}, headers=headers)
    assert response.status_code == 200, response.text
    changes = [
        change for change in response.json()["changes"] if change["entity"] == "subscription"
    ]
    assert len(changes) == 1
    change = changes[0]
    assert change["op"] == "create"
    assert change["payload"]["merchant"] == "Netflix"
    assert change["payload"]["status"] == "detected"
    assert change["payload"]["direction"] == "expense"
    assert change["payload"]["deleted_at"] is None

    response = await client.get("/v1/sync/bootstrap", headers=headers)
    assert response.status_code == 200, response.text
    assert [item["merchant"] for item in response.json()["subscriptions"]] == ["Netflix"]


async def test_subscription_amount_enforces_int64_bounds(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    max_value = 9_223_372_036_854_775_807
    payload = {
        "merchant": "Huge",
        "amount_minor": max_value + 1,
        "currency": "EUR",
        "cadence": "monthly",
        "next_renewal": "2026-12-20",
        "status": "detected",
        "confidence": 100,
    }
    response = await client.post(
        "/v1/sync/push",
        json={
            "mutations": [
                {
                    "mutation_id": str(uuid4()),
                    "entity": "subscription",
                    "entity_id": str(uuid4()),
                    "op": "create",
                    "base_version": 0,
                    "payload": payload,
                }
            ]
        },
        headers=headers,
    )
    assert response.status_code == 200, response.text
    assert response.json()["applied"] == []
    assert response.json()["conflicts"]

    account = await create_account(client, headers)
    await _create_recurring(client, headers, account["id"], "Netflix")
    await _detect(client, headers)
    subscription = (await _list(client, headers))[0]
    response = await client.patch(
        f"/v1/subscriptions/{subscription['id']}",
        json={"amount_minor": max_value + 1},
        headers=headers,
    )
    assert response.status_code == 400, response.text
    assert response.json()["error"]["code"] == "invalid_input"


async def test_renewing_days_filter_defaults_to_utc_today(
    client: httpx.AsyncClient, monkeypatch
) -> None:
    monkeypatch.setattr(subscriptions_route, "utc_today", lambda: date(2026, 6, 15))
    headers = await auth_headers(client)
    response = await client.post(
        "/v1/sync/push",
        json={
            "mutations": [
                {
                    "mutation_id": str(uuid4()),
                    "entity": "subscription",
                    "entity_id": str(uuid4()),
                    "op": "create",
                    "base_version": 0,
                    "payload": {
                        "merchant": "Streaming",
                        "amount_minor": 999,
                        "currency": "EUR",
                        "cadence": "monthly",
                        "next_renewal": "2026-06-19",
                        "status": "detected",
                        "confidence": 100,
                    },
                }
            ]
        },
        headers=headers,
    )
    assert response.status_code == 200, response.text
    assert [item["merchant"] for item in await _list(client, headers, renewing_days=3)] == []
    assert [item["merchant"] for item in await _list(client, headers, renewing_days=4)] == [
        "Streaming"
    ]


async def test_detection_uses_utc_today_window(client: httpx.AsyncClient, monkeypatch) -> None:
    monkeypatch.setattr(subscription_detection, "utc_today", lambda: date(2020, 6, 15))
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    for day in ("2017-07-17", "2017-08-16", "2017-09-15"):
        await create_transaction(
            client,
            headers,
            account["id"],
            date=day,
            amount_minor=-1000,
            counterparty="Old Gym",
        )

    assert await _detect(client, headers) == {"detected": 1, "updated": 0, "skipped": 0}
    subscriptions = await _list(client, headers)
    assert [item["next_renewal"] for item in subscriptions] == ["2017-10-15"]


async def test_detection_skips_spanish_essential_categories(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    comida = await create_category(client, headers, name="Comida")
    alquiler = await create_category(client, headers, name="Alquiler")
    internet = await create_category(client, headers, name="Internet")
    ocio = await create_category(client, headers, name="Ocio")

    for merchant, category, amount in (
        ("Bodega", comida, -1200),
        ("Arrendador", alquiler, -25000),
        ("Fibra", internet, -1500),
        ("Spotify", ocio, -1999),
    ):
        for index in range(4):
            await create_transaction(
                client,
                headers,
                account["id"],
                date=_days_ago(3 + 30 * index),
                amount_minor=amount,
                counterparty=merchant,
                category_id=category["id"],
            )

    summary = await _detect(client, headers)
    assert summary["detected"] == 1
    items = await _list(client, headers)
    assert [item["merchant"] for item in items] == ["Spotify"]


async def test_create_subscription_defaults_direction_and_accepts_income(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    expense = await _create_subscription(client, headers)
    assert expense["merchant"] == "Netflix"
    assert expense["direction"] == "expense"
    assert expense["status"] == "confirmed"
    assert expense["currency"] == "EUR"
    assert expense["amount_minor"] == 1299
    assert expense["version"] == 1

    income = await _create_subscription(
        client,
        headers,
        merchant="Salary",
        amount_minor=250000,
        next_renewal="2027-01-01",
        direction="income",
    )
    assert income["direction"] == "income"
    assert income["amount_minor"] == 250000

    items = await _list(client, headers)
    assert {item["merchant"]: item["direction"] for item in items} == {
        "Netflix": "expense",
        "Salary": "income",
    }


async def test_patch_subscription_direction_and_rejects_invalid(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    created = await _create_subscription(client, headers)
    subscription_id = created["id"]

    response = await client.patch(
        f"/v1/subscriptions/{subscription_id}",
        json={"direction": "income"},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    flipped = response.json()
    assert flipped["direction"] == "income"
    assert flipped["version"] == 2

    response = await client.patch(
        f"/v1/subscriptions/{subscription_id}",
        json={"direction": "expense"},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    assert response.json()["direction"] == "expense"
    assert response.json()["version"] == 3

    invalid = await client.post(
        "/v1/subscriptions",
        json={
            "merchant": "Bad",
            "amount_minor": 1000,
            "currency": "EUR",
            "next_renewal": "2027-01-15",
            "direction": "transfer",
        },
        headers=headers,
    )
    assert invalid.status_code == 400
    assert invalid.json()["error"]["code"] == "invalid_input"

    invalid_patch = await client.patch(
        f"/v1/subscriptions/{subscription_id}",
        json={"direction": "transfer"},
        headers=headers,
    )
    assert invalid_patch.status_code == 400
    assert invalid_patch.json()["error"]["code"] == "invalid_input"


async def test_sync_pull_payload_includes_subscription_direction(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    pushed_id = str(uuid4())
    pushed = await client.post(
        "/v1/sync/push",
        json={
            "mutations": [
                {
                    "mutation_id": str(uuid4()),
                    "entity": "subscription",
                    "entity_id": pushed_id,
                    "op": "create",
                    "base_version": 0,
                    "payload": {
                        "merchant": "Bonus",
                        "amount_minor": 50000,
                        "currency": "EUR",
                        "cadence": "monthly",
                        "next_renewal": "2027-01-01",
                        "status": "confirmed",
                        "confidence": 100,
                        "direction": "income",
                    },
                }
            ]
        },
        headers=headers,
    )
    assert pushed.status_code == 200, pushed.text
    assert len(pushed.json()["applied"]) == 1

    await _create_subscription(client, headers)

    response = await client.get("/v1/sync/pull", params={"since": 0}, headers=headers)
    assert response.status_code == 200, response.text
    changes = [
        change for change in response.json()["changes"] if change["entity"] == "subscription"
    ]
    payloads = {change["payload"]["merchant"]: change["payload"] for change in changes}
    assert payloads["Bonus"]["direction"] == "income"
    assert payloads["Netflix"]["direction"] == "expense"

    bootstrap = await client.get("/v1/sync/bootstrap", headers=headers)
    assert bootstrap.status_code == 200, bootstrap.text
    boot = {item["merchant"]: item["direction"] for item in bootstrap.json()["subscriptions"]}
    assert boot == {"Bonus": "income", "Netflix": "expense"}
