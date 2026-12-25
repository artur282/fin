"""Data export and account deletion."""

from __future__ import annotations

from datetime import UTC, date, datetime, timedelta
from typing import Any

import httpx

from tests.helpers import (
    DEFAULT_PASSWORD,
    auth_headers,
    create_account,
    create_category,
    create_transaction,
    register,
)

_DELETE_BODY = {"password": DEFAULT_PASSWORD, "confirm": "DELETE"}
_INVALID_DELETE = "password or confirmation does not match"
_SECRET_MARKERS = ("password", "token", "secret", "refresh", "device")


def _days_ago(days: int) -> str:
    return (date.today() - timedelta(days=days)).isoformat()


async def _export(client: httpx.AsyncClient, headers: dict[str, str]) -> dict[str, Any]:
    response = await client.get("/v1/export", headers=headers)
    assert response.status_code == 200, response.text
    body: dict[str, Any] = response.json()
    return body


async def _create_budget(
    client: httpx.AsyncClient, headers: dict[str, str], **overrides: Any
) -> dict[str, Any]:
    payload: dict[str, Any] = {"period": "month", "amount_minor": 25000, "currency": "EUR"}
    payload.update(overrides)
    response = await client.post("/v1/budgets", json=payload, headers=headers)
    assert response.status_code == 201, response.text
    body: dict[str, Any] = response.json()
    return body


