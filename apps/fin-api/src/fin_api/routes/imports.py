"""Imports routes: preview a bank CSV, commit it and list history."""

from __future__ import annotations

import base64
import binascii
import hashlib
from datetime import UTC, datetime
from typing import Any
from uuid import UUID

from fastapi import APIRouter, Depends, status
from py_core.errors import AppError, ErrorCode
from py_core.ids import uuid7
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.config import Settings
from fin_api.db import get_session
from fin_api.deps import Principal, get_app_settings, get_principal
from fin_api.models import Account, Import, Transaction, User
from fin_api.mutations import apply_mutation
from fin_api.schemas import (
    ImportCommitResponse,
    ImportMapping,
    ImportMappingInferRequest,
    ImportMappingInferResponse,
    ImportOut,
    ImportPreviewPdfRequest,
    ImportPreviewRequest,
    ImportPreviewResponse,
    ImportRow,
)
from fin_api.services.csv_import import MAX_CONTENT_BYTES, ParsedRow, parse_csv
from fin_api.services.import_mapping import infer_mapping, parse_csv_rows
from fin_api.services.ocr import ReceiptPayload, extract_receipt, resolve_vision_provider
from fin_api.services.pdf_import import (
    extract_sample_rows,
    extract_text_pdf_csv,
    receipts_to_csv,
    render_pdf_pages,
)

router = APIRouter(tags=["imports"])

ERROR_SAMPLE_SIZE = 50


async def _load_account(session: AsyncSession, principal: Principal, account_id: UUID) -> Account:
    account = await session.get(Account, account_id)
    if account is None or account.user_id != principal.user_id or account.deleted_at is not None:
        raise AppError(
            ErrorCode.NOT_FOUND,
            "account not found",
            details={"account_id": str(account_id)},
        )
    return account


async def _load_import(
    session: AsyncSession, principal: Principal, import_id: UUID, *, for_update: bool = False
) -> Import:
    if for_update:
        record = await session.scalar(
            select(Import)
            .where(Import.id == import_id, Import.user_id == principal.user_id)
            .with_for_update()
        )
    else:
        record = await session.get(Import, import_id)
    if record is None or record.user_id != principal.user_id:
        raise AppError(
            ErrorCode.NOT_FOUND,
            "import not found",
            details={"import_id": str(import_id)},
        )
    return record


async def _existing_external_ids(session: AsyncSession, account_id: UUID) -> set[str]:
    values = await session.scalars(
        select(Transaction.external_id).where(
            Transaction.account_id == account_id,
            Transaction.deleted_at.is_(None),
            Transaction.external_id.is_not(None),
        )
    )
    return {value for value in values if value is not None}


def _preview_rows(parsed: list[ParsedRow], existing: set[str]) -> tuple[list[ImportRow], int]:
    """Convert parsed rows to API rows, flagging duplicates in database or file order."""

    seen = set(existing)
    rows: list[ImportRow] = []
    duplicates = 0
    for row in parsed:
        duplicate = False
        if row.error is None and row.external_id is not None:
            duplicate = row.external_id in seen
            seen.add(row.external_id)
            if duplicate:
                duplicates += 1
        rows.append(
            ImportRow(
                row_index=row.row_index,
                date=row.date,
                amount_minor=row.amount_minor,
                currency=row.currency,
                counterparty=row.counterparty,
                description=row.description,
                external_id=row.external_id,
                duplicate=duplicate,
                error=row.error,
            )
        )
    return rows, duplicates


def _import_out(record: Import) -> ImportOut:
    return ImportOut(
        id=record.id,
        account_id=record.account_id,
        filename=record.filename,
        file_hash=record.file_hash,
        source_format=record.source_format,
        status=record.status,
        rows_ok=record.rows_ok,
        rows_error=record.rows_error,
        created_at=record.created_at,
        committed_at=record.committed_at,
    )


def _transaction_payload(row: ParsedRow, account: Account) -> dict[str, Any]:
    return {
        "account_id": str(account.id),
        "date": row.date.isoformat() if row.date is not None else None,
        "amount_minor": row.amount_minor,
        "currency": row.currency,
        "counterparty": row.counterparty,
        "description": row.description,
        "source": "import",
        "external_id": row.external_id,
    }


