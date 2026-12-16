"""Learned categorization rules and bulk deterministic categorization."""

from __future__ import annotations

import httpx

from tests.helpers import auth_headers, create_account, create_category, create_transaction


async def test_manual_correction_creates_rule_used_before_history(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    groceries = await create_category(client, headers, name="Groceries")
    first = await create_transaction(
        client,
        headers,
        account["id"],
        counterparty="MERPAGO*TIENDA",
    )

    patched = await client.patch(
        f"/v1/transactions/{first['id']}",
        json={"category_id": groceries["id"]},
        headers=headers,
    )
    assert patched.status_code == 200, patched.text

    rules = await client.get("/v1/ai/categorization-rules", headers=headers)
    assert rules.status_code == 200
    assert rules.json()[0]["match_pattern"] == "tienda"
    assert rules.json()[0]["category_name"] == "Groceries"

    second = await create_transaction(
        client,
        headers,
        account["id"],
        counterparty="Tienda",
        description=None,
        amount_minor=-2400,
    )
    suggestion = await client.post(
        "/v1/ai/categorize",
        json={"transaction_id": second["id"]},
        headers=headers,
    )
    assert suggestion.status_code == 200, suggestion.text
    body = suggestion.json()
    assert body["source"] == "rule"
    assert body["category_id"] == groceries["id"]
    assert body["confidence"] == 95
    assert body["applied"] is False

    deleted = await client.delete(
        f"/v1/ai/categorization-rules/{rules.json()[0]['id']}", headers=headers
    )
    assert deleted.status_code == 204
    after = await client.post(
        "/v1/ai/categorize",
        json={"transaction_id": second["id"]},
        headers=headers,
    )
    assert after.json()["source"] == "none"


async def test_bulk_categorize_previews_and_applies(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client, email="bulk@example.com")
    account = await create_account(client, headers)
    category = await create_category(client, headers, name="Transport")
    first = await create_transaction(
        client, headers, account["id"], counterparty="Metro", description="Metro card"
    )
    second = await create_transaction(
        client, headers, account["id"], counterparty="Metro", description="Metro again"
    )

    preview = await client.post("/v1/ai/categorize/bulk", json={"apply": False}, headers=headers)
    assert preview.status_code == 200, preview.text
    body = preview.json()
    assert body["applied"] == 0
    assert body["remaining_uncategorized"] == 2
    assert {item["transaction_id"] for item in body["items"]} == {
        first["id"],
        second["id"],
    }
    assert all(item["applied"] is False for item in body["items"])

    patched = await client.patch(
        f"/v1/transactions/{first['id']}",
        json={"category_id": category["id"]},
        headers=headers,
    )
    assert patched.status_code == 200

    applied = await client.post(
        "/v1/ai/categorize/bulk",
        json={"apply": True, "limit": 1},
        headers=headers,
    )
    assert applied.status_code == 200, applied.text
    result = applied.json()
    assert result["applied"] == 1
    assert result["items"][0]["source"] == "rule"
    assert result["remaining_uncategorized"] == 0

    rows = (await client.get("/v1/transactions", headers=headers)).json()["items"]
    assert next(row for row in rows if row["id"] == second["id"])["category_id"] == category["id"]


async def test_rules_delete_is_user_scoped(client: httpx.AsyncClient) -> None:
    alice = await auth_headers(client, email="rules-alice@example.com")
    bob = await auth_headers(client, email="rules-bob@example.com")
    account = await create_account(client, alice)
    category = await create_category(client, alice, name="Food")
    tx = await create_transaction(client, alice, account["id"], counterparty="Bakery")
    await client.patch(
        f"/v1/transactions/{tx['id']}",
        json={"category_id": category["id"]},
        headers=alice,
    )
    rule_id = (await client.get("/v1/ai/categorization-rules", headers=alice)).json()[0]["id"]
    assert (
        await client.delete(f"/v1/ai/categorization-rules/{rule_id}", headers=bob)
    ).status_code == 404