async def _create_goal(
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
    body: dict[str, Any] = response.json()
    return body


async def _detect_subscription(
    client: httpx.AsyncClient, headers: dict[str, str], account_id: str
) -> None:
    """Create a monthly Netflix series through the public API and detect it."""

    for index in range(6):
        await create_transaction(
            client,
            headers,
            account_id,
            date=_days_ago(3 + 30 * (5 - index)),
            amount_minor=-1299,
            counterparty="Netflix",
        )
    response = await client.post("/v1/subscriptions/detect", headers=headers)
    assert response.status_code == 200, response.text
    assert response.json()["detected"] == 1


async def test_export_returns_the_full_user_document_without_secrets(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    me = (await client.get("/v1/me", headers=headers)).json()
    account = await create_account(client, headers, name="Checking", opening_balance_minor=5000)
    category = await create_category(client, headers, name="Groceries")
    await _detect_subscription(client, headers, account["id"])
    await create_transaction(client, headers, account["id"], category_id=category["id"])
    budget = await _create_budget(client, headers, category_id=category["id"])
    goal = await _create_goal(client, headers, account_id=account["id"])
    provider = await client.post(
        "/v1/ai/providers",
        json={"provider": "mock", "model": "mock-small"},
        headers=headers,
    )
    assert provider.status_code == 201, provider.text

    stale_account = await create_account(client, headers, name="Closed account")
    stale_category = await create_category(client, headers, name="Retired category")
    stale_transaction = await create_transaction(client, headers, account["id"], notes="stale")
    for resource, entity_id in (
        ("accounts", stale_account["id"]),
        ("categories", stale_category["id"]),
        ("transactions", stale_transaction["id"]),
    ):
        deleted = await client.delete(f"/v1/{resource}/{entity_id}", headers=headers)
        assert deleted.status_code == 204, deleted.text

    response = await client.get("/v1/export", headers=headers)
    assert response.status_code == 200, response.text
    document = response.json()

    assert document["schema_version"] == 1
    exported_at = datetime.fromisoformat(document["exported_at"])
    assert exported_at.tzinfo is not None
    assert abs((datetime.now(UTC) - exported_at).total_seconds()) < 60
    assert document["user"] == {
        "id": me["id"],
        "email": "user@example.com",
        "base_currency": "EUR",
        "preferred_language": "en",
        "onboarding_completed": False,
        "created_at": me["created_at"],
    }

    assert [item["id"] for item in document["accounts"]] == [account["id"]]
    assert [item["id"] for item in document["categories"]] == [category["id"]]
    assert len(document["transactions"]) == 7
    assert {item["account_id"] for item in document["transactions"]} == {account["id"]}
    assert all(item["id"] != stale_transaction["id"] for item in document["transactions"])
    assert len(document["subscriptions"]) == 1
    assert document["subscriptions"][0]["merchant"].lower() == "netflix"
    assert [item["id"] for item in document["budgets"]] == [budget["id"]]
    assert [item["id"] for item in document["goals"]] == [goal["id"]]

    raw = response.text.lower()
    for marker in _SECRET_MARKERS:
        assert marker not in raw, marker
    for marker in ("api_key", "ai_providers", "mock-small"):
        assert marker not in raw, marker


async def test_export_is_scoped_to_the_authenticated_user(client: httpx.AsyncClient) -> None:
    alice = await auth_headers(client, email="alice@example.com")
    bob = await auth_headers(client, email="bob@example.com")
    alice_account = await create_account(client, alice, name="Alice checking")
    bob_account = await create_account(client, bob, name="Bob savings", type="savings")
    await create_transaction(client, alice, alice_account["id"], counterparty="Alice market")
    await create_transaction(client, bob, bob_account["id"], counterparty="Bob market")

    alice_export = await _export(client, alice)
    bob_export = await _export(client, bob)

    assert alice_export["user"]["email"] == "alice@example.com"
    assert [item["id"] for item in alice_export["accounts"]] == [alice_account["id"]]
    assert [item["counterparty"] for item in alice_export["transactions"]] == ["Alice market"]
    assert all(item["id"] != bob_account["id"] for item in alice_export["accounts"])

    assert bob_export["user"]["email"] == "bob@example.com"
    assert [item["id"] for item in bob_export["accounts"]] == [bob_account["id"]]
    assert [item["counterparty"] for item in bob_export["transactions"]] == ["Bob market"]
    assert all(item["id"] != alice_account["id"] for item in bob_export["accounts"])


async def test_export_and_delete_require_a_bearer_token(client: httpx.AsyncClient) -> None:
    export = await client.get("/v1/export")
    assert export.status_code == 401
    assert export.json()["error"]["code"] == "unauthorized"

    delete = await client.request("DELETE", "/v1/me", json=_DELETE_BODY)
    assert delete.status_code == 401
    assert delete.json()["error"]["code"] == "unauthorized"


async def test_delete_rejects_a_bad_password_or_confirmation_without_changes(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await create_transaction(client, headers, account["id"])
    attempts = [
        {"password": DEFAULT_PASSWORD, "confirm": "delete"},
        {"password": DEFAULT_PASSWORD, "confirm": "DELETE "},
        {"password": DEFAULT_PASSWORD, "confirm": "yes"},
        {"password": "definitely not the password", "confirm": "DELETE"},
    ]

    for payload in attempts:
        response = await client.request("DELETE", "/v1/me", json=payload, headers=headers)
        assert response.status_code == 400, response.text
        error = response.json()["error"]
        assert error["code"] == "invalid_input"
        assert error["message"] == _INVALID_DELETE
        assert error["details"] == {}

    assert (await client.get("/v1/me", headers=headers)).status_code == 200
    export = await _export(client, headers)
    assert export["user"]["email"] == "user@example.com"
    assert [item["id"] for item in export["accounts"]] == [account["id"]]
    assert len(export["transactions"]) == 1
    login = await client.post(
        "/v1/auth/login",
        json={"email": "user@example.com", "password": DEFAULT_PASSWORD},
    )
    assert login.status_code == 200


async def test_delete_removes_the_user_and_invalidates_every_token(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client, email="owner@example.com")
    account = await create_account(client, headers)
    parent = await create_category(client, headers, name="Food")
    await create_category(client, headers, name="Restaurants", parent_id=parent["id"])
    await create_transaction(client, headers, account["id"], category_id=parent["id"])
    await _create_budget(client, headers, category_id=parent["id"])
    await _create_goal(client, headers, account_id=account["id"])
    other_headers = await auth_headers(client, email="other@example.com")
    other_account = await create_account(client, other_headers, name="Other checking")

    response = await client.request("DELETE", "/v1/me", json=_DELETE_BODY, headers=headers)
    assert response.status_code == 204, response.text
    assert response.content == b""

    for path in ("/v1/me", "/v1/accounts", "/v1/export", "/v1/devices"):
        after = await client.get(path, headers=headers)
        assert after.status_code == 401, path
        assert after.json()["error"]["code"] == "unauthorized", path

    login = await client.post(
        "/v1/auth/login",
        json={"email": "owner@example.com", "password": DEFAULT_PASSWORD},
    )
    assert login.status_code == 401
    assert login.json()["error"]["message"] == "invalid credentials"

    assert (await client.get("/v1/me", headers=other_headers)).status_code == 200
    other_export = await _export(client, other_headers)
    assert other_export["user"]["email"] == "other@example.com"
    assert [item["id"] for item in other_export["accounts"]] == [other_account["id"]]
    assert len(other_export["transactions"]) == 0

    fresh = await register(client, email="owner@example.com")
    fresh_headers = {"Authorization": f"Bearer {fresh['tokens']['access_token']}"}
    fresh_export = await _export(client, fresh_headers)
    assert fresh_export["user"]["id"] == fresh["user"]["id"]
    assert fresh_export["accounts"] == []
    assert fresh_export["transactions"] == []
