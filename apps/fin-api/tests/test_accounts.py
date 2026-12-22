"""Accounts: CRUD, archived filtering, per-user isolation and idempotent creates."""

from __future__ import annotations

from datetime import UTC, date, datetime

import httpx

from tests.helpers import auth_headers, create_account, create_transaction

REPLAY_KEY = "018f7c3e-4a2b-7c31-9a6d-0f2c8b5e7d10"


async def test_account_crud(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)

    response = await client.post(
        "/v1/accounts",
        json={
            "name": "Main checking",
            "type": "checking",
            "currency": "eur",
            "institution": "BBVA",
            "opening_balance_minor": 125000,
        },
        headers=headers,
    )
    assert response.status_code == 201, response.text
    created = response.json()
    assert created["name"] == "Main checking"
    assert created["type"] == "checking"
    assert created["currency"] == "EUR"
    assert created["institution"] == "BBVA"
    assert created["opening_balance_minor"] == 125000
    assert created["archived_at"] is None
    assert created["version"] == 1
    account_id = created["id"]

    response = await client.get(f"/v1/accounts/{account_id}", headers=headers)
    assert response.status_code == 200
    assert response.json()["id"] == account_id

    response = await client.patch(
        f"/v1/accounts/{account_id}", json={"name": "Everyday checking"}, headers=headers
    )
    assert response.status_code == 200
    updated = response.json()
    assert updated["name"] == "Everyday checking"
    assert updated["currency"] == "EUR"
    assert updated["version"] == 2

    response = await client.get("/v1/accounts", headers=headers)
    assert response.status_code == 200
    assert [item["id"] for item in response.json()] == [account_id]

    response = await client.delete(f"/v1/accounts/{account_id}", headers=headers)
    assert response.status_code == 204
    assert response.content == b""

    response = await client.get(f"/v1/accounts/{account_id}", headers=headers)
    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"

    response = await client.get("/v1/accounts", headers=headers)
    assert response.json() == []


