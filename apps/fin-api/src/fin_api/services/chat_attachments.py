"""Turn Ask chat attachments into bounded, structured facts for the model."""

from __future__ import annotations

import base64
import binascii
import io
from typing import Any
from uuid import UUID

import pdfplumber
from py_core.errors import AppError, ErrorCode
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.config import Settings
from fin_api.models import AIProvider, Transaction, User
from fin_api.schemas import AIAskAttachment
from fin_api.services.amount_format import format_minor
from fin_api.services.ocr import (
    MAX_IMAGE_BYTES,
    ReceiptPayload,
    extract_receipt,
    provider_supports_vision,
    resolve_vision_provider,
)
from fin_api.services.pdf_import import render_pdf_pages

MAX_PDF_ATTACHMENT_BYTES = 5 * 1024 * 1024
MAX_TEXT_ATTACHMENT_BYTES = 5 * 1024 * 1024
MAX_TEXT_ATTACHMENT_CHARS = 8000
TEXT_MEDIA_TYPES = {"text/plain": "text", "text/markdown": "markdown"}
MAX_PDF_TEXT_PAGES = 5
MAX_PDF_TEXT_CHARS = 8000
MIN_PDF_TEXT_CHARS = 20
MAX_SCANNED_PAGES = 2
_MAX_DUPLICATES = 5


def _decode_base64(value: str) -> bytes:
    try:
        return base64.b64decode(value, validate=True)
    except (binascii.Error, ValueError) as exc:
        raise AppError(ErrorCode.INVALID_INPUT, "attachment is not valid base64") from exc


def _extract_pdf_text(raw: bytes) -> tuple[str, int]:
    try:
        with pdfplumber.open(io.BytesIO(raw)) as pdf:
            pages = len(pdf.pages)
            if pages == 0:
                raise AppError(ErrorCode.INVALID_INPUT, "PDF has no pages", details={"pages": 0})
            parts = [page.extract_text() or "" for page in pdf.pages[:MAX_PDF_TEXT_PAGES]]
    except AppError:
        raise
    except Exception as exc:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "PDF could not be read",
            details={"reason": "invalid_pdf"},
        ) from exc
    return "\n".join(parts).strip()[:MAX_PDF_TEXT_CHARS], pages


async def _duplicate_summaries(
    session: AsyncSession,
    user_id: UUID,
    receipt: ReceiptPayload,
) -> list[dict[str, Any]]:
    rows = list(
        await session.scalars(
            select(Transaction)
            .where(
                Transaction.user_id == user_id,
                Transaction.deleted_at.is_(None),
                Transaction.transfer_id.is_(None),
                Transaction.date == receipt.date,
                Transaction.currency == receipt.currency,
                func.abs(Transaction.amount_minor) == abs(receipt.amount_minor),
            )
            .order_by(Transaction.date.desc(), Transaction.id.desc())
            .limit(_MAX_DUPLICATES)
        )
    )
    return [
        {
            "transaction_id": str(row.id),
            "counterparty": row.counterparty,
            "date": row.date.isoformat(),
            "amount_formatted": format_minor(row.amount_minor, row.currency),
            "currency": row.currency,
        }
        for row in rows
    ]


async def _receipt_facts(
    session: AsyncSession,
    user_id: UUID,
    filename: str,
    receipt: ReceiptPayload,
    *,
    source: str,
    page: int | None = None,
) -> dict[str, Any]:
    amount = abs(receipt.amount_minor)
    facts: dict[str, Any] = {
        "filename": filename,
        "source": source,
        "merchant": receipt.merchant,
        "counterparty": receipt.merchant,
        "date": receipt.date.isoformat(),
        "amount_minor": amount,
        "amount_formatted": format_minor(amount, receipt.currency),
        "currency": receipt.currency,
        "direction": receipt.direction,
        "duplicate_transactions": await _duplicate_summaries(session, user_id, receipt),
    }
    if page is not None:
        facts["page"] = page
    return facts


