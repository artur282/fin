"""HTTP helpers shared by the API tests."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any

import httpx

DEFAULT_PASSWORD = "correct horse battery staple"


@dataclass(frozen=True)
class SentMail:
    to: str
    subject: str
    text: str


class RecordingMailer:
    """In-memory mail sink injected into the app in tests."""

    def __init__(self) -> None:
        self.sent: list[SentMail] = []

    async def send(self, to: str, subject: str, text: str) -> None:
        self.sent.append(SentMail(to=to, subject=subject, text=text))


async def register(
    client: httpx.AsyncClient,
    *,
    email: str = "user@example.com",
    password: str = DEFAULT_PASSWORD,
    base_currency: str = "EUR",
) -> dict[str, Any]:
    response = await client.post(
        "/v1/auth/register",
        json={"email": email, "password": password, "base_currency": base_currency},
    )
    assert response.status_code == 201, response.text
    return response.json()


async def auth_headers(
    client: httpx.AsyncClient,
    *,
    email: str = "user@example.com",
    password: str = DEFAULT_PASSWORD,
) -> dict[str, str]:
    """Register (bootstrap) and log in, returning Authorization headers."""

    await register(client, email=email, password=password)
    response = await client.post(
        "/v1/auth/login",
        json={"email": email, "password": password, "device_name": "pytest"},
    )
    assert response.status_code == 200, response.text
    token = response.json()["tokens"]["access_token"]
    return {"Authorization": f"Bearer {token}"}


async def create_account(
    client: httpx.AsyncClient, headers: dict[str, str], **overrides: Any
) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "name": "Checking",
        "type": "checking",
        "currency": "EUR",
        "opening_balance_minor": 0,
    }
    payload.update(overrides)
    response = await client.post("/v1/accounts", json=payload, headers=headers)
    assert response.status_code == 201, response.text
    return response.json()


async def create_category(
    client: httpx.AsyncClient, headers: dict[str, str], **overrides: Any
) -> dict[str, Any]:
    payload: dict[str, Any] = {"name": "Groceries", "kind": "expense"}
    payload.update(overrides)
    response = await client.post("/v1/categories", json=payload, headers=headers)
    assert response.status_code == 201, response.text
    return response.json()


async def create_transaction(
    client: httpx.AsyncClient, headers: dict[str, str], account_id: str, **overrides: Any
) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "account_id": account_id,
        "date": "2026-12-01",
        "amount_minor": -1250,
        "currency": "EUR",
        "counterparty": "Mercadona",
        "description": "Weekly groceries",
    }
    payload.update(overrides)
    response = await client.post("/v1/transactions", json=payload, headers=headers)
    assert response.status_code == 201, response.text
    return response.json()
