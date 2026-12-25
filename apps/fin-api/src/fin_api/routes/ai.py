"""AI gateway routes: provider configuration, ask and categorization."""

from __future__ import annotations

from datetime import UTC, datetime
from uuid import UUID

from fastapi import APIRouter, Depends, Response, status
from py_core.errors import AppError, ErrorCode
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.config import Settings
from fin_api.crypto import encrypt_secret, master_key_bytes
from fin_api.db import get_session
from fin_api.deps import get_app_settings, get_current_user
from fin_api.entities import transaction_payload
from fin_api.models import AIProvider, Category, CategoryRule, Transaction, User
from fin_api.schemas import (
    AIAskRequest,
    AIAskResponse,
    AICategorizeBulkRequest,
    AICategorizeBulkResponse,
    AICategorizeRequest,
    AICategorizeResponse,
    AICategorizeSource,
    AICategoryRuleOut,
    AIOCRRequest,
    AIOCRResponse,
    AIProviderCreate,
    AIProviderOut,
    AIProviderTestOut,
    AIProviderUpdate,
    AIStatusOut,
    AISummaryRequest,
    AISummaryResponse,
    AIUsageOut,
    TransactionOut,
)
from fin_api.services.ai_gateway import (
    ask,
    categorize,
    categorize_uncategorized,
    probe_provider,
    suggest_category,
)
from fin_api.services.ocr import decode_image_base64, extract_receipt
from fin_api.services.periods import parse_month
from fin_api.services.summary import monthly_summary

router = APIRouter(tags=["ai"])


def _out(row: AIProvider) -> AIProviderOut:
    return AIProviderOut(
        id=row.id,
        provider=row.provider,
        model=row.model,
        base_url=row.base_url,
        enabled=row.enabled,
        last_used_at=row.last_used_at,
        last_error=row.last_error,
        created_at=row.created_at,
        updated_at=row.updated_at,
    )


async def _load(session: AsyncSession, user: User, provider_id: UUID) -> AIProvider:
    row = await session.get(AIProvider, provider_id)
    if row is None or row.user_id != user.id:
        raise AppError(
            ErrorCode.NOT_FOUND,
            "AI provider not found",
            details={"provider_id": str(provider_id)},
        )
    return row


@router.get("/ai/status", response_model=AIStatusOut)
async def ai_status(
    user: User = Depends(get_current_user),
    settings: Settings = Depends(get_app_settings),
    session: AsyncSession = Depends(get_session),
) -> AIStatusOut:
    total = int(
        await session.scalar(
            select(func.count())
            .select_from(AIProvider)
            .where(AIProvider.user_id == user.id, AIProvider.enabled.is_(True))
        )
        or 0
    )
    mock = int(
        await session.scalar(
            select(func.count())
            .select_from(AIProvider)
            .where(
                AIProvider.user_id == user.id,
                AIProvider.enabled.is_(True),
                AIProvider.provider == "mock",
            )
        )
        or 0
    )
    return AIStatusOut(
        available=total > 0 and (bool(settings.master_key) or mock > 0),
        providers=total,
        master_key=bool(settings.master_key),
    )


@router.get("/ai/providers", response_model=list[AIProviderOut])
async def list_providers(
    user: User = Depends(get_current_user),
    session: AsyncSession = Depends(get_session),
) -> list[AIProviderOut]:
    rows = await session.scalars(
        select(AIProvider)
        .where(AIProvider.user_id == user.id)
        .order_by(AIProvider.created_at.asc(), AIProvider.id.asc())
    )
    return [_out(row) for row in rows]


@router.post("/ai/providers", response_model=AIProviderOut, status_code=status.HTTP_201_CREATED)
async def create_provider(
    request: AIProviderCreate,
    user: User = Depends(get_current_user),
    settings: Settings = Depends(get_app_settings),
    session: AsyncSession = Depends(get_session),
) -> AIProviderOut:
    existing = await session.scalar(
        select(AIProvider).where(
            AIProvider.user_id == user.id, AIProvider.provider == request.provider
        )
    )
    if existing is not None:
        raise AppError(
            ErrorCode.CONFLICT,
            "this provider is already configured",
            details={"provider": request.provider, "provider_id": str(existing.id)},
        )

    secret: bytes | None = None
    if request.provider != "mock":
        key = master_key_bytes(settings)
        if key is None:
            raise AppError(
                ErrorCode.AI_UNAVAILABLE,
                "FIN_MASTER_KEY is required to store provider keys",
                details={"env": "FIN_MASTER_KEY"},
            )
        if request.api_key is None:
            raise AppError(
                ErrorCode.INVALID_INPUT,
                "api_key is required for this provider",
                details={"field": "api_key"},
            )
        secret = encrypt_secret(key, request.api_key, f"{user.id}|{request.provider}")

    row = AIProvider(
        user_id=user.id,
        provider=request.provider,
        model=request.model,
        base_url=request.base_url,
        secret=secret,
        enabled=request.enabled,
    )
    session.add(row)
    await session.commit()
    await session.refresh(row)
    return _out(row)


