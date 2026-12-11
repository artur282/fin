"""Monthly report and cashflow forecast aggregation."""

from __future__ import annotations

import calendar
from datetime import date, timedelta
from uuid import UUID

from py_core.errors import AppError, ErrorCode
from sqlalchemy import and_, case, func, select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.models import Category, Subscription, Transaction
from fin_api.schemas import (
    CategoryTotal,
    CounterpartyTotal,
    ForecastMonth,
    ForecastResponse,
    MonthlyReport,
    RenewalItem,
    SubscriptionSummary,
    normalize_currency,
)
from fin_api.services.budgets import budget_status
from fin_api.services.periods import add_months, month_bounds, month_label

_ACTIVE_SUBSCRIPTION_STATUSES = ("detected", "confirmed")
_CADENCE_MONTHS = {"monthly": 1, "quarterly": 3, "yearly": 12}
_TOP_LIMIT = 5
_MAX_RENEWAL_STEPS = 5_000
_HISTORY_OFFSETS = (1, 2, 3)


def resolve_currency(value: str | None, default: str) -> str:
    """Normalize the requested currency, falling back to the user's base currency."""

    raw = default if value is None else value
    try:
        return normalize_currency(raw)
    except ValueError as exc:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "currency must be a three-letter ISO-4217 code",
            details={"currency": raw},
        ) from exc


async def window_totals(
    session: AsyncSession, user_id: UUID, start: date, end: date, currency: str
) -> tuple[int, int, int]:
    """Return (income, expenses, transaction count) for one currency and window."""

    income = func.coalesce(
        func.sum(case((Transaction.amount_minor > 0, Transaction.amount_minor), else_=0)), 0
    )
    expenses = func.coalesce(
        func.sum(case((Transaction.amount_minor < 0, -Transaction.amount_minor), else_=0)), 0
    )
    row = (
        await session.execute(
            select(income, expenses, func.count())
            .select_from(Transaction)
            .where(
                Transaction.user_id == user_id,
                Transaction.deleted_at.is_(None),
                Transaction.currency == currency,
                Transaction.date >= start,
                Transaction.date < end,
            )
        )
    ).one()
    return int(row[0]), int(row[1]), int(row[2])


async def monthly_report(
    session: AsyncSession, user_id: UUID, month: date, currency: str
) -> MonthlyReport:
    start, end = month_bounds(month)
    income, expenses, _ = await window_totals(session, user_id, start, end, currency)
    excluded = await _excluded_count(session, user_id, start, end, currency)
    variance = [
        status
        for status in await budget_status(session, user_id, month)
        if status.currency == currency
    ]
    return MonthlyReport(
        month=month_label(month),
        currency=currency,
        income_minor=income,
        expenses_minor=expenses,
        net_minor=income - expenses,
        top_categories=await _top_categories(session, user_id, start, end, currency),
        top_counterparties=await _top_counterparties(session, user_id, start, end, currency),
        subscriptions=await _subscription_summary(session, user_id, currency),
        budget_variance=variance,
        excluded_transactions=excluded,
        note=(
            f"Only {currency} transactions are included; {excluded} transactions in other "
            "currencies are excluded because v1 has no FX conversion."
        ),
    )


async def forecast(
    session: AsyncSession, user_id: UUID, months: int, currency: str
) -> ForecastResponse:
    current = date.today().replace(day=1)
    considered: list[tuple[int, int]] = []
    for offset in _HISTORY_OFFSETS:
        start = add_months(current, -offset)
        income, expenses, count = await window_totals(
            session, user_id, start, add_months(start, 1), currency
        )
        if count:
            considered.append((income, expenses))

    based_on_months = len(considered)
    renewal_buckets: dict[str, list[RenewalItem]] = {}
    if not considered:
        method = "insufficient_history"
        expected_income = expected_expenses = expected_net = lower = upper = 0
    else:
        method = "average_of_last_3_months"
        expected_income = round(sum(income for income, _ in considered) / based_on_months)
        expected_expenses = round(sum(expenses for _, expenses in considered) / based_on_months)
        expected_net = expected_income - expected_expenses
        nets = [income - expenses for income, expenses in considered]
        lower = min(nets)
        upper = max(nets)
        renewal_buckets = await _renewal_buckets(
            session, user_id, currency, current, add_months(current, months)
        )
    forecast_months = [
        ForecastMonth(
            month=month_label(add_months(current, offset)),
            expected_income_minor=expected_income,
            expected_expenses_minor=expected_expenses,
            expected_net_minor=expected_net,
            lower_minor=lower,
            upper_minor=upper,
            renewals=renewal_buckets.get(month_label(add_months(current, offset)), []),
        )
        for offset in range(months)
    ]
    return ForecastResponse(
        currency=currency,
        method=method,
        based_on_months=based_on_months,
        months=forecast_months,
    )


