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
MAX_PDF_PAGES = 50
MAX_PDF_TABLE_ROWS = 1000
MAX_PDF_TABLE_CELLS = 10_000
OCR_RENDER_WIDTH = 1200
_OCR_JPEG_QUALITIES = (85, 70, 50)
_MAX_RENDER_DOWNSCALES = 4


def _normalized_rows(table: list[list[str | None]]) -> list[list[str]]:
    return [["" if cell is None else str(cell).strip() for cell in row] for row in table]


def _pdf_read_error(exc: Exception) -> AppError:
    message = str(exc)
    if "PDFPasswordIncorrect" in message or "encrypted" in message.lower():
        return AppError(
            ErrorCode.INVALID_INPUT,
            "encrypted PDF is not supported",
            details={"reason": "encrypted_pdf"},
        )
    return AppError(
        ErrorCode.INVALID_INPUT,
        "PDF could not be read",
        details={"reason": "invalid_pdf"},
    )


def extract_text_pdf_csv(raw: bytes, mapping: ImportMapping) -> tuple[str | None, int]:
    """Return the canonical CSV for the first matching table, or None when no table exists."""

    wanted = mapped_columns(mapping)
    first_header: list[str] | None = None
    header_only_header: list[str] | None = None
    pages = 0
    total_rows = 0
    total_cells = 0
    try:
        with pdfplumber.open(io.BytesIO(raw)) as pdf:
            pages = len(pdf.pages)
            if pages > MAX_PDF_PAGES:
                raise AppError(
                    ErrorCode.INVALID_INPUT,
                    "PDF has too many pages",
                    details={"pages": pages, "max_pages": MAX_PDF_PAGES},
                )
            for page in pdf.pages:
                for table in page.extract_tables():
                    total_rows += len(table)
                    total_cells += sum(len(row) for row in table)
                    if total_rows > MAX_PDF_TABLE_ROWS:
                        raise AppError(
                            ErrorCode.INVALID_INPUT,
                            "PDF table has too many rows",
                            details={"rows": total_rows, "max_rows": MAX_PDF_TABLE_ROWS},
                        )
                    if total_cells > MAX_PDF_TABLE_CELLS:
                        raise AppError(
                            ErrorCode.INVALID_INPUT,
                            "PDF table has too many cells",
                            details={"cells": total_cells, "max_cells": MAX_PDF_TABLE_CELLS},
                        )
                    rows = _normalized_rows(table)
                    if not rows:
                        continue
                    header = rows[0]
                    if first_header is None:
                        first_header = header
                    if len(rows) < 2:
                        if (
                            all(column in header for column in wanted)
                            and header_only_header is None
                        ):
                            header_only_header = header
                        continue
                    if all(column in header for column in wanted):
                        buffer = io.StringIO()
                        writer = csv.writer(
                            buffer, delimiter=mapping.delimiter, lineterminator="\n"
                        )
                        writer.writerows(rows)
                        return buffer.getvalue(), pages
    except AppError:
        raise
    except Exception as exc:
        raise _pdf_read_error(exc) from exc

    if first_header is None:
        return None, pages
    if header_only_header is not None:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "PDF table has no data rows",
            details={"header": header_only_header},
        )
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
    try:
        with pdfplumber.open(io.BytesIO(raw)) as pdf:
            for page in pdf.pages[: max(0, max_pages)]:
                rendered = page.to_image(width=OCR_RENDER_WIDTH).original.convert("RGB")
                images.append(_encode_bounded(rendered))
    except AppError:
        raise
    except Exception as exc:
        raise _pdf_read_error(exc) from exc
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


def extract_sample_rows(raw: bytes, *, max_rows: int = 6) -> list[list[str]]:
    """Return up to max_rows from the first text table for mapping inference."""

    try:
        with pdfplumber.open(io.BytesIO(raw)) as pdf:
            for page in pdf.pages[:3]:
                for table in page.extract_tables():
                    rows = _normalized_rows(table)
                    if rows:
                        return rows[:max_rows]
    except Exception as exc:
        raise _pdf_read_error(exc) from exc
    raise AppError(
        ErrorCode.INVALID_INPUT,
        "PDF has no extractable table; AI mapping inference needs a text table",
        details={"reason": "no_table"},
    )
