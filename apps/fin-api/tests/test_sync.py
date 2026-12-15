"""Sync protocol tests: push, pull, bootstrap and the two-client offline proof."""

from __future__ import annotations

from datetime import UTC, datetime
from typing import Any
from uuid import UUID, uuid4

import httpx
from py_core.ids import uuid7

from tests.helpers import DEFAULT_PASSWORD, auth_headers, create_account


def account_data(name: str = "Checking") -> dict[str, Any]:
    return {
        "name": name,
        "type": "checking",
        "currency": "EUR",
        "opening_balance_minor": 0,
    }


def make_mutation(
    *,
    entity_id: UUID,
    op: str = "create",
    base_version: int = 0,
    payload: dict[str, Any] | None = None,
    entity: str = "account",
    mutation_id: UUID | None = None,
) -> dict[str, Any]:
    return {
        "mutation_id": str(mutation_id or uuid4()),
        "client_id": str(uuid4()),
        "entity": entity,
        "entity_id": str(entity_id),
        "op": op,
        "base_version": base_version,
        "payload": payload if payload is not None else {},
    }


async def push(
    client: httpx.AsyncClient, headers: dict[str, str], mutations: list[dict[str, Any]]
) -> dict[str, Any]:
    response = await client.post("/v1/sync/push", json={"mutations": mutations}, headers=headers)
    assert response.status_code == 200, response.text
    return response.json()


async def pull(
    client: httpx.AsyncClient,
    headers: dict[str, str],
    *,
    since: int = 0,
    limit: int = 200,
) -> dict[str, Any]:
    response = await client.get(
        "/v1/sync/pull", params={"since": since, "limit": limit}, headers=headers
    )
    assert response.status_code == 200, response.text
    return response.json()


async def login(client: httpx.AsyncClient, email: str = "user@example.com") -> dict[str, str]:
    response = await client.post(
        "/v1/auth/login",
        json={"email": email, "password": DEFAULT_PASSWORD, "device_name": "pytest"},
    )
    assert response.status_code == 200, response.text
    token = response.json()["tokens"]["access_token"]
    return {"Authorization": f"Bearer {token}"}