async def _top_categories(
    session: AsyncSession, user_id: UUID, start: date, end: date, currency: str
) -> list[CategoryTotal]:
    total = func.sum(-Transaction.amount_minor)
    name = func.coalesce(Category.name, "Uncategorized")
    rows = await session.execute(
        select(Transaction.category_id, name.label("name"), total.label("amount"))
        .select_from(Transaction)
        .outerjoin(
            Category,
            and_(Category.id == Transaction.category_id, Category.user_id == user_id),
        )
        .where(
            Transaction.user_id == user_id,
            Transaction.deleted_at.is_(None),
            Transaction.currency == currency,
            Transaction.amount_minor < 0,
            Transaction.date >= start,
            Transaction.date < end,
        )
        .group_by(Transaction.category_id, name)
        .order_by(total.desc(), name.asc())
        .limit(_TOP_LIMIT)
    )
    return [
        CategoryTotal(category_id=row[0], name=row[1], amount_minor=int(row[2]))
        for row in rows.all()
    ]


async def _top_counterparties(
    session: AsyncSession, user_id: UUID, start: date, end: date, currency: str
) -> list[CounterpartyTotal]:
    label = func.coalesce(func.nullif(Transaction.counterparty, ""), "Unknown")
    total = func.sum(-Transaction.amount_minor)
    rows = await session.execute(
        select(label.label("counterparty"), total.label("amount"))
        .select_from(Transaction)
        .where(
            Transaction.user_id == user_id,
            Transaction.deleted_at.is_(None),
            Transaction.currency == currency,
            Transaction.amount_minor < 0,
            Transaction.date >= start,
            Transaction.date < end,
        )
        .group_by(label)
        .order_by(total.desc(), label.asc())
        .limit(_TOP_LIMIT)
    )
    return [CounterpartyTotal(counterparty=row[0], amount_minor=int(row[1])) for row in rows.all()]


async def _subscription_summary(
    session: AsyncSession, user_id: UUID, currency: str
) -> SubscriptionSummary:
    subscriptions = (
        await session.scalars(
            select(Subscription).where(
                Subscription.user_id == user_id,
                Subscription.deleted_at.is_(None),
                Subscription.currency == currency,
                Subscription.status.in_(_ACTIVE_SUBSCRIPTION_STATUSES),
            )
        )
    ).all()
    monthly = sum(
        _normalized_monthly_minor(subscription.amount_minor, subscription.cadence)
        for subscription in subscriptions
    )
    return SubscriptionSummary(count=len(subscriptions), monthly_minor=monthly)


async def _excluded_count(
    session: AsyncSession, user_id: UUID, start: date, end: date, currency: str
) -> int:
    count = await session.scalar(
        select(func.count())
        .select_from(Transaction)
        .where(
            Transaction.user_id == user_id,
            Transaction.deleted_at.is_(None),
            Transaction.currency != currency,
            Transaction.date >= start,
            Transaction.date < end,
        )
    )
    return int(count or 0)


async def _renewal_buckets(
    session: AsyncSession,
    user_id: UUID,
    currency: str,
    window_start: date,
    window_end: date,
) -> dict[str, list[RenewalItem]]:
    subscriptions = (
        await session.scalars(
            select(Subscription)
            .where(
                Subscription.user_id == user_id,
                Subscription.deleted_at.is_(None),
                Subscription.currency == currency,
                Subscription.status.in_(_ACTIVE_SUBSCRIPTION_STATUSES),
            )
            .order_by(Subscription.merchant.asc(), Subscription.id.asc())
        )
    ).all()

    buckets: dict[str, list[RenewalItem]] = {}
    for subscription in subscriptions:
        occurrence = subscription.next_renewal
        steps = 0
        while occurrence < window_start and steps < _MAX_RENEWAL_STEPS:
            occurrence = _advance(occurrence, subscription.cadence)
            steps += 1
        while occurrence < window_end and steps < _MAX_RENEWAL_STEPS:
            if occurrence >= window_start:
                buckets.setdefault(month_label(occurrence), []).append(
                    RenewalItem(
                        subscription_id=subscription.id,
                        merchant=subscription.merchant,
                        amount_minor=subscription.amount_minor,
                        expected_date=occurrence,
                    )
                )
            occurrence = _advance(occurrence, subscription.cadence)
            steps += 1

    for items in buckets.values():
        items.sort(key=lambda item: (item.expected_date, item.merchant, str(item.subscription_id)))
    return buckets


def _advance(value: date, cadence: str) -> date:
    if cadence == "weekly":
        return value + timedelta(days=7)
    return _add_months_clamped(value, _CADENCE_MONTHS[cadence])


def _add_months_clamped(value: date, months: int) -> date:
    total = value.year * 12 + (value.month - 1) + months
    year, month_index = divmod(total, 12)
    month = month_index + 1
    day = min(value.day, calendar.monthrange(year, month)[1])
    return date(year, month, day)


def _normalized_monthly_minor(amount_minor: int, cadence: str) -> int:
    if cadence == "weekly":
        return amount_minor * 52 // 12
    if cadence == "quarterly":
        return amount_minor // 3
    if cadence == "yearly":
        return amount_minor // 12
    return amount_minor
