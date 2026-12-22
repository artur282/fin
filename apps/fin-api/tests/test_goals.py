"""Goals: CRUD with live account progress, isolation and validation."""

from __future__ import annotations

from typing import Any
from uuid import uuid4

import httpx

from tests.helpers import auth_headers, create_account, create_transaction


async def create_goal(
    client: httpx.AsyncClient, headers: dict[str, str], **overrides: Any
) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "name": "Vacation",
        "target_minor": 200000,
        "currency": "EUR",
        "target_date": "2027-06-01",
    }
    payload.update(overrides)
    response = await client.post("/v1/goals", json=payload, headers=headers)
    assert response.status_code == 201, response.text
    return response.json()


async def test_goals_require_authentication(client: httpx.AsyncClient) -> None:
    payload = {
        "name": "Vacation",
        "target_minor": 200000,
        "currency": "EUR",
        "target_date": "2027-06-01",
    }

    assert (await client.get("/v1/goals")).status_code == 401
    assert (await client.get(f"/v1/goals/{uuid4()}")).status_code == 401
    assert (await client.post("/v1/goals", json=payload)).status_code == 401
    response = await client.patch(f"/v1/goals/{uuid4()}", json={"name": "Trip"})
    assert response.status_code == 401
    assert (await client.delete(f"/v1/goals/{uuid4()}")).status_code == 401