async def test_accounts_list_ordered_by_creation(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    first = await create_account(client, headers, name="First")
    second = await create_account(client, headers, name="Second")

    response = await client.get("/v1/accounts", headers=headers)
    assert response.status_code == 200
    assert [item["id"] for item in response.json()] == [first["id"], second["id"]]


async def test_archived_accounts_are_hidden_by_default(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    active = await create_account(client, headers, name="Active")
    archived = await create_account(client, headers, name="Archived")

    response = await client.patch(
        f"/v1/accounts/{archived['id']}", json={"archived": True}, headers=headers
    )
    assert response.status_code == 200
    assert response.json()["archived_at"] is not None
    assert response.json()["version"] == 2

    response = await client.get("/v1/accounts", headers=headers)
    assert response.status_code == 200
    assert [item["id"] for item in response.json()] == [active["id"]]

    response = await client.get(
        "/v1/accounts", params={"include_archived": "true"}, headers=headers
    )
    assert response.status_code == 200
    assert {item["id"] for item in response.json()} == {active["id"], archived["id"]}

    response = await client.patch(
        f"/v1/accounts/{archived['id']}", json={"archived": False}, headers=headers
    )
    assert response.status_code == 200
    assert response.json()["archived_at"] is None

    response = await client.get("/v1/accounts", headers=headers)
    assert {item["id"] for item in response.json()} == {active["id"], archived["id"]}


async def test_accounts_are_isolated_per_user(client: httpx.AsyncClient) -> None:
    alice = await auth_headers(client, email="alice@example.com")
    bob = await auth_headers(client, email="bob@example.com")
    account = await create_account(client, alice, name="Alice checking")

    response = await client.get("/v1/accounts", headers=bob)
    assert response.status_code == 200
    assert response.json() == []

    response = await client.get(f"/v1/accounts/{account['id']}", headers=bob)
    assert response.status_code == 404

    response = await client.patch(
        f"/v1/accounts/{account['id']}", json={"name": "Hijacked"}, headers=bob
    )
    assert response.status_code == 404

    response = await client.delete(f"/v1/accounts/{account['id']}", headers=bob)
    assert response.status_code == 404

    response = await client.get(f"/v1/accounts/{account['id']}", headers=alice)
    assert response.status_code == 200
    assert response.json()["name"] == "Alice checking"


async def test_idempotency_key_replay_does_not_duplicate(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    keyed_headers = {**headers, "Idempotency-Key": REPLAY_KEY}
    payload = {"name": "Idempotent", "type": "cash", "currency": "EUR"}

    first = await client.post("/v1/accounts", json=payload, headers=keyed_headers)
    assert first.status_code == 201, first.text
    second = await client.post("/v1/accounts", json=payload, headers=keyed_headers)
    assert second.status_code == 201
    assert second.json() == first.json()

    listing = await client.get("/v1/accounts", headers=headers)
    assert [item["id"] for item in listing.json()] == [first.json()["id"]]


async def test_account_opening_balance_enforces_int64_bounds(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    max_value = 9_223_372_036_854_775_807

    for value in (max_value + 1, -max_value - 1):
        response = await client.post(
            "/v1/accounts",
            json={
                "name": "Out of range",
                "type": "cash",
                "currency": "EUR",
                "opening_balance_minor": value,
            },
            headers=headers,
        )
        assert response.status_code == 400, response.text
        assert response.json()["error"]["code"] == "invalid_input"

    high = await create_account(client, headers, name="High", opening_balance_minor=max_value)
    low = await create_account(client, headers, name="Low", opening_balance_minor=-max_value)
    assert high["opening_balance_minor"] == max_value
    assert low["opening_balance_minor"] == -max_value

    response = await client.patch(
        f"/v1/accounts/{high['id']}",
        json={"opening_balance_minor": max_value + 1},
        headers=headers,
    )
    assert response.status_code == 400, response.text
    assert response.json()["error"]["code"] == "invalid_input"


async def test_archived_account_can_be_created_archived(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)

    archived = await create_account(client, headers, name="Archived", archived=True)
    assert archived["archived_at"] is not None

    restored_at = datetime(2025, 1, 2, 3, 4, 5, tzinfo=UTC)
    restored = await create_account(
        client,
        headers,
        name="Restored",
        archived=True,
        archived_at="2025-01-02T03:04:05Z",
    )
    assert datetime.fromisoformat(restored["archived_at"]) == restored_at

    timestamp_only = await create_account(
        client,
        headers,
        name="Timestamp only",
        archived_at="2024-03-04T05:06:07Z",
    )
    assert datetime.fromisoformat(timestamp_only["archived_at"]) == datetime(
        2024, 3, 4, 5, 6, 7, tzinfo=UTC
    )

    active = await create_account(client, headers, name="Active", archived=False)
    assert active["archived_at"] is None

    response = await client.get("/v1/accounts", headers=headers)
    assert response.status_code == 200, response.text
    assert [item["id"] for item in response.json()] == [active["id"]]

    response = await client.get(
        "/v1/accounts", params={"include_archived": "true"}, headers=headers
    )
    assert response.status_code == 200, response.text
    assert {item["id"] for item in response.json()} == {
        archived["id"],
        restored["id"],
        timestamp_only["id"],
        active["id"],
    }

    patched_at = datetime(2024, 5, 6, 7, 8, 9, tzinfo=UTC)
    response = await client.patch(
        f"/v1/accounts/{active['id']}",
        json={"archived": True, "archived_at": "2024-05-06T07:08:09Z"},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    assert datetime.fromisoformat(response.json()["archived_at"]) == patched_at


async def test_deleting_account_with_live_transactions_is_rejected(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await create_transaction(client, headers, account["id"], amount_minor=-2500)

    response = await client.delete(f"/v1/accounts/{account['id']}", headers=headers)
    assert response.status_code == 400
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == (
        "cannot delete an account that has transactions; archive it instead"
    )

    archived = await client.patch(
        f"/v1/accounts/{account['id']}", json={"archived": True}, headers=headers
    )
    assert archived.status_code == 200, archived.text


async def test_account_balances_include_opening_balance_and_live_transactions(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers, opening_balance_minor=10000)
    today = date.today().isoformat()
    await create_transaction(client, headers, account["id"], date=today, amount_minor=-2500)
    await create_transaction(client, headers, account["id"], date=today, amount_minor=500)

    response = await client.get("/v1/accounts/balances", headers=headers)
    assert response.status_code == 200, response.text
    assert response.json() == [
        {
            "account_id": account["id"],
            "name": "Checking",
            "currency": "EUR",
            "balance_minor": 8000,
        }
    ]
