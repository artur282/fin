"""Financial framework ingestion: parse .md/.txt into a draft and apply it."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any
from uuid import UUID

from fastapi import APIRouter, Depends, status
from py_core.errors import AppError, ErrorCode
from py_core.ids import uuid7
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.config import Settings
from fin_api.db import get_session
from fin_api.deps import Principal, get_app_settings, get_principal, idempotency_key
from fin_api.models import (
    Account,
    Category,
    FrameworkDocument,
    FxRate,
    GoalMilestone,
    Investment,
    PlannedEvent,
    Reminder,
)
from fin_api.mutations import apply_mutation
from fin_api.schemas import (
    FrameworkApplyOut,
    FrameworkApplyRequest,
    FrameworkDocumentOut,
    FrameworkDraft,
    FrameworkParseRequest,
)
from fin_api.services.framework import parse_framework
from fin_api.services.periods import utc_today

router = APIRouter(tags=["framework"])


def _to_out(doc: FrameworkDocument) -> FrameworkDocumentOut:
    return FrameworkDocumentOut(
        id=doc.id,
        filename=doc.filename,
        status=doc.status,
        draft=FrameworkDraft.model_validate(doc.draft),
        warnings=list(doc.warnings or []),
        provider=doc.provider,
        model=doc.model,
        created_at=doc.created_at,
        updated_at=doc.updated_at,
        applied_at=doc.applied_at,
    )


async def _load_document(
    session: AsyncSession, user_id: UUID, document_id: UUID
) -> FrameworkDocument:
    doc = await session.get(FrameworkDocument, document_id)
    if doc is None or doc.user_id != user_id:
        raise AppError(
            ErrorCode.NOT_FOUND,
            "framework document not found",
            details={"document_id": str(document_id)},
        )
    return doc


@router.post(
    "/ai/framework/parse",
    response_model=FrameworkDocumentOut,
    status_code=status.HTTP_201_CREATED,
)
async def parse_framework_document(
    request: FrameworkParseRequest,
    principal: Principal = Depends(get_principal),
    settings: Settings = Depends(get_app_settings),
    session: AsyncSession = Depends(get_session),
) -> FrameworkDocumentOut:
    suffix = Path(request.filename).suffix.lower()
    if suffix not in (".md", ".txt", ".markdown"):
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "only .md and .txt framework documents are supported",
            details={"filename": request.filename},
        )
    if not request.content.strip():
        raise AppError(ErrorCode.INVALID_INPUT, "document is empty")
    draft, warnings, provider, model = await parse_framework(
        session, settings, principal.user_id, request.filename, request.content
    )
    doc = FrameworkDocument(
        id=uuid7(),
        user_id=principal.user_id,
        filename=request.filename,
        content=request.content,
        draft=draft.model_dump(mode="json"),
        warnings=warnings,
        status="parsed",
        provider=provider,
        model=model,
    )
    session.add(doc)
    await session.commit()
    await session.refresh(doc)
    return _to_out(doc)


@router.get("/ai/framework/latest", response_model=FrameworkDocumentOut)
async def latest_framework_document(
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> FrameworkDocumentOut:
    doc = await session.scalar(
        select(FrameworkDocument)
        .where(FrameworkDocument.user_id == principal.user_id)
        .order_by(FrameworkDocument.created_at.desc(), FrameworkDocument.id.desc())
        .limit(1)
    )
    if doc is None:
        raise AppError(ErrorCode.NOT_FOUND, "no framework document parsed yet")
    return _to_out(doc)


@router.get("/ai/framework", response_model=list[FrameworkDocumentOut])
async def list_framework_documents(
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> list[FrameworkDocumentOut]:
    rows = (
        await session.scalars(
            select(FrameworkDocument)
            .where(FrameworkDocument.user_id == principal.user_id)
            .order_by(FrameworkDocument.created_at.desc())
            .limit(20)
        )
    ).all()
    return [_to_out(row) for row in rows]


@router.post("/ai/framework/{document_id}/apply", response_model=FrameworkApplyOut)
async def apply_framework_document(
    document_id: UUID,
    request: FrameworkApplyRequest,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> FrameworkApplyOut:
    doc = await _load_document(session, principal.user_id, document_id)
    if doc.status == "applied":
        raise AppError(
            ErrorCode.CONFLICT,
            "framework document was already applied",
            details={"document_id": str(doc.id), "reason": "already_applied"},
        )
    draft = FrameworkDraft.model_validate(doc.draft)
    today = utc_today()
    created_accounts = 0
    created_categories = 0
    created_goal_id: UUID | None = None
    created_milestones = 0
    created_events = 0
    created_investments = 0
    created_reminders = 0
    created_fx_rate_id: UUID | None = None

    async def create(entity: str, payload: dict[str, Any], entity_id: UUID | None = None) -> UUID:
        outcome = await apply_mutation(
            session,
            user_id=principal.user_id,
            entity_name=entity,
            entity_id=entity_id or uuid7(),
            op="create",
            base_version=0,
            payload=payload,
            mutation_id=mutation_id,
        )
        return outcome.entity_id

    existing_account_rows = list(
        await session.scalars(
            select(Account).where(
                Account.user_id == principal.user_id, Account.deleted_at.is_(None)
            )
        )
    )
    existing_accounts = {(row.name.strip().lower(), row.currency) for row in existing_account_rows}
    accounts_by_currency: dict[str, UUID] = {}
    for row in existing_account_rows:
        accounts_by_currency.setdefault(row.currency.upper(), row.id)

    if request.apply_accounts:
        for account in draft.accounts:
            key = (account.name.strip().lower(), account.currency)
            if key in existing_accounts:
                continue
            new_account_id = await create(
                "account",
                {
                    "name": account.name,
                    "type": account.type if account.type else "checking",
                    "currency": account.currency,
                    "institution": None,
                    "opening_balance_minor": account.balance_minor,
                    "archived": False,
                },
            )
            created_accounts += 1
            existing_accounts.add(key)
            accounts_by_currency.setdefault(account.currency.upper(), new_account_id)

    if request.apply_categories:
        existing_categories: set[str] = {
            row.name.strip().lower()
            for row in (
                await session.scalars(
                    select(Category).where(
                        Category.user_id == principal.user_id, Category.deleted_at.is_(None)
                    )
                )
            ).all()
        }
        for category in draft.categories:
            category_key = category.name.strip().lower()
            if not category_key or category_key in existing_categories:
                continue
            await create(
                "category",
                {
                    "name": category.name,
                    "kind": "expense",
                    "parent_id": None,
                    "color": None,
                    "bucket": category.bucket,
                },
            )
            created_categories += 1
            existing_categories.add(category_key)

    if request.apply_goal and draft.goal is not None:
        target_date = draft.goal.target_date or (today + timedelta(days=365))
        if target_date < today:
            target_date = today + timedelta(days=365)
        created_goal_id = await create(
            "goal",
            {
                "name": draft.goal.name,
                "target_minor": draft.goal.target_minor,
                "currency": draft.goal.currency,
                "target_date": target_date.isoformat(),
                "account_id": None,
                "priority": 100,
            },
        )
        for milestone in draft.milestones:
            session.add(
                GoalMilestone(
                    id=uuid7(),
                    user_id=principal.user_id,
                    goal_id=created_goal_id,
                    name=milestone.name,
                    target_minor=milestone.target_minor,
                    target_date=milestone.target_date,
                )
            )
            created_milestones += 1

    if request.apply_planned_events:
        for event in draft.planned_events:
            session.add(
                PlannedEvent(
                    id=uuid7(),
                    user_id=principal.user_id,
                    name=event.name,
                    date=event.date,
                    direction=event.direction,
                    amount_minor=event.amount_minor,
                    currency=event.currency,
                    scenario=event.scenario,
                    status="planned",
                    include_in_projection=event.include_in_projection,
                    recurrence=event.recurrence,
                    account_id=accounts_by_currency.get(event.currency.upper()),
                    notes="Imported from framework document",
                )
            )
            created_events += 1

    if request.apply_investments:
        for investment in draft.investments:
            session.add(
                Investment(
                    id=uuid7(),
                    user_id=principal.user_id,
                    name=investment.name,
                    symbol=investment.symbol,
                    asset_class=investment.asset_class,
                    invested_minor=investment.invested_minor,
                    current_value_minor=investment.current_value_minor,
                    currency=investment.currency,
                )
            )
            created_investments += 1

    if request.apply_reminders:
        for reminder in draft.reminders:
            session.add(
                Reminder(
                    id=uuid7(),
                    user_id=principal.user_id,
                    title=reminder.title,
                    due_date=reminder.due_date,
                    cadence=reminder.cadence,
                )
            )
            created_reminders += 1

    if request.apply_conversion and draft.conversion is not None:
        rate_date = draft.conversion.date or today
        existing_rate = await session.scalar(
            select(FxRate).where(
                FxRate.user_id == principal.user_id,
                FxRate.from_currency == draft.conversion.from_currency,
                FxRate.to_currency == draft.conversion.to_currency,
                FxRate.rate_date == rate_date,
                FxRate.source == "framework",
                FxRate.deleted_at.is_(None),
            )
        )
        if existing_rate is not None:
            created_fx_rate_id = existing_rate.id
        else:
            created_fx_rate_id = await create(
                "fx_rate",
                {
                    "from_currency": draft.conversion.from_currency,
                    "to_currency": draft.conversion.to_currency,
                    "rate_date": rate_date.isoformat(),
                    "rate_micros": draft.conversion.rate_micros,
                    "source": "framework",
                },
            )

    doc.status = "applied"
    doc.applied_at = datetime.now(UTC)
    await session.commit()
    return FrameworkApplyOut(
        document_id=doc.id,
        status="applied",
        created_accounts=created_accounts,
        created_categories=created_categories,
        created_goal_id=created_goal_id,
        created_milestones=created_milestones,
        created_planned_events=created_events,
        created_investments=created_investments,
        created_reminders=created_reminders,
        created_fx_rate_id=created_fx_rate_id,
    )