async def _store_preview(
    session: AsyncSession,
    *,
    user_id: UUID,
    account: Account,
    filename: str,
    content: str,
    mapping: ImportMapping,
    parsed: list[ParsedRow],
    file_hash: str,
    source_format: str,
) -> ImportPreviewResponse:
    existing = await _existing_external_ids(session, account.id)
    rows, duplicates = _preview_rows(parsed, existing)
    rows_error = sum(1 for row in parsed if row.error is not None)
    rows_ok = len(parsed) - rows_error
    record = Import(
        user_id=user_id,
        account_id=account.id,
        filename=filename,
        content=content,
        mapping=mapping.model_dump(mode="json"),
        file_hash=file_hash,
        source_format=source_format,
        status="previewed",
        rows_ok=rows_ok,
        rows_error=rows_error,
        errors=[
            {"row_index": row.row_index, "error": row.error}
            for row in parsed
            if row.error is not None
        ][:ERROR_SAMPLE_SIZE],
    )
    session.add(record)
    await session.commit()
    return ImportPreviewResponse(
        import_id=record.id,
        rows=rows,
        rows_ok=rows_ok,
        rows_error=rows_error,
        duplicates=duplicates,
    )


@router.post("/imports/infer-mapping", response_model=ImportMappingInferResponse)
async def infer_import_mapping(
    request: ImportMappingInferRequest,
    principal: Principal = Depends(get_principal),
    settings: Settings = Depends(get_app_settings),
    session: AsyncSession = Depends(get_session),
) -> ImportMappingInferResponse:
    if request.content is not None:
        rows, delimiter = parse_csv_rows(request.content)
    else:
        if not request.filename.lower().endswith(".pdf"):
            raise AppError(
                ErrorCode.INVALID_INPUT,
                "content_base64 is only supported for PDF files",
            )
        try:
            raw = base64.b64decode(request.content_base64 or "", validate=True)
        except (binascii.Error, ValueError) as exc:
            raise AppError(ErrorCode.INVALID_INPUT, "content_base64 is not valid base64") from exc
        if len(raw) > MAX_CONTENT_BYTES:
            raise AppError(
                ErrorCode.INVALID_INPUT,
                "import is too large",
                details={"bytes": len(raw), "max_bytes": MAX_CONTENT_BYTES},
            )
        rows = extract_sample_rows(raw)
        delimiter = ","
    user = await session.get(User, principal.user_id)
    if user is None:
        raise AppError(ErrorCode.NOT_FOUND, "user not found")
    mapping, source, confidence, columns = await infer_mapping(
        session, settings, user, rows=rows, delimiter=delimiter
    )
    await session.commit()
    return ImportMappingInferResponse(
        mapping=mapping,
        source="ai" if source == "ai" else "rules",
        confidence=confidence,
        columns=columns,
    )