async def test_push_create_appends_change_and_replay_is_duplicate(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    entity_id = uuid4()
    mutation = make_mutation(entity_id=entity_id, payload=account_data())

    first = await push(client, headers, [mutation])
    assert first["conflicts"] == []
    assert len(first["applied"]) == 1
    applied = first["applied"][0]
    assert applied["mutation_id"] == mutation["mutation_id"]
    assert applied["entity_id"] == str(entity_id)
    assert applied["version"] == 1
    assert applied["duplicate"] is False
    assert isinstance(applied["seq"], int)
    assert first["next_seq"] == applied["seq"]

    changes = await pull(client, headers)
    assert len(changes["changes"]) == 1
    change = changes["changes"][0]
    assert change["seq"] == applied["seq"]
    assert change["entity"] == "account"
    assert change["entity_id"] == str(entity_id)
    assert change["op"] == "create"
    assert change["version"] == 1
    assert change["deleted_at"] is None
    assert change["payload"]["name"] == "Checking"

    replay = await push(client, headers, [mutation])
    assert replay["conflicts"] == []
    replayed = replay["applied"][0]
    assert replayed["mutation_id"] == mutation["mutation_id"]
    assert replayed["duplicate"] is True
    assert replayed["version"] == 1
    assert replayed["seq"] == applied["seq"]
    assert replay["next_seq"] == first["next_seq"]

    after_replay = await pull(client, headers)
    assert len(after_replay["changes"]) == 1


async def test_stale_base_version_conflicts_and_correct_version_applies(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    entity_id = uuid4()
    created = await push(
        client, headers, [make_mutation(entity_id=entity_id, payload=account_data())]
    )
    assert created["applied"][0]["version"] == 1

    stale = make_mutation(
        entity_id=entity_id, op="update", base_version=0, payload={"name": "Renamed"}
    )
    result = await push(client, headers, [stale])
    assert result["applied"] == []
    assert len(result["conflicts"]) == 1
    conflict = result["conflicts"][0]
    assert conflict["mutation_id"] == stale["mutation_id"]
    assert conflict["entity"] == "account"
    assert conflict["entity_id"] == str(entity_id)
    assert conflict["server_version"] == 1
    assert conflict["server_payload"]["name"] == "Checking"
    assert conflict["reason"] == "stale_base_version"

    unchanged = await pull(client, headers)
    assert len(unchanged["changes"]) == 1
    assert unchanged["changes"][0]["payload"]["name"] == "Checking"

    update = make_mutation(
        entity_id=entity_id, op="update", base_version=1, payload={"name": "Renamed"}
    )
    updated = await push(client, headers, [update])
    assert updated["conflicts"] == []
    assert updated["applied"][0]["version"] == 2

    changes = await pull(client, headers)
    assert [change["version"] for change in changes["changes"]] == [1, 2]
    assert changes["changes"][-1]["payload"]["name"] == "Renamed"


async def test_delete_bumps_version_and_pull_returns_tombstone(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    entity_id = uuid4()
    await push(client, headers, [make_mutation(entity_id=entity_id, payload=account_data())])

    deleted = await push(
        client, headers, [make_mutation(entity_id=entity_id, op="delete", base_version=1)]
    )
    assert deleted["conflicts"] == []
    assert deleted["applied"][0]["version"] == 2

    changes = await pull(client, headers)
    assert [change["op"] for change in changes["changes"]] == ["create", "delete"]
    tombstone = changes["changes"][-1]
    assert tombstone["version"] == 2
    assert tombstone["deleted_at"] is not None
    assert tombstone["payload"]["deleted_at"] is not None
    assert datetime.fromisoformat(tombstone["deleted_at"]) == datetime.fromisoformat(
        tombstone["payload"]["deleted_at"]
    )


async def test_two_client_offline_edit_converges_with_one_conflict(
    client: httpx.AsyncClient,
) -> None:
    token_a = await auth_headers(client)
    token_b = await login(client)
    entity_id = uuid4()

    created = await push(
        client, token_a, [make_mutation(entity_id=entity_id, payload=account_data())]
    )
    assert created["applied"][0]["version"] == 1

    b_snapshot = await pull(client, token_b)
    assert [change["version"] for change in b_snapshot["changes"]] == [1]
    assert b_snapshot["changes"][0]["payload"]["name"] == "Checking"

    updated = await push(
        client,
        token_a,
        [make_mutation(entity_id=entity_id, op="update", base_version=1, payload={"name": "A"})],
    )
    assert updated["applied"][0]["version"] == 2

    offline = make_mutation(entity_id=entity_id, op="update", base_version=1, payload={"name": "B"})
    result = await push(client, token_b, [offline])
    assert result["applied"] == []
    assert len(result["conflicts"]) == 1
    assert result["conflicts"][0]["server_version"] == 2
    assert result["conflicts"][0]["server_payload"]["name"] == "A"

    converged = await pull(client, token_b, since=b_snapshot["next_seq"])
    assert [change["version"] for change in converged["changes"]] == [2]
    assert converged["changes"][0]["payload"]["name"] == "A"

    snapshot = await client.get("/v1/sync/bootstrap", headers=token_b)
    assert snapshot.status_code == 200, snapshot.text
    body = snapshot.json()
    assert len(body["accounts"]) == 1
    assert body["accounts"][0]["name"] == "A"
    assert body["accounts"][0]["version"] == 2
    assert body["last_seq"] == converged["changes"][0]["seq"]

    everything = await pull(client, token_a, limit=500)
    seqs = [change["seq"] for change in everything["changes"]]
    assert seqs == sorted(seqs)
    assert len(seqs) == len(set(seqs))
    assert [(change["version"], change["op"]) for change in everything["changes"]] == [
        (1, "create"),
        (2, "update"),
    ]


async def test_rest_write_appears_in_pull(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers, name="REST account")

    body = await pull(client, headers)
    assert len(body["changes"]) == 1
    change = body["changes"][0]
    assert change["entity"] == "account"
    assert change["entity_id"] == account["id"]
    assert change["op"] == "create"
    assert change["version"] == account["version"]
    assert change["payload"]["name"] == "REST account"


async def test_pull_pagination(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    mutations = [
        make_mutation(entity_id=uuid4(), payload=account_data(name=f"Account {index}"))
        for index in range(3)
    ]
    pushed = await push(client, headers, mutations)
    seqs = [applied["seq"] for applied in pushed["applied"]]
    assert len(seqs) == 3

    first = await pull(client, headers, limit=2)
    assert [change["seq"] for change in first["changes"]] == seqs[:2]
    assert first["has_more"] is True
    assert first["next_seq"] == seqs[1]

    second = await pull(client, headers, since=first["next_seq"], limit=2)
    assert [change["seq"] for change in second["changes"]] == seqs[2:]
    assert second["has_more"] is False
    assert second["next_seq"] == seqs[2]


async def test_push_rejects_more_than_100_mutations(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    mutations = [
        make_mutation(entity_id=uuid4(), payload=account_data(name=f"Account {index}"))
        for index in range(101)
    ]
    response = await client.post("/v1/sync/push", json={"mutations": mutations}, headers=headers)
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "invalid_input"

    body = await pull(client, headers)
    assert body["changes"] == []


async def test_pull_isolates_users(client: httpx.AsyncClient) -> None:
    headers_a = await auth_headers(client, email="a@example.com")
    headers_b = await auth_headers(client, email="b@example.com")
    await push(client, headers_a, [make_mutation(entity_id=uuid4(), payload=account_data())])

    body = await pull(client, headers_b)
    assert body["changes"] == []
    assert body["next_seq"] == 0
    assert body["has_more"] is False


async def test_create_collision_with_another_users_id_leaks_nothing(
    client: httpx.AsyncClient,
) -> None:
    headers_a = await auth_headers(client, email="a@example.com")
    account = await create_account(client, headers_a, name="Secret account")
    headers_b = await auth_headers(client, email="b@example.com")

    response = await client.post(
        "/v1/sync/push",
        headers=headers_b,
        json={
            "mutations": [
                {
                    "mutation_id": str(uuid7()),
                    "entity": "account",
                    "entity_id": account["id"],
                    "op": "create",
                    "base_version": 0,
                    "payload": {
                        "name": "Mine",
                        "type": "cash",
                        "currency": "EUR",
                        "opening_balance_minor": 0,
                    },
                }
            ]
        },
    )

    assert response.status_code == 200, response.text
    conflict = response.json()["conflicts"][0]
    assert conflict["reason"] == "entity_exists"
    assert conflict["server_payload"] is None
    assert "Secret account" not in response.text


async def test_push_creates_archived_account_preserving_timestamp(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    entity_id = uuid4()
    payload = {
        **account_data(name="Restored archived"),
        "archived": True,
        "archived_at": "2025-01-02T03:04:05Z",
    }

    result = await push(client, headers, [make_mutation(entity_id=entity_id, payload=payload)])
    assert result["conflicts"] == []
    assert result["applied"][0]["version"] == 1

    snapshot = await client.get("/v1/sync/bootstrap", headers=headers)
    assert snapshot.status_code == 200, snapshot.text
    accounts = snapshot.json()["accounts"]
    assert len(accounts) == 1
    expected = datetime(2025, 1, 2, 3, 4, 5, tzinfo=UTC)
    assert datetime.fromisoformat(accounts[0]["archived_at"]) == expected

    changes = await pull(client, headers)
    assert datetime.fromisoformat(changes["changes"][0]["payload"]["archived_at"]) == expected
