"""Deterministic-first import mapping inference with optional AI fallback."""

from __future__ import annotations

import csv
import io
import json
from datetime import datetime
from typing import Any

from py_core.ai.pricing import estimate_cost_micros
from py_core.ai.types import Message, Role, Usage
from py_core.errors import AppError, ErrorCode
from pydantic import BaseModel, Field, ValidationError
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.config import Settings
from fin_api.models import User
from fin_api.schemas import ImportMapping
from fin_api.services import ai_gateway
from fin_api.services.ai_usage import enforce_cost_caps, record_usage

DATE_FORMATS: tuple[str, ...] = (
    "%Y-%m-%d",
    "%d/%m/%Y",
    "%d-%m-%Y",
    "%d.%m.%Y",
    "%Y/%m/%d",
    "%m/%d/%Y",
    "%Y%m%d",
)

_SYNONYMS: dict[str, set[str]] = {
    "date": {"date", "fecha", "datum", "fecha valor", "transaction date", "booking date"},
    "amount": {"amount", "importe", "monto", "betrag", "total", "cantidad"},
    "description": {
        "description",
        "descripcion",
        "concepto",
        "details",
        "detail",
        "narrative",
        "memo",
        "purpose",
        "desc",
    },
    "counterparty": {
        "counterparty",
        "merchant",
        "payee",
        "beneficiary",
        "beneficiario",
        "comercio",
        "recipient",
        "counterparty name",
    },
    "currency": {"currency", "moneda", "curr", "waehrung", "divisa"},
    "external_id": {
        "external id",
        "transaction id",
        "reference",
        "referencia",
        "fitid",
        "id",
    },
}

_MAPPING_SCHEMA: dict[str, Any] = {
    "type": "object",
    "additionalProperties": False,
    "required": [
        "delimiter",
        "date_column",
        "amount_column",
        "description_column",
        "counterparty_column",
        "currency_column",
        "external_id_column",
        "date_format",
    ],
    "properties": {
        "delimiter": {"type": "string", "minLength": 1, "maxLength": 1},
        "date_column": {"type": "string", "minLength": 1, "maxLength": 80},
        "amount_column": {"type": "string", "minLength": 1, "maxLength": 80},
        "description_column": {"type": ["string", "null"], "maxLength": 80},
        "counterparty_column": {"type": ["string", "null"], "maxLength": 80},
        "currency_column": {"type": ["string", "null"], "maxLength": 80},
        "external_id_column": {"type": ["string", "null"], "maxLength": 80},
        "date_format": {"type": "string", "enum": list(DATE_FORMATS)},
    },
}

_MAPPING_SYSTEM = """You map bank statement columns to Fin import fields.
Use ONLY the provided column names and sample rows. Return JSON only. date_format must be
one of the offered strftime formats. Set optional columns to null when absent."""


class _AIMappingPayload(BaseModel):
    delimiter: str = Field(min_length=1, max_length=1)
    date_column: str = Field(min_length=1, max_length=80)
    amount_column: str = Field(min_length=1, max_length=80)
    description_column: str | None = Field(default=None, max_length=80)
    counterparty_column: str | None = Field(default=None, max_length=80)
    currency_column: str | None = Field(default=None, max_length=80)
    external_id_column: str | None = Field(default=None, max_length=80)
    date_format: str = Field(min_length=1, max_length=40)


def detect_delimiter(content: str) -> str:
    line = next((row for row in content.splitlines() if row.strip()), "")
    counts = {candidate: line.count(candidate) for candidate in (",", ";", "\t", "|")}
    best, count = max(counts.items(), key=lambda item: (item[1], item[0] == ","))
    return best if count > 0 else ","


def parse_csv_rows(content: str, *, max_rows: int = 6) -> tuple[list[list[str]], str]:
    text = content[1:] if content.startswith("\ufeff") else content
    delimiter = detect_delimiter(text)
    rows: list[list[str]] = []
    reader = csv.reader(io.StringIO(text), delimiter=delimiter, strict=True)
    try:
        for row in reader:
            if not row:
                continue
            rows.append([str(cell).strip() for cell in row])
            if len(rows) >= max_rows:
                break
    except csv.Error as exc:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "CSV is malformed",
            details={"reason": "malformed_csv", "error": str(exc)},
        ) from exc
    if not rows or not rows[0]:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "CSV has no header row",
            details={"reason": "empty_csv"},
        )
    return rows, delimiter


def _tokens(value: str) -> set[str]:
    cleaned = "".join(char if char.isalnum() else " " for char in value.casefold())
    return {token for token in cleaned.split() if token}


def _find_column(columns: list[str], field: str, used: set[str]) -> str | None:
    synonyms = _SYNONYMS[field]
    for column in columns:
        if column in used:
            continue
        normalized = " ".join(sorted(_tokens(column)))
        if normalized in synonyms or column.casefold().strip() in synonyms:
            return column
    for column in columns:
        if column in used:
            continue
        column_tokens = _tokens(column)
        if any(column_tokens.intersection(_tokens(synonym)) for synonym in synonyms):
            return column
    return None