@router.patch("/ai/providers/{provider_id}", response_model=AIProviderOut)
async def update_provider(
    provider_id: UUID,
    request: AIProviderUpdate,
    user: User = Depends(get_current_user),
    settings: Settings = Depends(get_app_settings),
    session: AsyncSession = Depends(get_session),
) -> AIProviderOut:
    row = await _load(session, user, provider_id)
    fields = request.model_dump(exclude_unset=True)

    if "api_key" in fields and request.api_key is not None:
        if row.provider == "mock":
            raise AppError(
                ErrorCode.INVALID_INPUT,
                "the mock provider does not use an API key",
            )
        key = master_key_bytes(settings)
        if key is None:
            raise AppError(
                ErrorCode.AI_UNAVAILABLE,
                "FIN_MASTER_KEY is required to store provider keys",
                details={"env": "FIN_MASTER_KEY"},
            )
        row.secret = encrypt_secret(key, request.api_key, f"{user.id}|{row.provider}")

    if request.model is not None:
        row.model = request.model
    if "base_url" in fields:
        row.base_url = request.base_url
    if request.enabled is not None:
        row.enabled = request.enabled
    await session.commit()
    await session.refresh(row)
    return _out(row)


@router.delete("/ai/providers/{provider_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_provider(
    provider_id: UUID,
    user: User = Depends(get_current_user),
    session: AsyncSession = Depends(get_session),
) -> Response:
    row = await _load(session, user, provider_id)
    await session.delete(row)
    await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.post("/ai/providers/{provider_id}/test", response_model=AIProviderTestOut)
async def test_provider(
    provider_id: UUID,
    user: User = Depends(get_current_user),
    settings: Settings = Depends(get_app_settings),
    session: AsyncSession = Depends(get_session),
) -> AIProviderTestOut:
    row = await _load(session, user, provider_id)
    ok, message = await probe_provider(session, settings, row)
    row.last_error = None if ok else message[:255]
    await session.commit()
    return AIProviderTestOut(provider=row.provider, ok=ok, message=message)


@router.post("/ai/ask", response_model=AIAskResponse)
async def ask_ai(
    request: AIAskRequest,
    user: User = Depends(get_current_user),
    settings: Settings = Depends(get_app_settings),
    session: AsyncSession = Depends(get_session),
) -> AIAskResponse:
    try:
        response = await ask(
            session,
            settings,
            user,
            request.question,
            request.provider_id,
            request.model,
            history=request.history,
            attachments=request.attachments,
        )
    except AppError:
        # Attachment OCR may already have recorded usage before a later failure.
        await session.commit()
        raise
    await session.commit()
    return response


