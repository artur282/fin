"""Categories: hierarchy rules, CRUD, delete protection and isolation."""

from __future__ import annotations

import httpx

from tests.helpers import (
    auth_headers,
    create_account,
    create_category,
    create_transaction,
)


async def test_category_crud(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)

    parent = await create_category(client, headers, name="Food")
    assert parent["kind"] == "expense"
    assert parent["parent_id"] is None
    assert parent["version"] == 1

    child = await create_category(
        client,
        headers,
        name="Groceries",
        parent_id=parent["id"],
        color="#00aa00",
    )
    assert child["parent_id"] == parent["id"]
    assert child["kind"] == "expense"
    assert child["color"] == "#00aa00"

    income = await create_category(client, headers, name="Salary", kind="income")

    response = await client.get(f"/v1/categories/{child['id']}", headers=headers)
    assert response.status_code == 200
    assert response.json()["id"] == child["id"]

    response = await client.patch(
        f"/v1/categories/{child['id']}", json={"name": "Food shopping"}, headers=headers
    )
    assert response.status_code == 200
    assert response.json()["name"] == "Food shopping"
    assert response.json()["version"] == 2

    response = await client.get("/v1/categories", headers=headers)
    assert response.status_code == 200
    assert [item["name"] for item in response.json()] == ["Food", "Food shopping", "Salary"]

    response = await client.get("/v1/categories", params={"kind": "income"}, headers=headers)
    assert [item["id"] for item in response.json()] == [income["id"]]

    response = await client.delete(f"/v1/categories/{child['id']}", headers=headers)
    assert response.status_code == 204

    response = await client.get(f"/v1/categories/{child['id']}", headers=headers)
    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"

    response = await client.get("/v1/categories", headers=headers)
    assert [item["name"] for item in response.json()] == ["Food", "Salary"]


async def test_child_kind_must_match_parent(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    parent = await create_category(client, headers, name="Salary", kind="income")

    response = await client.post(
        "/v1/categories",
        json={"name": "Bonus", "kind": "expense", "parent_id": parent["id"]},
        headers=headers,
    )
    assert response.status_code == 400
    body = response.json()["error"]
    assert body["code"] == "invalid_input"
    assert body["details"]["parent_kind"] == "income"

    response = await client.get("/v1/categories", headers=headers)
    assert [item["name"] for item in response.json()] == ["Salary"]


async def test_delete_category_in_use_conflicts(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    parent = await create_category(client, headers, name="Food")
    child = await create_category(client, headers, name="Groceries", parent_id=parent["id"])

    response = await client.delete(f"/v1/categories/{parent['id']}", headers=headers)
    assert response.status_code == 409
    body = response.json()["error"]
    assert body["code"] == "conflict"
    assert body["details"]["reason"] == "category_in_use"

    account = await create_account(client, headers)
    category = await create_category(client, headers, name="Transport")
    transaction = await create_transaction(
        client, headers, account["id"], category_id=category["id"]
    )

    response = await client.delete(f"/v1/categories/{category['id']}", headers=headers)
    assert response.status_code == 409
    assert response.json()["error"]["details"]["reason"] == "category_in_use"

    response = await client.delete(f"/v1/transactions/{transaction['id']}", headers=headers)
    assert response.status_code == 204

    response = await client.delete(f"/v1/categories/{category['id']}", headers=headers)
    assert response.status_code == 204

    response = await client.delete(f"/v1/categories/{child['id']}", headers=headers)
    assert response.status_code == 204
    response = await client.delete(f"/v1/categories/{parent['id']}", headers=headers)
    assert response.status_code == 204

    response = await client.get("/v1/categories", headers=headers)
    assert response.json() == []


async def test_categories_are_isolated_per_user(client: httpx.AsyncClient) -> None:
    alice = await auth_headers(client, email="alice@example.com")
    bob = await auth_headers(client, email="bob@example.com")
    category = await create_category(client, alice, name="Alice groceries")

    response = await client.get("/v1/categories", headers=bob)
    assert response.status_code == 200
    assert response.json() == []

    response = await client.get(f"/v1/categories/{category['id']}", headers=bob)
    assert response.status_code == 404

    response = await client.patch(
        f"/v1/categories/{category['id']}", json={"name": "Hijacked"}, headers=bob
    )
    assert response.status_code == 404

    response = await client.delete(f"/v1/categories/{category['id']}", headers=bob)
    assert response.status_code == 404

    response = await client.post(
        "/v1/categories",
        json={"name": "Child", "kind": "expense", "parent_id": category["id"]},
        headers=bob,
    )
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "invalid_input"

    response = await client.get("/v1/categories", headers=alice)
    assert [item["id"] for item in response.json()] == [category["id"]]
