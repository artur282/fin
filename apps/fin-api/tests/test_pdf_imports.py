"""PDF imports: table extraction, preview, commit, history and rejections."""

from __future__ import annotations

import base64
import hashlib
import io
from typing import Any

import httpx
import pytest
from PIL import Image, ImageDraw
from py_core.errors import AppError, ErrorCode
from reportlab.lib import colors
from reportlab.lib.pagesizes import A4
from reportlab.lib.pdfencrypt import StandardEncryption
from reportlab.platypus import Image as PDFImage
from reportlab.platypus import PageBreak, SimpleDocTemplate, Table, TableStyle
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncEngine, AsyncSession

from fin_api.models import AIUsage
from fin_api.schemas import MAX_IMPORT_BASE64_CHARS
from fin_api.services.pdf_import import render_pdf_pages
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


def _encrypted_pdf() -> bytes:
    buffer = io.BytesIO()
    document = SimpleDocTemplate(buffer, pagesize=A4, encrypt=StandardEncryption("secret"))
    table = Table(PDF_ROWS)
    table.setStyle(TableStyle([("GRID", (0, 0), (-1, -1), 0.5, colors.black)]))
    document.build([table])
    return buffer.getvalue()


def _many_pages_pdf(pages: int) -> bytes:
    buffer = io.BytesIO()
    story: list[Any] = []
    for index in range(pages):
        if index:
            story.append(PageBreak())
        story.append(Table([["Page"]]))
    SimpleDocTemplate(buffer, pagesize=A4).build(story)
    return buffer.getvalue()


def _image_only_pdf(pages: int = 1) -> bytes:
    """Build a scanned-like PDF: raster images only, with no extractable text."""

    image = Image.new("RGB", (320, 160), color="white")
    draw = ImageDraw.Draw(image)
    draw.rectangle((20, 20, 300, 140), outline="black", width=4)
    draw.line((30, 60, 290, 60), fill="black", width=3)
    draw.line((30, 100, 220, 100), fill="black", width=3)
    encoded = io.BytesIO()
    image.save(encoded, format="PNG")
    buffer = io.BytesIO()
    story: list[Any] = []
    for index in range(pages):
        if index:
            story.append(PageBreak())
        encoded.seek(0)
        story.append(PDFImage(encoded, width=300, height=150))
    SimpleDocTemplate(buffer, pagesize=A4).build(story)
    return buffer.getvalue()


async def _add_mock(client: httpx.AsyncClient, headers: dict[str, str]) -> dict[str, Any]:
    response = await client.post(
        "/v1/ai/providers",
        json={"provider": "mock", "model": "mock-1"},
        headers=headers,
    )
    assert response.status_code == 201, response.text
    return response.json()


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


async def test_pdf_without_tables_is_typed_ocr_unavailable_without_provider(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)

    response = await client.post(
        "/v1/imports/preview-pdf",
        json=_pdf_body(account["id"], _blank_pdf()),
        headers=headers,
    )
    assert response.status_code == 503, response.text
    error = response.json()["error"]
    assert error["code"] == "ai_unavailable"
    assert "vision" in error["message"]
    assert error["details"]["reason"] == "no_vision_provider"
    assert (await client.get("/v1/imports", headers=headers)).json() == []