@router.post(
    "/imports/preview",
    response_model=ImportPreviewResponse,
    status_code=status.HTTP_201_CREATED,
)
async def preview_import(
    request: ImportPreviewRequest,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> ImportPreviewResponse:
    account = await _load_account(session, principal, request.account_id)
    parsed = parse_csv(request.content, request.mapping, account.currency)
    return await _store_preview(
        session,
        user_id=principal.user_id,
        account=account,
        filename=request.filename,
        content=request.content,
        mapping=request.mapping,
        parsed=parsed,
        file_hash=hashlib.sha256(request.content.encode("utf-8")).hexdigest(),
        source_format="csv",
    )


async def _ocr_pdf_csv(
    session: AsyncSession,
    settings: Settings,
    user_id: UUID,
    raw: bytes,
    mapping: ImportMapping,
    pages: int,
) -> str:
    provider_row = await resolve_vision_provider(session, user_id)
    if pages == 0:
        raise AppError(ErrorCode.INVALID_INPUT, "PDF has no pages to OCR", details={"pages": 0})
    images = render_pdf_pages(raw)
    if not images:
        raise AppError(ErrorCode.INVALID_INPUT, "PDF has no pages to OCR", details={"pages": pages})
    receipts: list[ReceiptPayload] = []
    try:
        for image in images:
            result = await extract_receipt(
                session,
                settings,
                user_id=user_id,
                raw_image=image,
                provider_row=provider_row,
            )
            receipts.append(result.receipt)
    except AppError:
        # Persist ledger rows for pages already sent before surfacing a typed failure.
        await session.commit()
        raise
    return receipts_to_csv(mapping, receipts)


@router.post(
    "/imports/preview-pdf",
    response_model=ImportPreviewResponse,
    status_code=status.HTTP_201_CREATED,
)
async def preview_pdf_import(
    request: ImportPreviewPdfRequest,
    principal: Principal = Depends(get_principal),
    settings: Settings = Depends(get_app_settings),
    session: AsyncSession = Depends(get_session),
) -> ImportPreviewResponse:
    try:
        raw = base64.b64decode(request.content_base64, validate=True)
    except (binascii.Error, ValueError) as exc:
        raise AppError(ErrorCode.INVALID_INPUT, "content_base64 is not valid base64") from exc
    if len(raw) > MAX_CONTENT_BYTES:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "import is too large",
            details={"bytes": len(raw), "max_bytes": MAX_CONTENT_BYTES},
        )
    account = await _load_account(session, principal, request.account_id)
    canonical, pages = extract_text_pdf_csv(raw, request.mapping)
    if canonical is None:
        canonical = await _ocr_pdf_csv(
            session, settings, principal.user_id, raw, request.mapping, pages
        )
    parsed = parse_csv(canonical, request.mapping, account.currency)
    return await _store_preview(
        session,
        user_id=principal.user_id,
        account=account,
        filename=request.filename,
        content=canonical,
        mapping=request.mapping,
        parsed=parsed,
        file_hash=hashlib.sha256(raw).hexdigest(),
        source_format="pdf",
    )


@router.post("/imports/{import_id}/commit", response_model=ImportCommitResponse)
async def commit_import(
    import_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> ImportCommitResponse:
    record = await _load_import(session, principal, import_id, for_update=True)
    if record.status == "committed":
        return ImportCommitResponse(
            import_id=record.id,
            created=0,
            skipped=record.rows_ok,
            errors=record.rows_error,
            status="committed",
        )

    account = await _load_account(session, principal, record.account_id)
    mapping = ImportMapping.model_validate(record.mapping)
    parsed = parse_csv(record.content, mapping, account.currency)
    seen = await _existing_external_ids(session, account.id)
    created = 0
    skipped = 0
    errors = 0
    for row in parsed:
        if (
            row.error is not None
            or row.date is None
            or row.amount_minor is None
            or row.currency is None
            or row.external_id is None
        ):
            errors += 1
            continue
        if row.external_id in seen:
            skipped += 1
            continue
        try:
            # One rejected row must not abort the rows around it.
            async with session.begin_nested():
                await apply_mutation(
                    session,
                    user_id=principal.user_id,
                    entity_name="transaction",
                    entity_id=uuid7(),
                    op="create",
                    base_version=0,
                    payload=_transaction_payload(row, account),
                )
        except AppError:
            seen.add(row.external_id)
            errors += 1
            continue
        seen.add(row.external_id)
        created += 1

    record.status = "committed"
    record.committed_at = datetime.now(UTC)
    record.rows_ok = created + skipped
    record.rows_error = errors
    await session.commit()
    return ImportCommitResponse(
        import_id=record.id,
        created=created,
        skipped=skipped,
        errors=errors,
        status="committed",
    )


@router.get("/imports", response_model=list[ImportOut])
async def list_imports(
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> list[ImportOut]:
    rows = await session.scalars(
        select(Import)
        .where(Import.user_id == principal.user_id)
        .order_by(Import.created_at.desc(), Import.id.desc())
    )
    return [_import_out(row) for row in rows]


@router.get("/imports/{import_id}", response_model=ImportOut)
async def get_import(
    import_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> ImportOut:
    record = await _load_import(session, principal, import_id)
    return _import_out(record)