async def test_goal_crud_tracks_account_progress(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers, opening_balance_minor=50000)

    goal = await create_goal(client, headers, account_id=account["id"])
    assert goal["name"] == "Vacation"
    assert goal["target_minor"] == 200000
    assert goal["currency"] == "EUR"
    assert goal["target_date"] == "2027-06-01"
    assert goal["account_id"] == account["id"]
    assert goal["progress_minor"] == 50000
    assert goal["version"] == 1

    response = await client.get("/v1/goals", headers=headers)
    assert response.status_code == 200
    assert [item["id"] for item in response.json()] == [goal["id"]]
    assert response.json()[0]["progress_minor"] == 50000

    await create_transaction(client, headers, account["id"], date="2026-12-02", amount_minor=-1250)

    response = await client.get(f"/v1/goals/{goal['id']}", headers=headers)
    assert response.status_code == 200
    assert response.json()["progress_minor"] == 48750

    await create_transaction(client, headers, account["id"], date="2026-12-03", amount_minor=20000)

    statuses = await client.get("/v1/goals", headers=headers)
    assert statuses.json()[0]["progress_minor"] == 68750

    response = await client.patch(
        f"/v1/goals/{goal['id']}",
        json={"name": "Summer trip", "target_minor": 300000},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    patched = response.json()
    assert patched["name"] == "Summer trip"
    assert patched["target_minor"] == 300000
    assert patched["target_date"] == "2027-06-01"
    assert patched["progress_minor"] == 68750
    assert patched["version"] == 2

    response = await client.delete(f"/v1/goals/{goal['id']}", headers=headers)
    assert response.status_code == 204
    assert response.content == b""

    response = await client.get("/v1/goals", headers=headers)
    assert response.json() == []

    response = await client.get(f"/v1/goals/{goal['id']}", headers=headers)
    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"


async def test_goal_progress_without_link_and_after_account_delete(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    goal = await create_goal(client, headers)
    assert goal["account_id"] is None
    assert goal["progress_minor"] == 0

    response = await client.get(f"/v1/goals/{goal['id']}", headers=headers)
    assert response.json()["progress_minor"] == 0

    account = await create_account(client, headers, opening_balance_minor=30000)
    response = await client.patch(
        f"/v1/goals/{goal['id']}", json={"account_id": account["id"]}, headers=headers
    )
    assert response.status_code == 200, response.text
    assert response.json()["account_id"] == account["id"]
    assert response.json()["progress_minor"] == 30000

    response = await client.delete(f"/v1/accounts/{account['id']}", headers=headers)
    assert response.status_code == 204

    response = await client.get(f"/v1/goals/{goal['id']}", headers=headers)
    assert response.status_code == 200
    assert response.json()["progress_minor"] == 0


async def test_goal_with_foreign_or_missing_account_is_rejected(
    client: httpx.AsyncClient,
) -> None:
    alice = await auth_headers(client, email="alice@example.com")
    bob = await auth_headers(client, email="bob@example.com")
    alice_account = await create_account(client, alice, name="Alice checking")

    response = await client.post(
        "/v1/goals",
        json={
            "name": "Borrowed",
            "target_minor": 100000,
            "currency": "EUR",
            "target_date": "2027-06-01",
            "account_id": alice_account["id"],
        },
        headers=bob,
    )
    assert response.status_code == 400
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["details"]["account_id"] == alice_account["id"]

    response = await client.post(
        "/v1/goals",
        json={
            "name": "Missing",
            "target_minor": 100000,
            "currency": "EUR",
            "target_date": "2027-06-01",
            "account_id": str(uuid4()),
        },
        headers=bob,
    )
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "invalid_input"

    response = await client.get("/v1/goals", headers=bob)
    assert response.json() == []

    goal = await create_goal(client, alice, account_id=alice_account["id"])
    assert goal["progress_minor"] == 0


async def test_goal_currency_must_match_the_linked_account(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers, currency="EUR")

    mismatch = await client.post(
        "/v1/goals",
        json={
            "name": "Dollars",
            "target_minor": 100000,
            "currency": "USD",
            "target_date": "2027-06-01",
            "account_id": account["id"],
        },
        headers=headers,
    )
    assert mismatch.status_code == 400
    assert mismatch.json()["error"]["message"] == (
        "goal currency must match the linked account currency"
    )

    goal = await create_goal(client, headers, account_id=account["id"])
    patched = await client.patch(
        f"/v1/goals/{goal['id']}", json={"currency": "USD"}, headers=headers
    )
    assert patched.status_code == 400
    assert patched.json()["error"]["message"] == (
        "goal currency must match the linked account currency"
    )


async def test_goal_target_date_must_not_be_in_the_past(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    past = await client.post(
        "/v1/goals",
        json={
            "name": "Past",
            "target_minor": 100000,
            "currency": "EUR",
            "target_date": "2020-01-01",
        },
        headers=headers,
    )
    assert past.status_code == 400
    assert past.json()["error"]["message"] == "target_date must not be in the past"

    goal = await create_goal(client, headers)
    updated = await client.patch(
        f"/v1/goals/{goal['id']}", json={"target_date": "2020-01-01"}, headers=headers
    )
    assert updated.status_code == 400
    assert updated.json()["error"]["message"] == "target_date must not be in the past"


async def test_goals_are_isolated_per_user(client: httpx.AsyncClient) -> None:
    alice = await auth_headers(client, email="alice@example.com")
    bob = await auth_headers(client, email="bob@example.com")
    goal = await create_goal(client, alice, name="Alice vacation")

    response = await client.get("/v1/goals", headers=bob)
    assert response.status_code == 200
    assert response.json() == []

    response = await client.get(f"/v1/goals/{goal['id']}", headers=bob)
    assert response.status_code == 404

    response = await client.patch(f"/v1/goals/{goal['id']}", json={"name": "Hijacked"}, headers=bob)
    assert response.status_code == 404

    response = await client.delete(f"/v1/goals/{goal['id']}", headers=bob)
    assert response.status_code == 404

    response = await client.get(f"/v1/goals/{goal['id']}", headers=alice)
    assert response.status_code == 200
    assert response.json()["name"] == "Alice vacation"
    assert response.json()["version"] == 1


async def test_goal_target_enforces_int64_bounds(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    max_value = 9_223_372_036_854_775_807

    response = await client.post(
        "/v1/goals",
        json={
            "name": "Huge",
            "target_minor": max_value + 1,
            "currency": "EUR",
            "target_date": "2027-06-01",
        },
        headers=headers,
    )
    assert response.status_code == 400, response.text
    assert response.json()["error"]["code"] == "invalid_input"

    goal = await create_goal(client, headers, target_minor=max_value)
    assert goal["target_minor"] == max_value

    response = await client.patch(
        f"/v1/goals/{goal['id']}",
        json={"target_minor": max_value + 1},
        headers=headers,
    )
    assert response.status_code == 400, response.text
    assert response.json()["error"]["code"] == "invalid_input"
