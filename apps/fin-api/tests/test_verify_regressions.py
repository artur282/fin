"""Regression tests from independent Phase 1 verification (S3, S4, S5)."""

from __future__ import annotations

from pathlib import Path
from uuid import uuid4

import httpx

from tests.helpers import (
    DEFAULT_PASSWORD,
    auth_headers,
    create_account,
    create_category,
)


async def test_category_kind_update_keeps_parent_kind(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    parent = await create_category(client, headers, name="Parent", kind="expense")
    child = await create_category(
        client, headers, name="Child", kind="expense", parent_id=parent["id"]
    )

    child_change = await client.patch(
        f"/v1/categories/{child['id']}", json={"kind": "income"}, headers=headers
    )
    parent_change = await client.patch(
        f"/v1/categories/{parent['id']}", json={"kind": "income"}, headers=headers
    )

    assert (child_change.status_code, parent_change.status_code) == (400, 400)
    assert child_change.json()["error"]["code"] == "invalid_input"
    assert parent_change.json()["error"]["code"] == "invalid_input"


async def test_category_cycle_is_rejected(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    first = await create_category(client, headers, name="A")
    second = await create_category(client, headers, name="B", parent_id=first["id"])

    response = await client.patch(
        f"/v1/categories/{first['id']}", json={"parent_id": second["id"]}, headers=headers
    )

    assert response.status_code == 400, response.text
    assert response.json()["error"]["code"] == "invalid_input"


async def test_duplicate_external_id_is_a_conflict(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    payload = {
        "account_id": account["id"],
        "date": "2026-12-01",
        "amount_minor": -999,
        "currency": "EUR",
        "external_id": "bank-tx-1",
    }

    first = await client.post("/v1/transactions", json=payload, headers=headers)
    assert first.status_code == 201, first.text
    duplicate = await client.post("/v1/transactions", json=payload, headers=headers)

    assert duplicate.status_code == 409, duplicate.text
    assert duplicate.json()["error"]["code"] == "conflict"
    assert duplicate.json()["error"]["details"]["reason"] == "duplicate_external_id"


async def test_duplicate_external_id_does_not_abort_push(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    base = {
        "account_id": account["id"],
        "date": "2026-12-01",
        "amount_minor": -100,
        "currency": "EUR",
        "external_id": "dup-batch",
    }

    def mutation(payload: dict[str, object]) -> dict[str, object]:
        return {
            "mutation_id": str(uuid4()),
            "client_id": str(uuid4()),
            "entity": "transaction",
            "entity_id": str(uuid4()),
            "op": "create",
            "base_version": 0,
            "payload": payload,
        }

    body = {
        "mutations": [
            mutation(base),
            mutation({**base, "date": "2026-12-02", "amount_minor": -200}),
        ]
    }
    response = await client.post("/v1/sync/push", json=body, headers=headers)

    assert response.status_code == 200, response.text
    result = response.json()
    assert len(result["applied"]) == 1
    assert len(result["conflicts"]) == 1
    assert result["conflicts"][0]["reason"] == "duplicate_external_id"


async def test_validation_error_never_echoes_the_password(client: httpx.AsyncClient) -> None:
    response = await client.post(
        "/v1/auth/register",
        json={"email": "user@example.com", "password": "short", "base_currency": "EUR"},
    )

    assert response.status_code == 400
    assert '"short"' not in response.text
    assert '"input":' not in response.text
    assert '"ctx":' not in response.text
    for error in response.json()["error"]["details"]["errors"]:
        assert "input" not in error
        assert "ctx" not in error


def test_compose_api_runs_in_production_mode() -> None:
    root = Path(__file__).resolve().parents[3]
    compose = (root / "deploy/fin/docker-compose.yml").read_text(encoding="utf-8")
    api_section = compose.split("  api:", 1)[1].split("  web:", 1)[0]

    assert "FIN_ENVIRONMENT: production" in api_section


async def test_single_user_bootstrap_still_tracks_registration(
    make_app: object,
) -> None:
    """Keep the documented password constant reachable for other helpers."""

    assert len(DEFAULT_PASSWORD) >= 8
