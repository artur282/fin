"""Budgets routes: CRUD over the shared mutation service plus computed status."""

from __future__ import annotations

from uuid import UUID

from fastapi import APIRouter, Depends, Query, Response, status
from py_core.errors import AppError, ErrorCode
from py_core.ids import uuid7
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.db import get_session
from fin_api.deps import Principal, get_current_user, get_principal, idempotency_key
from fin_api.entities import budget_payload
from fin_api.models import Budget, User
from fin_api.mutations import apply_mutation
from fin_api.schemas import (
    BudgetCreate,
    BudgetOut,
    BudgetPeriod,
    BudgetStatus,
    BudgetSuggestionOut,
    BudgetUpdate,
)
from fin_api.services.budgets import budget_status, suggest_budgets
from fin_api.services.periods import parse_month, utc_today

router = APIRouter(tags=["budgets"])


async def _load_budget(session: AsyncSession, principal: Principal, budget_id: UUID) -> Budget:
    budget = await session.get(Budget, budget_id)
    if budget is None or budget.user_id != principal.user_id or budget.deleted_at is not None:
        raise AppError(
            ErrorCode.NOT_FOUND,
            "budget not found",
            details={"budget_id": str(budget_id)},
        )
    return budget


@router.get("/budgets", response_model=list[BudgetOut])
async def list_budgets(
    period: BudgetPeriod | None = Query(default=None),
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> list[BudgetOut]:
    statement = select(Budget).where(
        Budget.user_id == principal.user_id, Budget.deleted_at.is_(None)
    )
    if period is not None:
        statement = statement.where(Budget.period == period)
    rows = (
        await session.scalars(statement.order_by(Budget.created_at.asc(), Budget.id.asc()))
    ).all()
    return [BudgetOut.model_validate(budget_payload(row)) for row in rows]


@router.get("/budgets/status", response_model=list[BudgetStatus])
async def get_budget_status(
    month: str | None = Query(default=None),
    period: BudgetPeriod | None = Query(default=None),
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> list[BudgetStatus]:
    target = parse_month(month) if month is not None else utc_today().replace(day=1)
    return await budget_status(session, principal.user_id, target, period)


@router.get("/budgets/suggestions", response_model=list[BudgetSuggestionOut])
async def budget_suggestions(
    months: int = Query(default=3, ge=1, le=12),
    user: User = Depends(get_current_user),
    session: AsyncSession = Depends(get_session),
) -> list[BudgetSuggestionOut]:
    return await suggest_budgets(session, user.id, user.base_currency, months=months)


@router.post("/budgets", response_model=BudgetOut, status_code=status.HTTP_201_CREATED)
async def create_budget(
    request: BudgetCreate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> BudgetOut:
    outcome = await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="budget",
        entity_id=uuid7(),
        op="create",
        base_version=0,
        payload=request.model_dump(mode="json"),
        mutation_id=mutation_id,
    )
    await session.commit()
    return BudgetOut.model_validate(outcome.payload)


@router.patch("/budgets/{budget_id}", response_model=BudgetOut)
async def update_budget(
    budget_id: UUID,
    request: BudgetUpdate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> BudgetOut:
    budget = await _load_budget(session, principal, budget_id)
    outcome = await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="budget",
        entity_id=budget.id,
        op="update",
        base_version=budget.version,
        payload=request.model_dump(mode="json", exclude_unset=True),
        mutation_id=mutation_id,
    )
    await session.commit()
    return BudgetOut.model_validate(outcome.payload)


@router.delete("/budgets/{budget_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_budget(
    budget_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> Response:
    budget = await _load_budget(session, principal, budget_id)
    await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="budget",
        entity_id=budget.id,
        op="delete",
        base_version=budget.version,
        payload={},
        mutation_id=mutation_id,
    )
    await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)
