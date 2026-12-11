"""Accounts: CRUD, archived filtering, per-user isolation and idempotent creates."""

from __future__ import annotations

from datetime import date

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
