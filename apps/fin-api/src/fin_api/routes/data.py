"""Data routes: the full user export and destructive account deletion."""

from __future__ import annotations

from datetime import UTC, datetime

from fastapi import APIRouter, Depends, Response, status
from py_core.errors import AppError, ErrorCode
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.cookies import clear_refresh_cookie
from fin_api.db import get_session
from fin_api.deps import get_current_user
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
    FxRate,
    Goal,
    Subscription,
    Transaction,
    User,
)
from fin_api.schemas import (
    AccountOut,
    BudgetOut,
    CategoryOut,
    DataExport,
    DeleteMeRequest,
    FxRateOut,
    GoalOut,
    SubscriptionOut,
    TransactionOut,
    UserOut,
)
from fin_api.security import verify_password

router = APIRouter(tags=["data"])

_SCHEMA_VERSION = 1
_CONFIRMATION = "DELETE"
_REJECTED_DELETE = "password or confirmation does not match"


@router.get("/export", response_model=DataExport)
async def export_data(
    user: User = Depends(get_current_user),
    session: AsyncSession = Depends(get_session),
) -> DataExport:
    accounts = await session.scalars(
        select(Account)
        .where(Account.user_id == user.id, Account.deleted_at.is_(None))
        .order_by(Account.created_at.asc(), Account.id.asc())
    )
    categories = await session.scalars(
        select(Category)
        .where(Category.user_id == user.id, Category.deleted_at.is_(None))
        .order_by(Category.created_at.asc(), Category.id.asc())
    )
    transactions = await session.scalars(
        select(Transaction)
        .where(Transaction.user_id == user.id, Transaction.deleted_at.is_(None))
        .order_by(Transaction.created_at.asc(), Transaction.id.asc())
    )
    subscriptions = await session.scalars(
        select(Subscription)
        .where(Subscription.user_id == user.id, Subscription.deleted_at.is_(None))
        .order_by(Subscription.created_at.asc(), Subscription.id.asc())
    )
    budgets = await session.scalars(
        select(Budget)
        .where(Budget.user_id == user.id, Budget.deleted_at.is_(None))
        .order_by(Budget.created_at.asc(), Budget.id.asc())
    )
    goals = await session.scalars(
        select(Goal)
        .where(Goal.user_id == user.id, Goal.deleted_at.is_(None))
        .order_by(Goal.created_at.asc(), Goal.id.asc())
    )
    fx_rates = await session.scalars(
        select(FxRate)
        .where(FxRate.user_id == user.id, FxRate.deleted_at.is_(None))
        .order_by(FxRate.created_at.asc(), FxRate.id.asc())
    )
    return DataExport(
        schema_version=_SCHEMA_VERSION,
        exported_at=datetime.now(UTC),
        user=UserOut(
            id=user.id,
            email=user.email,
            base_currency=user.base_currency,
            preferred_language=user.preferred_language,
            onboarding_completed=user.onboarding_completed_at is not None,
            created_at=user.created_at,
        ),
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
    )


@router.delete("/me", status_code=status.HTTP_204_NO_CONTENT)
async def delete_me(
    payload: DeleteMeRequest,
    response: Response,
    user: User = Depends(get_current_user),
    session: AsyncSession = Depends(get_session),
) -> Response:
    """Delete the account row; PostgreSQL cascades devices, tokens and every entity."""

    if payload.confirm != _CONFIRMATION or not verify_password(
        user.password_hash, payload.password
    ):
        raise AppError(ErrorCode.INVALID_INPUT, _REJECTED_DELETE)
    await session.delete(user)
    await session.commit()
    clear_refresh_cookie(response)
    response.status_code = status.HTTP_204_NO_CONTENT
    return response
