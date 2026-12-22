"""Transactions: CRUD, filters, cursor pagination and bulk categorization."""

from __future__ import annotations

from uuid import UUID, uuid4

import httpx

from tests.helpers import auth_headers, create_account, create_category, create_transaction


def _ids(response: httpx.Response) -> list[str]:
    return [item["id"] for item in response.json()["items"]]


async def test_transaction_crud(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    category = await create_category(client, headers)

    response = await client.post(
        "/v1/transactions",
        json={
            "account_id": account["id"],
            "date": "2026-12-01",
            "amount_minor": -1250,
            "currency": "EUR",
            "counterparty": "Mercadona",
            "description": "Weekly groceries",
            "category_id": category["id"],
        },
        headers=headers,
    )
    assert response.status_code == 201, response.text
    created = response.json()
    assert created["account_id"] == account["id"]
    assert created["date"] == "2026-12-01"
    assert created["amount_minor"] == -1250
    assert created["currency"] == "EUR"
    assert created["counterparty"] == "Mercadona"
    assert created["category_id"] == category["id"]
    assert created["source"] == "manual"
    assert created["version"] == 1
    transaction_id = created["id"]

    response = await client.get(f"/v1/transactions/{transaction_id}", headers=headers)
    assert response.status_code == 200
    assert response.json()["id"] == transaction_id

    response = await client.patch(
        f"/v1/transactions/{transaction_id}",
        json={"amount_minor": -1500, "description": "Groceries and cleaning"},
        headers=headers,
    )
    assert response.status_code == 200
    updated = response.json()
    assert updated["amount_minor"] == -1500
    assert updated["description"] == "Groceries and cleaning"
    assert updated["version"] == 2

    response = await client.delete(f"/v1/transactions/{transaction_id}", headers=headers)
    assert response.status_code == 204

    response = await client.get(f"/v1/transactions/{transaction_id}", headers=headers)
    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"

    response = await client.get("/v1/transactions", headers=headers)
    assert response.json()["items"] == []


async def test_filter_by_date_range(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    early = await create_transaction(client, headers, account["id"], date="2026-12-01")
    middle = await create_transaction(client, headers, account["id"], date="2026-12-15")
    late = await create_transaction(client, headers, account["id"], date="2026-12-31")

    response = await client.get("/v1/transactions", params={"from": "2026-12-10"}, headers=headers)
    assert response.status_code == 200
    assert _ids(response) == [late["id"], middle["id"]]

    response = await client.get("/v1/transactions", params={"to": "2026-12-10"}, headers=headers)
    assert _ids(response) == [early["id"]]

    response = await client.get(
        "/v1/transactions",
        params={"from": "2026-12-10", "to": "2026-12-20"},
        headers=headers,
    )
    assert _ids(response) == [middle["id"]]


async def test_filter_by_account(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    checking = await create_account(client, headers, name="Checking")
    savings = await create_account(client, headers, name="Savings")
    checking_transaction = await create_transaction(client, headers, checking["id"])
    await create_transaction(client, headers, savings["id"], counterparty="Bank")

    response = await client.get(
        "/v1/transactions", params={"account_id": checking["id"]}, headers=headers
    )
    assert response.status_code == 200
    assert _ids(response) == [checking_transaction["id"]]


async def test_filter_by_category(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    category = await create_category(client, headers, name="Groceries")
    categorized = await create_transaction(
        client, headers, account["id"], category_id=category["id"]
    )
    await create_transaction(client, headers, account["id"], counterparty="Uncategorized")

    response = await client.get(
        "/v1/transactions", params={"category_id": category["id"]}, headers=headers
    )
    assert response.status_code == 200
    assert _ids(response) == [categorized["id"]]


async def test_filter_by_currency(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    eur_account = await create_account(client, headers, name="Euro account")
    usd_account = await create_account(client, headers, name="Dollar account", currency="USD")
    await create_transaction(client, headers, eur_account["id"])
    dollars = await create_transaction(
        client, headers, usd_account["id"], currency="USD", counterparty="Amazon"
    )

    response = await client.get("/v1/transactions", params={"currency": "usd"}, headers=headers)
    assert response.status_code == 200
    assert _ids(response) == [dollars["id"]]


async def test_filter_by_text(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    groceries = await create_transaction(
        client,
        headers,
        account["id"],
        counterparty="Mercadona",
        description="Weekly groceries",
    )
    bill = await create_transaction(
        client,
        headers,
        account["id"],
        counterparty="Iberdrola",
        description="Electricity bill",
    )

    response = await client.get("/v1/transactions", params={"q": "merc"}, headers=headers)
    assert _ids(response) == [groceries["id"]]

    response = await client.get("/v1/transactions", params={"q": "ELECTRICITY"}, headers=headers)
    assert _ids(response) == [bill["id"]]

    response = await client.get("/v1/transactions", params={"q": "missing"}, headers=headers)
    assert response.json()["items"] == []


async def test_cursor_pagination_orders_by_date_then_id(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await create_transaction(client, headers, account["id"], date="2026-12-05", amount_minor=-100)
    await create_transaction(client, headers, account["id"], date="2026-12-05", amount_minor=-200)
    await create_transaction(client, headers, account["id"], date="2026-12-05", amount_minor=-300)
    await create_transaction(client, headers, account["id"], date="2026-12-04", amount_minor=-400)
    await create_transaction(client, headers, account["id"], date="2026-12-01", amount_minor=-500)

    response = await client.get("/v1/transactions", headers=headers)
    assert response.status_code == 200
    everything = response.json()["items"]
    assert [item["date"] for item in everything] == [
        "2026-12-05",
        "2026-12-05",
        "2026-12-05",
        "2026-12-04",
        "2026-12-01",
    ]
    sort_keys = [(item["date"], UUID(item["id"])) for item in everything]
    assert sort_keys == sorted(sort_keys, key=lambda pair: (pair[0], pair[1]), reverse=True)
    all_ids = [item["id"] for item in everything]

    response = await client.get("/v1/transactions", params={"limit": 2}, headers=headers)
    assert response.status_code == 200
    first_page = response.json()
    assert len(first_page["items"]) == 2
    assert first_page["next_cursor"] is not None

    response = await client.get(
        "/v1/transactions",
        params={"limit": 2, "cursor": first_page["next_cursor"]},
        headers=headers,
    )
    second_page = response.json()
    assert len(second_page["items"]) == 2
    assert second_page["next_cursor"] is not None

    response = await client.get(
        "/v1/transactions",
        params={"limit": 2, "cursor": second_page["next_cursor"]},
        headers=headers,
    )
    third_page = response.json()
    assert len(third_page["items"]) == 1
    assert third_page["next_cursor"] is None

    paged_ids = [
        item["id"] for page in (first_page, second_page, third_page) for item in page["items"]
    ]
    assert paged_ids == all_ids


async def test_invalid_cursor_is_rejected(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await create_transaction(client, headers, account["id"])

    response = await client.get(
        "/v1/transactions", params={"cursor": "not-a-cursor"}, headers=headers
    )
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "invalid_input"


async def test_zero_amount_is_rejected(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)

    response = await client.post(
        "/v1/transactions",
        json={
            "account_id": account["id"],
            "date": "2026-12-01",
            "amount_minor": 0,
            "currency": "EUR",
        },
        headers=headers,
    )
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "invalid_input"

    response = await client.get("/v1/transactions", headers=headers)
    assert response.json()["items"] == []


async def test_currency_must_match_account(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)

    response = await client.post(
        "/v1/transactions",
        json={
            "account_id": account["id"],
            "date": "2026-12-01",
            "amount_minor": -1250,
            "currency": "USD",
        },
        headers=headers,
    )
    assert response.status_code == 400
    body = response.json()["error"]
    assert body["code"] == "invalid_input"
    assert body["details"] == {"account_currency": "EUR", "currency": "USD"}

    response = await client.get("/v1/transactions", headers=headers)
    assert response.json()["items"] == []


async def test_unknown_account_is_rejected(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account_id = str(uuid4())

    response = await client.post(
        "/v1/transactions",
        json={
            "account_id": account_id,
            "date": "2026-12-01",
            "amount_minor": -1250,
            "currency": "EUR",
        },
        headers=headers,
    )
    assert response.status_code == 404
    body = response.json()["error"]
    assert body["code"] == "not_found"
    assert body["details"]["account_id"] == account_id


async def test_transaction_category_kind_must_match_amount_sign(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    expense = await create_category(client, headers, name="Groceries", kind="expense")
    income = await create_category(client, headers, name="Salary", kind="income")

    positive_expense = await client.post(
        "/v1/transactions",
        json={
            "account_id": account["id"],
            "date": "2026-12-01",
            "amount_minor": 1000,
            "currency": "EUR",
            "category_id": expense["id"],
        },
        headers=headers,
    )
    assert positive_expense.status_code == 400
    assert positive_expense.json()["error"]["message"] == (
        "expense categories require a negative amount"
    )

    negative_income = await client.post(
        "/v1/transactions",
        json={
            "account_id": account["id"],
            "date": "2026-12-01",
            "amount_minor": -1000,
            "currency": "EUR",
            "category_id": income["id"],
        },
        headers=headers,
    )
    assert negative_income.status_code == 400
    assert negative_income.json()["error"]["message"] == (
        "income categories require a positive amount"
    )

    created = await create_transaction(
        client, headers, account["id"], amount_minor=-1000, category_id=expense["id"]
    )
    flipped = await client.patch(
        f"/v1/transactions/{created['id']}",
        json={"amount_minor": 1000},
        headers=headers,
    )
    assert flipped.status_code == 400
    assert flipped.json()["error"]["message"] == "expense categories require a negative amount"

    uncategorized = await client.patch(
        f"/v1/transactions/{created['id']}",
        json={"category_id": None, "amount_minor": 1000},
        headers=headers,
    )
    assert uncategorized.status_code == 200, uncategorized.text


async def test_bulk_categorize(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    category = await create_category(client, headers, name="Groceries")
    first = await create_transaction(client, headers, account["id"], counterparty="Mercadona")
    second = await create_transaction(client, headers, account["id"], counterparty="Lidl")
    missing = str(uuid4())

    response = await client.post(
        "/v1/transactions/bulk-categorize",
        json={
            "transaction_ids": [first["id"], missing, second["id"]],
            "category_id": category["id"],
        },
        headers=headers,
    )
    assert response.status_code == 200, response.text
    assert response.json() == {"updated": 2, "skipped": [missing]}

    response = await client.get(
        "/v1/transactions", params={"category_id": category["id"]}, headers=headers
    )
    items = response.json()["items"]
    assert {item["id"] for item in items} == {first["id"], second["id"]}
    assert all(item["version"] == 2 for item in items)

    response = await client.post(
        "/v1/transactions/bulk-categorize",
        json={"transaction_ids": [first["id"], second["id"]], "category_id": None},
        headers=headers,
    )
    assert response.status_code == 200
    assert response.json() == {"updated": 2, "skipped": []}

    response = await client.get(f"/v1/transactions/{first['id']}", headers=headers)
    assert response.json()["category_id"] is None


async def test_transactions_are_isolated_per_user(client: httpx.AsyncClient) -> None:
    alice = await auth_headers(client, email="alice@example.com")
    bob = await auth_headers(client, email="bob@example.com")
    alice_account = await create_account(client, alice, name="Alice checking")
    transaction = await create_transaction(client, alice, alice_account["id"])

    response = await client.get("/v1/transactions", headers=bob)
    assert response.status_code == 200
    assert response.json()["items"] == []

    response = await client.get(f"/v1/transactions/{transaction['id']}", headers=bob)
    assert response.status_code == 404

    response = await client.patch(
        f"/v1/transactions/{transaction['id']}", json={"notes": "mine now"}, headers=bob
    )
    assert response.status_code == 404

    response = await client.delete(f"/v1/transactions/{transaction['id']}", headers=bob)
    assert response.status_code == 404

    response = await client.post(
        "/v1/transactions",
        json={
            "account_id": alice_account["id"],
            "date": "2026-12-01",
            "amount_minor": -100,
            "currency": "EUR",
        },
        headers=bob,
    )
    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"

    response = await client.post(
        "/v1/transactions/bulk-categorize",
        json={"transaction_ids": [transaction["id"]], "category_id": None},
        headers=bob,
    )
    assert response.status_code == 200
    assert response.json() == {"updated": 0, "skipped": [transaction["id"]]}

    response = await client.get(f"/v1/transactions/{transaction['id']}", headers=alice)
    assert response.status_code == 200


async def test_transaction_amount_enforces_int64_bounds(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    max_value = 9_223_372_036_854_775_807

    for value in (max_value + 1, -max_value - 1):
        response = await client.post(
            "/v1/transactions",
            json={
                "account_id": account["id"],
                "date": "2026-12-01",
                "amount_minor": value,
                "currency": "EUR",
            },
            headers=headers,
        )
        assert response.status_code == 400, response.text
        assert response.json()["error"]["code"] == "invalid_input"

    response = await client.get("/v1/transactions", headers=headers)
    assert response.json()["items"] == []

    high = await create_transaction(client, headers, account["id"], amount_minor=max_value)
    low = await create_transaction(client, headers, account["id"], amount_minor=-max_value)
    assert high["amount_minor"] == max_value
    assert low["amount_minor"] == -max_value

    response = await client.patch(
        f"/v1/transactions/{high['id']}",
        json={"amount_minor": max_value + 1},
        headers=headers,
    )
    assert response.status_code == 400, response.text
    assert response.json()["error"]["code"] == "invalid_input"
