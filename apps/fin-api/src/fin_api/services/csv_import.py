"""Parse bank CSV statements into candidate transaction rows.

The module is deliberately free of database access: preview and commit run the
same rules on the same content, so a row error is reproducible and never stops
its neighbours.
"""

from __future__ import annotations

import csv
import hashlib
import io
from dataclasses import dataclass
from datetime import date as DateOnly
from datetime import datetime
from decimal import Decimal, InvalidOperation
from typing import Any

from py_core.errors import AppError, ErrorCode

from fin_api.schemas import MAX_IMPORT_CONTENT_BYTES, ImportMapping
from fin_api.services.normalization import clean_counterparty

MAX_CONTENT_BYTES = MAX_IMPORT_CONTENT_BYTES
MAX_DATA_ROWS = 5000


@dataclass(frozen=True)
class ParsedRow:
    """One CSV data row, either valid or carrying a row-level error."""

    row_index: int
    date: DateOnly | None = None
    amount_minor: int | None = None
    currency: str | None = None
    counterparty: str | None = None
    description: str | None = None
    external_id: str | None = None
    error: str | None = None


def parse_amount(raw: str) -> int:
    """Parse a human-formatted amount into integer minor units.

    A dot is the decimal separator by default. Spaces are ignored, and commas
    or dots can act as thousands separators. When both separators appear, the
    rightmost one is the decimal separator; a lone comma is decimal only when
    it trails one or two digits. Parentheses mark a negative amount. Raises
    ValueError for anything that is not a non-zero amount with at most two
    decimal places.
    """

    text = "".join(raw.split())
    if not text:
        raise ValueError("amount is empty")

    negative = False
    if text.startswith("(") or text.endswith(")"):
        if not (text.startswith("(") and text.endswith(")")):
            raise ValueError(f"invalid amount: {raw!r}")
        negative = True
        text = text[1:-1]
    if text.startswith("-"):
        negative = True
        text = text[1:]
    elif text.startswith("+"):
        text = text[1:]
    if not text:
        raise ValueError(f"invalid amount: {raw!r}")

    comma = text.rfind(",")
    dot = text.rfind(".")
    if comma != -1 and dot != -1:
        decimal_separator: str | None = "," if comma > dot else "."
    elif dot != -1:
        # A lone dot is decimal; several dots can only be thousands separators.
        decimal_separator = "." if text.count(".") == 1 else None
    elif comma != -1:
        trailing = len(text) - comma - 1
        decimal_separator = "," if text.count(",") == 1 and 1 <= trailing <= 2 else None
    else:
        decimal_separator = None

    if decimal_separator is None:
        integer_part = text.replace(",", "").replace(".", "")
        fractional = ""
    else:
        cut = text.rfind(decimal_separator)
        integer_part = text[:cut].replace(",", "").replace(".", "")
        fractional = text[cut + 1 :]

    if not integer_part and not fractional:
        raise ValueError(f"invalid amount: {raw!r}")
    if integer_part and not integer_part.isdigit():
        raise ValueError(f"invalid amount: {raw!r}")
    if fractional and not fractional.isdigit():
        raise ValueError(f"invalid amount: {raw!r}")
    if len(fractional) > 2:
        raise ValueError("amount has more than two decimal places")

    digits = (integer_part or "0") + (f".{fractional}" if fractional else "")
    try:
        value = Decimal(digits)
    except InvalidOperation as exc:
        raise ValueError(f"invalid amount: {raw!r}") from exc
    minor = int(value * 100)
    if minor == 0:
        raise ValueError("amount must not be zero")
    if abs(minor) > 9_223_372_036_854_775_807:
        raise ValueError("amount is out of range")
    return -minor if negative else minor


def _csv_error(exc: csv.Error, row_index: int | None = None) -> AppError:
    message = str(exc)
    if "field larger than field limit" in message:
        return AppError(
            ErrorCode.INVALID_INPUT,
            "CSV field is too large",
            details={"reason": "field_too_large", "error": message},
        )
    details: dict[str, Any] = {"reason": "malformed_csv", "error": message}
    if row_index is not None:
        details["row_index"] = row_index
    return AppError(ErrorCode.INVALID_INPUT, "CSV is malformed", details=details)


