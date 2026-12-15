"""Extract a canonical CSV table from a text-based PDF statement.

Scanned PDFs have no extractable table; this module renders bounded page images
and the OCR service turns them into receipt rows using the same CSV parser.
"""

from __future__ import annotations

import csv
import io
from collections.abc import Sequence

import pdfplumber
from PIL import Image as PILImage
from py_core.errors import AppError, ErrorCode

from fin_api.schemas import ImportMapping
from fin_api.services.csv_import import mapped_columns
from fin_api.services.ocr import MAX_IMAGE_BYTES, ReceiptPayload

MAX_OCR_PAGES = 10
OCR_RENDER_WIDTH = 1200
_OCR_JPEG_QUALITIES = (85, 70, 50)
_MAX_RENDER_DOWNSCALES = 4


def _normalized_rows(table: list[list[str | None]]) -> list[list[str]]:
    return [["" if cell is None else str(cell).strip() for cell in row] for row in table]


def extract_text_pdf_csv(raw: bytes, mapping: ImportMapping) -> tuple[str | None, int]:
    """Return the canonical CSV for the first matching table, or None when no table exists."""

    wanted = mapped_columns(mapping)
    first_header: list[str] | None = None
    pages = 0
    with pdfplumber.open(io.BytesIO(raw)) as pdf:
        pages = len(pdf.pages)
        for page in pdf.pages:
            for table in page.extract_tables():
                rows = _normalized_rows(table)
                if len(rows) < 2:
                    continue
                header = rows[0]
                if first_header is None:
                    first_header = header
                if all(column in header for column in wanted):
                    buffer = io.StringIO()
                    writer = csv.writer(buffer, delimiter=mapping.delimiter, lineterminator="\n")
                    writer.writerows(rows)
                    return buffer.getvalue(), pages

    if first_header is None:
        return None, pages
    missing = [column for column in wanted if column not in first_header]
    raise AppError(
        ErrorCode.INVALID_INPUT,
        "PDF table does not contain the mapped columns",
        details={"header": first_header, "missing": missing},
    )


def pdf_to_csv(raw: bytes, mapping: ImportMapping) -> str:
    """Text-only helper: return a matching table or the typed scanned-PDF error."""

    canonical, pages = extract_text_pdf_csv(raw, mapping)
    if canonical is None:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "PDF has no extractable table; OCR is required for scanned PDFs",
            details={"pages": pages},
        )
    return canonical


def _encode_bounded(image: PILImage.Image) -> bytes:
    """Encode a rendered page as JPEG under the OCR image size cap."""

    current = image
    for attempt in range(_MAX_RENDER_DOWNSCALES + 1):
        for quality in _OCR_JPEG_QUALITIES:
            buffer = io.BytesIO()
            current.save(buffer, format="JPEG", quality=quality)
            data = buffer.getvalue()
            if len(data) <= MAX_IMAGE_BYTES:
                return data
        if attempt < _MAX_RENDER_DOWNSCALES:
            current = current.resize((max(1, current.width // 2), max(1, current.height // 2)))
    raise AppError(
        ErrorCode.INVALID_INPUT,
        "rendered PDF page is too large",
        details={"max_bytes": MAX_IMAGE_BYTES},
    )


def render_pdf_pages(raw: bytes, *, max_pages: int = MAX_OCR_PAGES) -> list[bytes]:
    """Render at most max_pages pages to bounded JPEG images without storing them."""

    images: list[bytes] = []
    with pdfplumber.open(io.BytesIO(raw)) as pdf:
        for page in pdf.pages[: max(0, max_pages)]:
            rendered = page.to_image(width=OCR_RENDER_WIDTH).original.convert("RGB")
            images.append(_encode_bounded(rendered))
    return images


def _format_amount_minor(amount_minor: int) -> str:
    sign = "-" if amount_minor < 0 else ""
    units, cents = divmod(abs(amount_minor), 100)
    return f"{sign}{units}.{cents:02d}"


def receipts_to_csv(mapping: ImportMapping, receipts: Sequence[ReceiptPayload]) -> str:
    """Build canonical CSV rows with every mapped column populated from receipts."""

    columns = mapped_columns(mapping)
    buffer = io.StringIO()
    writer = csv.writer(buffer, delimiter=mapping.delimiter, lineterminator="\n")
    writer.writerow(columns)
    merchant_column = mapping.counterparty_column or mapping.description_column
    for receipt in receipts:
        try:
            date_text = receipt.date.strftime(mapping.date_format)
        except ValueError:
            date_text = receipt.date.isoformat()
        values: dict[str, str] = {
            mapping.date_column: date_text,
            mapping.amount_column: _format_amount_minor(receipt.amount_minor),
        }
        if merchant_column is not None:
            values[merchant_column] = receipt.merchant
        if mapping.currency_column is not None:
            values[mapping.currency_column] = receipt.currency
        if mapping.external_id_column is not None:
            values[mapping.external_id_column] = ""
        writer.writerow([values.get(column, "") for column in columns])
    return buffer.getvalue()
