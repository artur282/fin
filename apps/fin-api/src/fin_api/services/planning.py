"""Planning helpers: recurrences, goal metrics and FX-converted bucket math."""

from __future__ import annotations

from calendar import monthrange
from dataclasses import dataclass
from datetime import date, timedelta
from uuid import UUID

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.models import Account, Category, Goal, Transaction
from fin_api.services.balances import account_balance
from fin_api.services.fx import FxResolver
from fin_api.services.periods import add_months

MAX_OCCURRENCES = 5_000


def add_interval(start: date, cadence: str) -> date:
    """Advance a date by a recurrence cadence, clamping the day to month end."""

    if cadence == "weekly":
        return start + timedelta(days=7)
    months = {"monthly": 1, "quarterly": 3, "yearly": 12}.get(cadence)
    if months is None:
        return start
    total = start.year * 12 + (start.month - 1) + months
    year, month_index = divmod(total, 12)
    month = month_index + 1
    day = min(start.day, monthrange(year, month)[1])
    return date(year, month, day)


def expand_occurrences(start: date, recurrence: str, until: date) -> list[date]:
    """Occurrence dates from start through until (inclusive), bounded."""

    if start > until:
        return []
    if recurrence == "none":
        return [start]
    dates: list[date] = []
    current = start
    while current <= until and len(dates) < MAX_OCCURRENCES:
        dates.append(current)
        nxt = add_interval(current, recurrence)
        if nxt <= current:
            break
        current = nxt
    return dates


def goal_metrics(
    target_minor: int, progress_minor: int, target_date: date, today: date
) -> tuple[int, int, int]:
    """Return (months_left, required_monthly_minor, buffer_minor)."""

    months_left = max((target_date.year - today.year) * 12 + (target_date.month - today.month), 0)
    remaining = max(target_minor - progress_minor, 0)
    divisor = max(months_left, 1)
    required = (remaining + divisor - 1) // divisor if remaining > 0 else 0
    buffer = max(progress_minor - target_minor, 0)
    return months_left, required, buffer


async def goal_progress(session: AsyncSession, user_id: UUID, goal: Goal) -> int:
    if goal.account_id is None:
        return 0
    account = await session.get(Account, goal.account_id)
    if account is None or account.user_id != user_id or account.deleted_at is not None:
        return 0
    return await account_balance(session, user_id, account)


async def goals_required_monthly(
    session: AsyncSession,
    user_id: UUID,
    target_currency: str,
    resolver: FxResolver,
    today: date,
) -> int:
    """Sum required monthly contributions of active goals converted to currency."""

    goals = (
        await session.scalars(
            select(Goal).where(Goal.user_id == user_id, Goal.deleted_at.is_(None))
        )
    ).all()
    total = 0
    for goal in goals:
        progress = await goal_progress(session, user_id, goal)
        _, required, _ = goal_metrics(goal.target_minor, progress, goal.target_date, today)
        if required <= 0:
            continue
        if goal.currency == target_currency:
            total += required
            continue
        converted = resolver.resolve(goal.currency, target_currency, today)
        if converted is None:
            continue
        from fin_api.services.fx import convert_minor

        total += convert_minor(required, converted.rate_micros, reciprocal=converted.reciprocal)
    return total


@dataclass
class ConvertedFlows:
    income_minor: int = 0
    expenses_minor: int = 0
    uncategorized_excluded: int = 0
    converted: int = 0
    excluded: int = 0


async def converted_month_flows(
    session: AsyncSession,
    user_id: UUID,
    start: date,
    end: date,
    currency: str,
    resolver: FxResolver,
    *,
    bucket: str | None = None,
    exclude_buckets: bool = False,
) -> tuple[int, int, int]:
    """Converted (income, expenses, uncategorized) of non-transfer flows in [start, end)."""

    rows = (
        await session.execute(
            select(
                Transaction.amount_minor,
                Transaction.currency,
                Transaction.date,
                Transaction.category_id,
            ).where(
                Transaction.user_id == user_id,
                Transaction.deleted_at.is_(None),
                Transaction.transfer_id.is_(None),
                Transaction.date >= start,
                Transaction.date < end,
            )
        )
    ).all()
    categories: dict[UUID, Category] = {}
    if rows:
        category_rows = (
            await session.scalars(
                select(Category).where(Category.user_id == user_id, Category.deleted_at.is_(None))
            )
        ).all()
        categories = {row.id: row for row in category_rows}

    from fin_api.services.fx import convert_minor

    income = 0
    expenses = 0
    uncategorized = 0
    for amount_minor, row_currency, row_date, category_id in rows:
        category = categories.get(category_id) if category_id else None
        row_bucket = category.bucket if category is not None else None
        if bucket is not None:
            if exclude_buckets:
                if row_bucket == bucket:
                    continue
            elif row_bucket != bucket:
                if bucket == "uncategorized":
                    pass
                else:
                    continue
        amount = amount_minor
        if row_currency != currency:
            converted = resolver.resolve(row_currency, currency, row_date)
            if converted is None:
                continue
            amount = convert_minor(
                amount_minor, converted.rate_micros, reciprocal=converted.reciprocal
            )
        if amount > 0:
            income += amount
        elif amount < 0:
            expenses += -amount
            if row_bucket is None and category_id is None:
                uncategorized += -amount
    return income, expenses, uncategorized


async def account_totals_by_currency(
    session: AsyncSession, user_id: UUID, include_archived: bool = False
) -> dict[str, int]:
    """Sum live account balances grouped by account currency."""

    statement = select(Account).where(Account.user_id == user_id, Account.deleted_at.is_(None))
    if not include_archived:
        statement = statement.where(Account.archived_at.is_(None))
    accounts = (await session.scalars(statement)).all()
    totals: dict[str, int] = {}
    for account in accounts:
        balance = await account_balance(session, user_id, account)
        totals[account.currency] = totals.get(account.currency, 0) + balance
    return totals


__all__ = [
    "MAX_OCCURRENCES",
    "account_totals_by_currency",
    "add_interval",
    "add_months",
    "converted_month_flows",
    "expand_occurrences",
    "goal_metrics",
    "goal_progress",
    "goals_required_monthly",
]