async def test_blank_pdf_with_mock_is_typed_invalid_input(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await _add_mock(client, headers)

    response = await client.post(
        "/v1/imports/preview-pdf",
        json=_pdf_body(account["id"], _blank_pdf()),
        headers=headers,
    )
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == "PDF has no pages to OCR"
    assert error["details"] == {"pages": 0}
    assert (await client.get("/v1/imports", headers=headers)).json() == []


async def test_scanned_pdf_uses_mock_ocr_in_preview_commit_and_ledger(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await _add_mock(client, headers)
    raw = _image_only_pdf()

    response = await client.post(
        "/v1/imports/preview-pdf", json=_pdf_body(account["id"], raw), headers=headers
    )
    assert response.status_code == 201, response.text
    preview = response.json()
    assert preview["rows_ok"] == 1
    assert preview["rows_error"] == 0
    assert preview["duplicates"] == 0
    row = preview["rows"][0]
    assert row["date"] == "2026-01-15"
    assert row["amount_minor"] == 1250
    assert row["currency"] == "EUR"
    assert row["counterparty"] == "Mock Merchant"
    assert row["description"] is None
    assert row["error"] is None

    expected_hash = hashlib.sha256(raw).hexdigest()
    detail = (await client.get(f"/v1/imports/{preview['import_id']}", headers=headers)).json()
    assert detail["source_format"] == "pdf"
    assert detail["file_hash"] == expected_hash

    committed = await _commit(client, headers, preview["import_id"])
    assert committed["created"] == 1
    items = (await client.get("/v1/transactions", headers=headers)).json()["items"]
    assert len(items) == 1
    assert items[0]["date"] == "2026-01-15"
    assert items[0]["amount_minor"] == 1250
    assert items[0]["counterparty"] == "Mock Merchant"
    assert items[0]["source"] == "import"

    async with AsyncSession(db) as session:
        rows = list(await session.scalars(select(AIUsage)))
    assert len(rows) == 1
    assert rows[0].kind == "ocr"
    assert rows[0].provider == "mock"
    assert rows[0].total_tokens > 0
    assert rows[0].cost_micros == 0


async def test_scanned_pdf_respects_mapping_date_format_and_columns(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await _add_mock(client, headers)
    mapping = _mapping(
        delimiter=";",
        date_format="%d/%m/%Y",
        counterparty_column=None,
        description_column="Description",
    )

    response = await client.post(
        "/v1/imports/preview-pdf",
        json=_pdf_body(account["id"], _image_only_pdf(), mapping),
        headers=headers,
    )
    assert response.status_code == 201, response.text
    row = response.json()["rows"][0]
    assert row["date"] == "2026-01-15"
    assert row["amount_minor"] == 1250
    assert row["currency"] == "EUR"
    assert row["description"] == "Mock Merchant"
    assert row["counterparty"] is None


async def test_scanned_pdf_without_provider_is_typed_unavailable(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)

    response = await client.post(
        "/v1/imports/preview-pdf",
        json=_pdf_body(account["id"], _image_only_pdf()),
        headers=headers,
    )
    assert response.status_code == 503, response.text
    error = response.json()["error"]
    assert error["code"] == "ai_unavailable"
    assert error["details"]["reason"] == "no_vision_provider"
    assert (await client.get("/v1/imports", headers=headers)).json() == []


def test_render_pdf_pages_is_bounded_and_returns_decodable_images() -> None:
    raw = _image_only_pdf(pages=12)

    pages = render_pdf_pages(raw)

    assert len(pages) == 10
    for page in pages:
        assert page.startswith(b"\xff\xd8\xff")
        assert 0 < len(page) <= 5 * 1024 * 1024
        with Image.open(io.BytesIO(page)) as decoded:
            assert decoded.width > 0
            assert decoded.height > 0


async def test_pdf_missing_mapped_columns_does_not_fall_back_to_ocr(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    await _add_mock(client, headers)
    raw = _pdf([["Date", "Amount", "Notes"], ["2026-12-01", "-5.00", "Coffee"]])

    response = await client.post(
        "/v1/imports/preview-pdf", json=_pdf_body(account["id"], raw), headers=headers
    )
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == "PDF table does not contain the mapped columns"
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


async def test_corrupt_pdf_is_typed_invalid_input(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)

    response = await client.post(
        "/v1/imports/preview-pdf",
        json=_pdf_body(account["id"], b"%PDF-1.4 not a pdf"),
        headers=headers,
    )
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == "PDF could not be read"
    assert error["details"]["reason"] == "invalid_pdf"
    assert (await client.get("/v1/imports", headers=headers)).json() == []


async def test_encrypted_pdf_is_typed_invalid_input(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)

    response = await client.post(
        "/v1/imports/preview-pdf",
        json=_pdf_body(account["id"], _encrypted_pdf()),
        headers=headers,
    )
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == "encrypted PDF is not supported"
    assert error["details"]["reason"] == "encrypted_pdf"
    assert (await client.get("/v1/imports", headers=headers)).json() == []


async def test_header_only_pdf_table_is_typed_invalid_input(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    header = ["Date", "Amount", "Payee", "Description"]

    response = await client.post(
        "/v1/imports/preview-pdf",
        json=_pdf_body(account["id"], _pdf([header])),
        headers=headers,
    )
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == "PDF table has no data rows"
    assert error["details"]["header"] == header
    assert (await client.get("/v1/imports", headers=headers)).json() == []


async def test_pdf_over_page_cap_is_typed_invalid_input(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)

    response = await client.post(
        "/v1/imports/preview-pdf",
        json=_pdf_body(account["id"], _many_pages_pdf(51)),
        headers=headers,
    )
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == "PDF has too many pages"
    assert error["details"] == {"pages": 51, "max_pages": 50}
    assert (await client.get("/v1/imports", headers=headers)).json() == []


async def test_pdf_over_row_cap_is_typed_invalid_input(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    rows = [["Header", "Value"]] + [["1", "2"] for _ in range(1000)]

    response = await client.post(
        "/v1/imports/preview-pdf",
        json=_pdf_body(account["id"], _pdf(rows)),
        headers=headers,
    )
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == "PDF table has too many rows"
    assert error["details"]["max_rows"] == 1000
    assert error["details"]["rows"] > 1000
    assert (await client.get("/v1/imports", headers=headers)).json() == []


async def test_pdf_over_cell_cap_is_typed_invalid_input(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    rows = [["H"] * 101 for _ in range(101)]

    response = await client.post(
        "/v1/imports/preview-pdf",
        json=_pdf_body(account["id"], _pdf(rows)),
        headers=headers,
    )
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == "PDF table has too many cells"
    assert error["details"]["max_cells"] == 10000
    assert error["details"]["cells"] > 10000
    assert (await client.get("/v1/imports", headers=headers)).json() == []


def test_render_pdf_pages_wraps_corrupt_pdf_as_invalid_input() -> None:
    with pytest.raises(AppError) as excinfo:
        render_pdf_pages(b"%PDF-1.4 not a pdf")
    assert excinfo.value.code is ErrorCode.INVALID_INPUT
    assert excinfo.value.message == "PDF could not be read"


async def test_pdf_base64_over_schema_cap_is_rejected(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    account = await create_account(client, headers)
    body = {
        "account_id": account["id"],
        "filename": "statement.pdf",
        "content_base64": "A" * (MAX_IMPORT_BASE64_CHARS + 1),
        "mapping": _mapping(),
    }

    response = await client.post("/v1/imports/preview-pdf", json=body, headers=headers)
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_input"
    assert error["message"] == "request validation failed"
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