def parse_csv(content: str, mapping: ImportMapping, account_currency: str) -> list[ParsedRow]:
    """Parse every data row, keeping row-level errors instead of raising."""

    size = len(content.encode("utf-8"))
    if size > MAX_CONTENT_BYTES:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "import is too large",
            details={"bytes": size, "max_bytes": MAX_CONTENT_BYTES},
        )

    text = content[1:] if content.startswith("\ufeff") else content
    reader: csv.DictReader[str] = csv.DictReader(
        io.StringIO(text), delimiter=mapping.delimiter, strict=True
    )
    try:
        fieldnames = reader.fieldnames or []
    except csv.Error as exc:
        raise _csv_error(exc) from exc
    header = set(fieldnames)
    missing = [column for column in mapped_columns(mapping) if column not in header]
    if missing:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "CSV is missing required columns",
            details={"missing": missing},
        )

    rows: list[ParsedRow] = []
    try:
        for index, raw in enumerate(reader, start=1):
            if index > MAX_DATA_ROWS:
                raise AppError(
                    ErrorCode.INVALID_INPUT,
                    "import is too large",
                    details={"rows": index, "max_rows": MAX_DATA_ROWS},
                )
            rows.append(_parse_row(index, raw, mapping, account_currency))
    except csv.Error as exc:
        raise _csv_error(exc, len(rows) + 1) from exc
    return rows


def mapped_columns(mapping: ImportMapping) -> list[str]:
    """Return every column the mapping reads, required first and de-duplicated."""

    columns = [mapping.date_column, mapping.amount_column]
    optional = (
        mapping.description_column,
        mapping.counterparty_column,
        mapping.currency_column,
        mapping.external_id_column,
    )
    columns.extend(column for column in optional if column is not None)
    return list(dict.fromkeys(columns))


def _parse_row(
    index: int, raw: dict[str, str], mapping: ImportMapping, account_currency: str
) -> ParsedRow:
    date_value: DateOnly | None = None
    amount_minor: int | None = None
    currency: str | None = None
    counterparty: str | None = None
    description: str | None = None
    external_id: str | None = None
    try:
        date_value = datetime.strptime(
            (raw.get(mapping.date_column) or "").strip(), mapping.date_format
        ).date()
        amount_minor = parse_amount(raw.get(mapping.amount_column) or "")
        if mapping.currency_column is not None:
            currency = (raw.get(mapping.currency_column) or "").strip().upper()
        currency = currency or account_currency
        if currency != account_currency:
            raise ValueError(
                f"currency {currency} does not match the account currency {account_currency}"
            )
        if mapping.counterparty_column is not None:
            counterparty = (raw.get(mapping.counterparty_column) or "").strip() or None
            if counterparty is not None and mapping.normalize_counterparty:
                counterparty = clean_counterparty(counterparty)
        if mapping.description_column is not None:
            description = (raw.get(mapping.description_column) or "").strip() or None
        if mapping.external_id_column is not None:
            external_id = (raw.get(mapping.external_id_column) or "").strip() or None
        if counterparty is not None and len(counterparty) > 160:
            raise ValueError("counterparty is longer than 160 characters")
        if external_id is not None and len(external_id) > 160:
            raise ValueError("external_id is longer than 160 characters")
        if external_id is None:
            external_id = _derived_external_id(date_value, amount_minor, description, counterparty)
    except ValueError as exc:
        return ParsedRow(
            row_index=index,
            date=date_value,
            amount_minor=amount_minor,
            currency=currency,
            counterparty=counterparty,
            description=description,
            external_id=external_id,
            error=str(exc),
        )
    return ParsedRow(
        row_index=index,
        date=date_value,
        amount_minor=amount_minor,
        currency=currency,
        counterparty=counterparty,
        description=description,
        external_id=external_id,
    )


def _derived_external_id(
    date_value: DateOnly, amount_minor: int, description: str | None, counterparty: str | None
) -> str:
    material = f"{date_value.isoformat()}|{amount_minor}|{description or ''}|{counterparty or ''}"
    return hashlib.sha256(material.encode("utf-8")).hexdigest()[:32]
