"""PDF imports: table extraction, preview, commit, history and rejections."""

from __future__ import annotations

import base64
import hashlib
import io
from typing import Any

import httpx
from reportlab.lib import colors
from reportlab.lib.pagesizes import A4
from reportlab.platypus import SimpleDocTemplate, Table, TableStyle

from tests.helpers import auth_headers, create_account

PDF_ROWS = [
    ["Date", "Amount", "Payee", "Description"],
    ["2026-12-01", "-12.50", "Mercadona", "Weekly groceries"],
    ["2026-12-02", "1234.56", "ACME", "Salary"],
    ["2026-12-03", "-9.99", "Cafe", "Coffee"],
]


def _pdf(rows: list[list[str]]) -> bytes:
    """Build a text-based PDF with a ruled table, as bank statements have."""

    buffer = io.BytesIO()
    document = SimpleDocTemplate(buffer, pagesize=A4)
    table = Table(rows)
    table.setStyle(TableStyle([("GRID", (0, 0), (-1, -1), 0.5, colors.black)]))
    document.build([table])
    return buffer.getvalue()


def _blank_pdf() -> bytes:
    buffer = io.BytesIO()
    SimpleDocTemplate(buffer, pagesize=A4).build([])
    return buffer.getvalue()


def _mapping(**overrides: Any) -> dict[str, Any]:
    mapping: dict[str, Any] = {
        "delimiter": ",",
        "date_column": "Date",
        "amount_column": "Amount",
        "description_column": "Description",
        "counterparty_column": "Payee",
        "date_format": "%Y-%m-%d",
    }
    mapping.update(overrides)
    return mapping


def _pdf_body(account_id: str, raw: bytes, mapping: dict[str, Any] | None = None) -> dict[str, Any]:
    return {
        "account_id": account_id,
        "filename": "statement.pdf",
        "content_base64": base64.b64encode(raw).decode("ascii"),
        "mapping": mapping or _mapping(),
    }


async def _commit(
    client: httpx.AsyncClient, headers: dict[str, str], import_id: str
) -> dict[str, Any]:
    response = await client.post(f"/v1/imports/{import_id}/commit", headers=headers)
    assert response.status_code == 200, response.text
    return response.json()


async def test_pdf_preview_commit_and_history(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    raw = _pdf(PDF_ROWS)

    response = await client.post(
        "/v1/imports/preview-pdf", json=_pdf_body(account["id"], raw), headers=headers
    )
    assert response.status_code == 201, response.text
    preview = response.json()
    assert preview["rows_ok"] == 3
    assert preview["rows_error"] == 0
    assert preview["duplicates"] == 0
    assert [
        (row["date"], row["amount_minor"], row["currency"], row["counterparty"])
        for row in preview["rows"]
    ] == [
        ("2026-12-01", -1250, "EUR", "Mercadona"),
        ("2026-12-02", 123456, "EUR", "ACME"),
        ("2026-12-03", -999, "EUR", "Cafe"),
    ]
    assert [row["error"] for row in preview["rows"]] == [None, None, None]

    expected_hash = hashlib.sha256(raw).hexdigest()
    response = await client.get(f"/v1/imports/{preview['import_id']}", headers=headers)
    assert response.status_code == 200, response.text
    detail = response.json()
    assert detail["source_format"] == "pdf"
    assert detail["file_hash"] == expected_hash
    assert len(detail["file_hash"]) == 64

    response = await client.get("/v1/imports", headers=headers)
    assert response.status_code == 200, response.text
    history = response.json()
    assert history[0]["id"] == preview["import_id"]
    assert history[0]["source_format"] == "pdf"
    assert history[0]["file_hash"] == expected_hash

    committed = await _commit(client, headers, preview["import_id"])
    assert committed == {
        "import_id": preview["import_id"],
        "created": 3,
        "skipped": 0,
        "errors": 0,
        "status": "committed",
    }

    response = await client.get("/v1/transactions", headers=headers)
    items = response.json()["items"]
    assert len(items) == 3
    assert {item["amount_minor"] for item in items} == {-1250, 123456, -999}
    assert all(item["source"] == "import" for item in items)
    assert all(item["account_id"] == account["id"] for item in items)

    recommitted = await _commit(client, headers, preview["import_id"])
    assert recommitted == {
        "import_id": preview["import_id"],
        "created": 0,
        "skipped": 3,
        "errors": 0,
        "status": "committed",
    }
    response = await client.get("/v1/transactions", headers=headers)
    assert len(response.json()["items"]) == 3


async def test_pdf_uses_the_mapping_delimiter_for_the_canonical_csv(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)

    response = await client.post(
        "/v1/imports/preview-pdf",
        json=_pdf_body(account["id"], _pdf(PDF_ROWS), _mapping(delimiter=";")),
        headers=headers,
    )
    assert response.status_code == 201, response.text
    assert response.json()["rows_ok"] == 3


async def test_pdf_missing_mapped_columns_reports_header_and_missing(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    raw = _pdf(
        [
            ["Date", "Amount", "Notes"],
            ["2026-12-01", "-5.00", "Coffee"],
        ]
    )

    response = await client.post(
        "/v1/imports/preview-pdf", json=_pdf_body(account["id"], raw), headers=headers
    )
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == "PDF table does not contain the mapped columns"
    assert error["details"]["header"] == ["Date", "Amount", "Notes"]
    assert error["details"]["missing"] == ["Description", "Payee"]
    assert (await client.get("/v1/imports", headers=headers)).json() == []


async def test_pdf_without_tables_is_rejected_as_unsupported_scan(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)

    response = await client.post(
        "/v1/imports/preview-pdf",
        json=_pdf_body(account["id"], _blank_pdf()),
        headers=headers,
    )
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert "OCR" in error["message"]
    assert "pages" in error["details"]
    assert (await client.get("/v1/imports", headers=headers)).json() == []


async def test_pdf_invalid_base64_is_rejected(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    body = {
        "account_id": account["id"],
        "filename": "statement.pdf",
        "content_base64": "not base64!!",
        "mapping": _mapping(),
    }

    response = await client.post("/v1/imports/preview-pdf", json=body, headers=headers)
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == "content_base64 is not valid base64"
    assert (await client.get("/v1/imports", headers=headers)).json() == []


async def test_pdf_over_size_limit_is_rejected(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    oversized = b"\x00" * (10 * 1024 * 1024 + 1)
    body = {
        "account_id": account["id"],
        "filename": "statement.pdf",
        "content_base64": base64.b64encode(oversized).decode("ascii"),
        "mapping": _mapping(),
    }

    response = await client.post("/v1/imports/preview-pdf", json=body, headers=headers)
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["message"] == "import is too large"
    assert error["details"] == {"bytes": len(oversized), "max_bytes": 10 * 1024 * 1024}
    assert (await client.get("/v1/imports", headers=headers)).json() == []


async def test_pdf_preview_requires_owned_account(client: httpx.AsyncClient) -> None:
    owner = await auth_headers(client, email="owner@example.com")
    account = await create_account(client, owner)
    stranger = await auth_headers(client, email="stranger@example.com")

    response = await client.post(
        "/v1/imports/preview-pdf",
        json=_pdf_body(account["id"], _pdf(PDF_ROWS)),
        headers=stranger,
    )
    assert response.status_code == 404, response.text
    assert response.json()["error"]["code"] == "not_found"
    assert (await client.get("/v1/imports", headers=stranger)).json() == []