def _detect_date_format(rows: list[list[str]], column_index: int) -> str:
    values = [
        row[column_index].strip()
        for row in rows[1:]
        if column_index < len(row) and row[column_index].strip()
    ]
    if not values:
        return DATE_FORMATS[0]
    best_format = DATE_FORMATS[0]
    best_score = -1
    for candidate in DATE_FORMATS:
        score = 0
        for value in values:
            try:
                datetime.strptime(value, candidate)
                score += 1
            except ValueError:
                continue
        if score > best_score:
            best_format = candidate
            best_score = score
    return best_format


def _rules_mapping(rows: list[list[str]], delimiter: str) -> tuple[ImportMapping | None, int]:
    columns = rows[0]
    used: set[str] = set()
    date_column = _find_column(columns, "date", used)
    if date_column is not None:
        used.add(date_column)
    amount_column = _find_column(columns, "amount", used)
    if amount_column is not None:
        used.add(amount_column)
    if date_column is None or amount_column is None:
        return None, 0
    optional: dict[str, str | None] = {}
    for field in ("description", "counterparty", "currency", "external_id"):
        column = _find_column(columns, field, used)
        optional[f"{field}_column"] = column
        if column is not None:
            used.add(column)
    date_index = columns.index(date_column)
    date_format = _detect_date_format(rows, date_index)
    optional_count = sum(1 for value in optional.values() if value is not None)
    confidence = min(99, 80 + optional_count * 4)
    mapping = ImportMapping(
        delimiter=delimiter,
        date_column=date_column,
        amount_column=amount_column,
        description_column=optional["description_column"],
        counterparty_column=optional["counterparty_column"],
        currency_column=optional["currency_column"],
        external_id_column=optional["external_id_column"],
        date_format=date_format,
    )
    return mapping, confidence


def _fallback_mapping(rows: list[list[str]], delimiter: str) -> ImportMapping:
    columns = rows[0]
    if len(columns) < 2:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "CSV needs at least date and amount columns",
            details={"columns": columns},
        )
    mapping = ImportMapping(
        delimiter=delimiter,
        date_column=columns[0],
        amount_column=columns[1],
    )
    return mapping


def _valid_columns(payload: _AIMappingPayload, columns: list[str]) -> bool:
    for value in (
        payload.date_column,
        payload.amount_column,
        payload.description_column,
        payload.counterparty_column,
        payload.currency_column,
        payload.external_id_column,
    ):
        if value is not None and value not in columns:
            return False
    return payload.date_column != payload.amount_column and len(payload.delimiter) == 1


async def infer_mapping(
    session: AsyncSession,
    settings: Settings,
    user: User,
    *,
    rows: list[list[str]],
    delimiter: str,
) -> tuple[ImportMapping, str, int, list[str]]:
    """Infer a mapping from header/sample rows, deterministic rules first."""

    columns = rows[0]
    mapping, confidence = _rules_mapping(rows, delimiter)
    if mapping is not None:
        return mapping, "rules", confidence, columns

    provider = await ai_gateway._first_enabled(session, user.id)
    if provider is None:
        return _fallback_mapping(rows, delimiter), "rules", 20, columns

    sample = [dict(zip(columns, row, strict=False)) for row in rows[1:5]]
    messages = [
        Message(role=Role.SYSTEM, content=_MAPPING_SYSTEM),
        Message(
            role=Role.USER,
            content=json.dumps(
                {
                    "delimiter": delimiter,
                    "columns": columns,
                    "sample_rows": sample,
                    "date_formats": list(DATE_FORMATS),
                },
                ensure_ascii=False,
            ),
        ),
    ]
    pricing = ai_gateway._model_pricing(settings, provider.provider, provider.model)
    try:
        if provider.provider == "mock":
            await enforce_cost_caps(
                session,
                settings,
                user_id=user.id,
                provider=provider.provider,
                pricing=pricing,
                messages=messages,
                max_tokens=300,
            )
            record_usage(
                session,
                user_id=user.id,
                row=provider,
                kind="import_mapping",
                usage=Usage(),
                cost_micros=0,
            )
            fallback = _fallback_mapping(rows, delimiter)
            return fallback, "ai", 40, columns
        await enforce_cost_caps(
            session,
            settings,
            user_id=user.id,
            provider=provider.provider,
            pricing=pricing,
            messages=messages,
            max_tokens=300,
        )
        chat = await ai_gateway._call_provider(
            settings,
            provider,
            messages,
            model=provider.model,
            response_schema=_MAPPING_SCHEMA,
            max_tokens=300,
        )
        record_usage(
            session,
            user_id=user.id,
            row=provider,
            kind="import_mapping",
            usage=chat.usage,
            cost_micros=estimate_cost_micros(pricing, chat.usage),
        )
        payload = _AIMappingPayload.model_validate_json(chat.text)
    except AppError as exc:
        if exc.code == ErrorCode.COST_CAP_EXCEEDED:
            raise
        provider.last_error = exc.message[:255]
        return _fallback_mapping(rows, delimiter), "rules", 20, columns
    except ValidationError:
        return _fallback_mapping(rows, delimiter), "rules", 20, columns
    if not _valid_columns(payload, columns):
        return _fallback_mapping(rows, delimiter), "rules", 20, columns
    mapping = ImportMapping(**payload.model_dump())
    return mapping, "ai", 70, columns