async def prepare_chat_attachments(
    session: AsyncSession,
    settings: Settings,
    *,
    user: User,
    provider_row: AIProvider | None,
    attachments: list[AIAskAttachment],
) -> list[dict[str, Any]]:
    """Validate attachments and extract bounded facts (images, text PDFs, scanned PDFs)."""

    if not attachments:
        return []
    vision_row = (
        provider_row
        if provider_row is not None and provider_supports_vision(provider_row.provider)
        else None
    )
    vision_resolved = False
    results: list[dict[str, Any]] = []
    for attachment in attachments:
        raw = _decode_base64(attachment.data_base64)
        if attachment.media_type in TEXT_MEDIA_TYPES:
            if len(raw) > MAX_TEXT_ATTACHMENT_BYTES:
                raise AppError(
                    ErrorCode.INVALID_INPUT,
                    "attachment text is too large",
                    details={"bytes": len(raw), "max_bytes": MAX_TEXT_ATTACHMENT_BYTES},
                )
            try:
                decoded = raw.decode("utf-8")
            except UnicodeDecodeError as exc:
                raise AppError(
                    ErrorCode.INVALID_INPUT,
                    "attachment is not valid UTF-8 text",
                    details={"filename": attachment.filename},
                ) from exc
            text = decoded.replace("\x00", "").strip()
            if not text:
                raise AppError(
                    ErrorCode.INVALID_INPUT,
                    "attachment text is empty",
                    details={"filename": attachment.filename},
                )
            bounded = text[:MAX_TEXT_ATTACHMENT_CHARS]
            results.append(
                {
                    "filename": attachment.filename,
                    "kind": TEXT_MEDIA_TYPES[attachment.media_type],
                    "chars": len(text),
                    "text": bounded,
                    "truncated": len(text) > len(bounded),
                }
            )
            continue
        if attachment.media_type == "application/pdf":
            if len(raw) > MAX_PDF_ATTACHMENT_BYTES:
                raise AppError(
                    ErrorCode.INVALID_INPUT,
                    "attachment PDF is too large",
                    details={"bytes": len(raw), "max_bytes": MAX_PDF_ATTACHMENT_BYTES},
                )
            if not raw.startswith(b"%PDF-"):
                raise AppError(
                    ErrorCode.INVALID_INPUT,
                    "attachment is not a PDF",
                    details={"filename": attachment.filename},
                )
            text, pages = _extract_pdf_text(raw)
            if len(text) >= MIN_PDF_TEXT_CHARS:
                results.append(
                    {
                        "filename": attachment.filename,
                        "kind": "pdf",
                        "pages": pages,
                        "text": text,
                    }
                )
                continue
            if vision_row is None and not vision_resolved:
                vision_row = await resolve_vision_provider(session, user.id)
                vision_resolved = True
            images = render_pdf_pages(raw, max_pages=min(pages, MAX_SCANNED_PAGES))
            if not images:
                raise AppError(
                    ErrorCode.INVALID_INPUT,
                    "PDF has no pages to OCR",
                    details={"filename": attachment.filename},
                )
            documents: list[dict[str, Any]] = []
            for index, image in enumerate(images, start=1):
                ocr = await extract_receipt(
                    session,
                    settings,
                    user_id=user.id,
                    raw_image=image,
                    provider_row=vision_row,
                )
                documents.append(
                    await _receipt_facts(
                        session,
                        user.id,
                        attachment.filename,
                        ocr.receipt,
                        source="pdf_page",
                        page=index,
                    )
                )
            results.append(
                {
                    "filename": attachment.filename,
                    "kind": "pdf_scan",
                    "pages": pages,
                    "documents": documents,
                }
            )
            continue
        if len(raw) > MAX_IMAGE_BYTES:
            raise AppError(
                ErrorCode.INVALID_INPUT,
                "attachment image is too large",
                details={"bytes": len(raw), "max_bytes": MAX_IMAGE_BYTES},
            )
        if vision_row is None and not vision_resolved:
            vision_row = await resolve_vision_provider(session, user.id)
            vision_resolved = True
        ocr = await extract_receipt(
            session,
            settings,
            user_id=user.id,
            raw_image=raw,
            provider_row=vision_row,
        )
        results.append(
            await _receipt_facts(
                session,
                user.id,
                attachment.filename,
                ocr.receipt,
                source="image",
            )
        )
    return results
