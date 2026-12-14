"""Sync routes: server-authoritative push, pull and bootstrap."""

from __future__ import annotations

from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Depends, Query
from py_core.errors import AppError
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.db import get_session
from fin_api.deps import Principal, get_principal
from fin_api.entities import (
    account_payload,
    budget_payload,
    category_payload,
    fx_rate_payload,
    goal_payload,
    subscription_payload,
    transaction_payload,
)
from fin_api.models import (
    Account,
    Budget,
    Category,
    Change,
    FxRate,
    Goal,
    Subscription,
    Transaction,
)
from fin_api.mutations import apply_mutation
from fin_api.schemas import (
    AccountOut,
    AppliedMutation,
    BootstrapResponse,
    BudgetOut,
    CategoryOut,
    ChangeOut,
    ConflictItem,
    FxRateOut,
    GoalOut,
    PullResponse,
    PushRequest,
    PushResponse,
    SubscriptionOut,
    TransactionOut,
)

router = APIRouter(tags=["sync"])


async def _last_seq(session: AsyncSession, user_id: UUID) -> int:
    """The highest change seq for a user, or 0 when it has no changes yet."""

    value = await session.scalar(select(func.max(Change.seq)).where(Change.user_id == user_id))
    return int(value) if value is not None else 0


@router.post("/sync/push", response_model=PushResponse)
async def push(
    body: PushRequest,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> PushResponse:
    applied: list[AppliedMutation] = []
    conflicts: list[ConflictItem] = []
    for mutation in body.mutations:
        try:
            async with session.begin_nested():
                outcome = await apply_mutation(
                    session,
                    user_id=principal.user_id,
                    entity_name=mutation.entity,
                    entity_id=mutation.entity_id,
                    op=mutation.op,
                    base_version=mutation.base_version,
                    payload=mutation.payload,
                    client_id=mutation.client_id,
                    mutation_id=mutation.mutation_id,
                )
            applied.append(
                AppliedMutation(
                    mutation_id=mutation.mutation_id,
                    entity_id=outcome.entity_id,
                    version=outcome.version,
                    seq=outcome.seq,
                    duplicate=outcome.duplicate,
                )
            )
        except AppError as exc:
            conflicts.append(
                ConflictItem(
                    mutation_id=mutation.mutation_id,
                    entity=mutation.entity,
                    entity_id=mutation.entity_id,
                    server_version=exc.details.get("server_version"),
                    server_payload=exc.details.get("server_payload"),
                    reason=str(exc.details.get("reason") or exc.code.value),
                )
            )
    next_seq = await _last_seq(session, principal.user_id)
    await session.commit()
    return PushResponse(applied=applied, conflicts=conflicts, next_seq=next_seq)


@router.get("/sync/pull", response_model=PullResponse)
async def pull(
    since: Annotated[int, Query(ge=0)] = 0,
    limit: Annotated[int, Query(ge=1, le=500)] = 200,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> PullResponse:
    rows = list(
        await session.scalars(
            select(Change)
            .where(Change.user_id == principal.user_id, Change.seq > since)
            .order_by(Change.seq.asc())
            .limit(limit + 1)
        )
    )
    has_more = len(rows) > limit
    rows = rows[:limit]
    changes = [
        ChangeOut(
            seq=row.seq,
            entity=row.entity,
            entity_id=row.entity_id,
            op=row.op,
            version=row.version,
            payload=row.payload,
            deleted_at=row.payload.get("deleted_at"),
        )
        for row in rows
    ]
    return PullResponse(
        changes=changes,
        next_seq=rows[-1].seq if rows else since,
        has_more=has_more,
    )


@router.get("/sync/bootstrap", response_model=BootstrapResponse)
async def bootstrap(
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> BootstrapResponse:
    # Read last_seq before the snapshot: a change committed after this point has
    # seq > last_seq, so a client that pulls right after the bootstrap sees it.
    last_seq = await _last_seq(session, principal.user_id)

    accounts = await session.scalars(
        select(Account)
        .where(Account.user_id == principal.user_id, Account.deleted_at.is_(None))
        .order_by(Account.created_at.asc(), Account.id.asc())
    )
    categories = await session.scalars(
        select(Category)
        .where(Category.user_id == principal.user_id, Category.deleted_at.is_(None))
        .order_by(Category.created_at.asc(), Category.id.asc())
    )
    transactions = await session.scalars(
        select(Transaction)
        .where(Transaction.user_id == principal.user_id, Transaction.deleted_at.is_(None))
        .order_by(Transaction.created_at.asc(), Transaction.id.asc())
    )
    subscriptions = await session.scalars(
        select(Subscription)
        .where(Subscription.user_id == principal.user_id, Subscription.deleted_at.is_(None))
        .order_by(Subscription.created_at.asc(), Subscription.id.asc())
    )
    budgets = await session.scalars(
        select(Budget)
        .where(Budget.user_id == principal.user_id, Budget.deleted_at.is_(None))
        .order_by(Budget.created_at.asc(), Budget.id.asc())
    )
    goals = await session.scalars(
        select(Goal)
        .where(Goal.user_id == principal.user_id, Goal.deleted_at.is_(None))
        .order_by(Goal.created_at.asc(), Goal.id.asc())
    )
    fx_rates = await session.scalars(
        select(FxRate)
        .where(FxRate.user_id == principal.user_id, FxRate.deleted_at.is_(None))
        .order_by(FxRate.created_at.asc(), FxRate.id.asc())
    )
    return BootstrapResponse(
        accounts=[AccountOut.model_validate(account_payload(row)) for row in accounts],
        categories=[CategoryOut.model_validate(category_payload(row)) for row in categories],
        transactions=[
            TransactionOut.model_validate(transaction_payload(row)) for row in transactions
        ],
        subscriptions=[
            SubscriptionOut.model_validate(subscription_payload(row)) for row in subscriptions
        ],
        budgets=[BudgetOut.model_validate(budget_payload(row)) for row in budgets],
        goals=[GoalOut.model_validate(goal_payload(row)) for row in goals],
        fx_rates=[FxRateOut.model_validate(fx_rate_payload(row)) for row in fx_rates],
        last_seq=last_seq,
    )