@router.post("/ai/ocr", response_model=AIOCRResponse)
async def ocr_receipt(
    request: AIOCRRequest,
    user: User = Depends(get_current_user),
    settings: Settings = Depends(get_app_settings),
    session: AsyncSession = Depends(get_session),
) -> AIOCRResponse:
    raw_image = decode_image_base64(request.image_base64)
    try:
        result = await extract_receipt(
            session,
            settings,
            user_id=user.id,
            raw_image=raw_image,
            provider_id=request.provider_id,
            model=request.model,
        )
    except AppError:
        # A provider call may already have recorded ledger usage before a parse error.
        await session.commit()
        raise
    suggested_id: UUID | None = None
    suggested_name: str | None = None
    suggested_confidence = 0
    suggested_source: AICategorizeSource = "none"
    try:
        suggestion = await suggest_category(
            session,
            settings,
            user,
            counterparty=result.receipt.merchant,
            description=None,
            amount_minor=(
                abs(result.receipt.amount_minor)
                if result.receipt.direction == "income"
                else -abs(result.receipt.amount_minor)
            ),
            currency=result.receipt.currency,
            allow_ai=False,
        )
    except AppError:
        suggestion = None
    if suggestion is not None:
        suggested_id, suggested_name, suggested_confidence, suggested_source = suggestion
    duplicates = list(
        await session.scalars(
            select(Transaction)
            .where(
                Transaction.user_id == user.id,
                Transaction.deleted_at.is_(None),
                Transaction.transfer_id.is_(None),
                Transaction.date == result.receipt.date,
                Transaction.currency == result.receipt.currency,
                func.abs(Transaction.amount_minor) == abs(result.receipt.amount_minor),
            )
            .order_by(Transaction.date.desc(), Transaction.id.desc())
            .limit(5)
        )
    )
    await session.commit()
    return AIOCRResponse(
        merchant=result.receipt.merchant,
        date=result.receipt.date,
        amount_minor=result.receipt.amount_minor,
        currency=result.receipt.currency,
        direction=result.receipt.direction,
        provider=result.provider,
        model=result.model,
        usage=AIUsageOut(**result.usage.model_dump(), estimated_cost_micros=result.cost_micros),
        suggested_category_id=suggested_id,
        suggested_category_name=suggested_name,
        suggested_category_confidence=suggested_confidence,
        suggested_category_source=suggested_source,
        duplicate_transactions=[
            TransactionOut.model_validate(transaction_payload(row)) for row in duplicates
        ],
    )


@router.post("/ai/categorize", response_model=AICategorizeResponse)
async def categorize_transaction(
    request: AICategorizeRequest,
    user: User = Depends(get_current_user),
    settings: Settings = Depends(get_app_settings),
    session: AsyncSession = Depends(get_session),
) -> AICategorizeResponse:
    response = await categorize(
        session,
        settings,
        user,
        request.transaction_id,
        request.apply,
    )
    await session.commit()
    return response


@router.post("/ai/categorize/bulk", response_model=AICategorizeBulkResponse)
async def categorize_bulk(
    request: AICategorizeBulkRequest,
    user: User = Depends(get_current_user),
    settings: Settings = Depends(get_app_settings),
    session: AsyncSession = Depends(get_session),
) -> AICategorizeBulkResponse:
    response = await categorize_uncategorized(
        session,
        settings,
        user,
        apply=request.apply,
        limit=request.limit,
    )
    await session.commit()
    return response


@router.get("/ai/categorization-rules", response_model=list[AICategoryRuleOut])
async def list_categorization_rules(
    user: User = Depends(get_current_user),
    session: AsyncSession = Depends(get_session),
) -> list[AICategoryRuleOut]:
    rows = (
        await session.execute(
            select(CategoryRule, Category.name)
            .join(Category, Category.id == CategoryRule.category_id)
            .where(
                CategoryRule.user_id == user.id,
                CategoryRule.deleted_at.is_(None),
                Category.deleted_at.is_(None),
            )
            .order_by(CategoryRule.updated_at.desc(), CategoryRule.id.desc())
        )
    ).all()
    return [
        AICategoryRuleOut(
            id=rule.id,
            match_pattern=rule.match_pattern,
            category_id=rule.category_id,
            category_name=name,
            version=rule.version,
            created_at=rule.created_at,
            updated_at=rule.updated_at,
        )
        for rule, name in rows
    ]


@router.delete("/ai/categorization-rules/{rule_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_categorization_rule(
    rule_id: UUID,
    user: User = Depends(get_current_user),
    session: AsyncSession = Depends(get_session),
) -> Response:
    rule = await session.get(CategoryRule, rule_id)
    if rule is None or rule.user_id != user.id or rule.deleted_at is not None:
        raise AppError(
            ErrorCode.NOT_FOUND,
            "categorization rule not found",
            details={"rule_id": str(rule_id)},
        )
    rule.deleted_at = datetime.now(UTC)
    rule.version += 1
    await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.post("/ai/summary", response_model=AISummaryResponse)
async def ai_summary(
    request: AISummaryRequest,
    user: User = Depends(get_current_user),
    settings: Settings = Depends(get_app_settings),
    session: AsyncSession = Depends(get_session),
) -> AISummaryResponse:
    response = await monthly_summary(
        session,
        settings,
        user,
        month=parse_month(request.month) if request.month is not None else None,
        currency=request.currency,
        provider_id=request.provider_id,
        model=request.model,
    )
    await session.commit()
    return response
