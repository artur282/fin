"""Import mapping inference and counterparty normalization."""

from __future__ import annotations

import base64
from collections.abc import AsyncIterator, Callable

import httpx
import pytest
from fastapi import FastAPI

from fin_api.services.import_mapping import detect_delimiter, parse_csv_rows
from tests.helpers import auth_headers, create_account

TEST_MASTER_KEY = base64.b64encode(b"a" * 32).decode()


@pytest.fixture
async def ai_client(make_app: Callable[..., FastAPI]) -> AsyncIterator[httpx.AsyncClient]:
    app = make_app(master_key=TEST_MASTER_KEY)
    transport = httpx.ASGITransport(app=app, raise_app_exceptions=False)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        yield client


def test_detect_delimiter_and_parse_rows() -> None:
    content = "Fecha;Importe;Comercio\n15/01/2026;-12,50;Tienda\n"
    assert detect_delimiter(content) == ";"
    rows, delimiter = parse_csv_rows(content)
    assert delimiter == ";"
    assert rows[0] == ["Fecha", "Importe", "Comercio"]


async def test_infer_mapping_uses_spanish_headers_and_date_format(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    content = (
        "Fecha;Importe;Comercio;Concepto;Moneda\n"
        "15/01/2026;-12,50;MERPAGO*TIENDA;Compra semanal;EUR\n"
        "16/01/2026;-7,20;MERPAGO*TIENDA;Compra diaria;EUR\n"
    )
    response = await client.post(
        "/v1/imports/infer-mapping",
        json={"filename": "bank.csv", "content": content},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["source"] == "rules"
    assert body["confidence"] >= 80
    mapping = body["mapping"]
    assert mapping["delimiter"] == ";"
    assert mapping["date_column"] == "Fecha"
    assert mapping["amount_column"] == "Importe"
    assert mapping["counterparty_column"] == "Comercio"
    assert mapping["description_column"] == "Concepto"
    assert mapping["currency_column"] == "Moneda"
    assert mapping["date_format"] == "%d/%m/%Y"
    assert body["columns"] == ["Fecha", "Importe", "Comercio", "Concepto", "Moneda"]


async def test_infer_mapping_falls_back_when_headers_are_unknown(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client, email="infer-fallback@example.com")
    content = "alpha,beta\n2026-01-10,-12.50\n"
    response = await client.post(
        "/v1/imports/infer-mapping",
        json={"filename": "bank.csv", "content": content},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["source"] == "rules"
    assert body["confidence"] == 20
    assert body["mapping"]["date_column"] == "alpha"
    assert body["mapping"]["amount_column"] == "beta"


async def test_infer_mapping_uses_mock_ai_fallback(
    ai_client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(ai_client, email="infer-ai@example.com")
    created = await ai_client.post(
        "/v1/ai/providers",
        json={"provider": "mock", "model": "mock-1"},
        headers=headers,
    )
    assert created.status_code == 201
    response = await ai_client.post(
        "/v1/imports/infer-mapping",
        json={"filename": "bank.csv", "content": "alpha,beta\n2026-01-10,-12.50\n"},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["source"] == "ai"
    assert body["confidence"] == 40


async def test_normalize_counterparty_is_opt_in_during_preview_and_commit(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client, email="import-normalize@example.com")
    account = await create_account(client, headers)
    content = "date,amount,counterparty\n2026-01-10,-12.50,MERPAGO*TIENDA\n"
    base_mapping = {
        "delimiter": ",",
        "date_column": "date",
        "amount_column": "amount",
        "counterparty_column": "counterparty",
        "date_format": "%Y-%m-%d",
    }
    raw = await client.post(
        "/v1/imports/preview",
        json={
            "account_id": account["id"],
            "filename": "raw.csv",
            "content": content,
            "mapping": base_mapping,
        },
        headers=headers,
    )
    assert raw.status_code == 201, raw.text
    assert raw.json()["rows"][0]["counterparty"] == "MERPAGO*TIENDA"

    normalized = await client.post(
        "/v1/imports/preview",
        json={
            "account_id": account["id"],
            "filename": "clean.csv",
            "content": "date,amount,counterparty\n2026-01-11,-20.00,MERPAGO*TIENDA\n",
            "mapping": {**base_mapping, "normalize_counterparty": True},
        },
        headers=headers,
    )
    assert normalized.status_code == 201, normalized.text
    assert normalized.json()["rows"][0]["counterparty"] == "Tienda"

    commit = await client.post(
        f"/v1/imports/{normalized.json()['import_id']}/commit", headers=headers
    )
    assert commit.status_code == 200, commit.text
    assert commit.json()["created"] == 1
    rows = (await client.get("/v1/transactions", headers=headers)).json()["items"]
    assert [row["counterparty"] for row in rows] == ["Tienda"]
