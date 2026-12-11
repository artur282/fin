"""Extract a canonical CSV table from a text-based PDF statement.

The module is deliberately free of database access and HTTP concerns: preview
extracts one table, then the existing CSV parser applies the same row rules.
"""

from __future__ import annotations

import csv
import io

import pdfplumber
from py_core.errors import AppError, ErrorCode

from fin_api.schemas import ImportMapping
from fin_api.services.csv_import import mapped_columns


def _normalized_rows(table: list[list[str | None]]) -> list[list[str]]:
    return [["" if cell is None else str(cell).strip() for cell in row] for row in table]


def pdf_to_csv(raw: bytes, mapping: ImportMapping) -> str:
    """Return the first table that contains every mapped column as canonical CSV.

    Scanned PDFs expose no extractable table, so v1 rejects them instead of
    guessing: OCR is out of scope.
    """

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
                    return buffer.getvalue()

    if first_header is None:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "PDF has no extractable table; scanned PDFs are not supported because v1 has no OCR",
            details={"pages": pages},
        )
    missing = [column for column in wanted if column not in first_header]
    raise AppError(
        ErrorCode.INVALID_INPUT,
        "PDF table does not contain the mapped columns",
        details={"header": first_header, "missing": missing},
    )
