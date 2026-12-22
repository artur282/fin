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
from fin_api.services.fx import (
    ConversionTracker,
    FxResolver,
    applied_rates_payload,
    load_fx_resolver,
)
from fin_api.services.periods import add_months, month_bounds, month_label, utc_today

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
            "currency must be a 3-10 character uppercase code",
            details={"currency": raw},
        ) from exc


async def _native_window_totals(
    session: AsyncSession, user_id: UUID, start: date, end: date, currency: str
) -> tuple[int, int, int]:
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
                Transaction.transfer_id.is_(None),
                Transaction.currency == currency,
                Transaction.date >= start,
                Transaction.date < end,
            )
        )
    ).one()
    return int(row[0]), int(row[1]), int(row[2])


async def _foreign_rows(
    session: AsyncSession, user_id: UUID, start: date, end: date, currency: str
) -> list[tuple[date, int, str, UUID | None, str | None]]:
    rows = (
        await session.execute(
            select(
                Transaction.date,
                Transaction.amount_minor,
                Transaction.currency,
                Transaction.category_id,
                Transaction.counterparty,
            ).where(
                Transaction.user_id == user_id,
                Transaction.deleted_at.is_(None),
                Transaction.transfer_id.is_(None),
                Transaction.currency != currency,
                Transaction.date >= start,
                Transaction.date < end,
            )
        )
    ).all()
    return [(row[0], int(row[1]), str(row[2]), row[3], row[4]) for row in rows]


async def _window_totals(
    session: AsyncSession,
    user_id: UUID,
    start: date,
    end: date,
    currency: str,
    resolver: FxResolver,
    tracker: ConversionTracker,
) -> tuple[int, int, int]:
    """Totals for one window, converting foreign rows at their transaction date."""

    income, expenses, count = await _native_window_totals(session, user_id, start, end, currency)
    for tx_date, amount_minor, row_currency, _category_id, _counterparty in await _foreign_rows(
        session, user_id, start, end, currency
    ):
        result = resolver.convert(amount_minor, row_currency, currency, tx_date)
        if result is None:
            tracker.record_excluded()
            continue
        converted, rate = result
        tracker.record_conversion(rate)
        count += 1
        if converted > 0:
            income += converted
        elif converted < 0:
            expenses += -converted
    return income, expenses, count


async def window_totals(
    session: AsyncSession, user_id: UUID, start: date, end: date, currency: str
) -> tuple[int, int, int]:
    """Return (income, expenses, transaction count) for one currency and window."""

    resolver = await load_fx_resolver(session, user_id)
    return await _window_totals(
        session, user_id, start, end, currency, resolver, ConversionTracker()
    )


async def monthly_report(
    session: AsyncSession, user_id: UUID, month: date, currency: str
) -> MonthlyReport:
    start, end = month_bounds(month)
    resolver = await load_fx_resolver(session, user_id)
    tracker = ConversionTracker()

    income, expenses, _ = await _native_window_totals(session, user_id, start, end, currency)
    category_names = {
        row.id: row.name
        for row in (
            await session.scalars(select(Category).where(Category.user_id == user_id))
        ).all()
    }
    category_totals = await _native_category_totals(session, user_id, start, end, currency)
    counterparty_totals = await _native_counterparty_totals(session, user_id, start, end, currency)
    for tx_date, amount_minor, row_currency, category_id, counterparty in await _foreign_rows(
        session, user_id, start, end, currency
    ):
        result = resolver.convert(amount_minor, row_currency, currency, tx_date)
        if result is None:
            tracker.record_excluded()
            continue
        converted, rate = result
        tracker.record_conversion(rate)
        if converted > 0:
            income += converted
            continue
        if converted < 0:
            expenses += -converted
            category_name = (
                category_names.get(category_id, "Uncategorized")
                if category_id is not None
                else "Uncategorized"
            )
            category_key = (category_id, category_name)
            category_totals[category_key] = category_totals.get(category_key, 0) + (-converted)
            label = counterparty if counterparty else "Unknown"
            counterparty_totals[label] = counterparty_totals.get(label, 0) + (-converted)

    top_categories = [
        CategoryTotal(category_id=category_id, name=name, amount_minor=amount)
        for (category_id, name), amount in sorted(
            category_totals.items(), key=lambda item: (-item[1], item[0][1])
        )[:_TOP_LIMIT]
    ]
    top_counterparties = [
        CounterpartyTotal(counterparty=label, amount_minor=amount)
        for label, amount in sorted(
            counterparty_totals.items(), key=lambda item: (-item[1], item[0])
        )[:_TOP_LIMIT]
    ]
    subscriptions = await _subscription_summary(
        session, user_id, currency, resolver, start, tracker
    )
    variance = [
        status
        for status in await budget_status(session, user_id, month)
        if status.currency == currency
    ]
    if tracker.converted or tracker.applied_rates():
        note = (
            f"Converted {tracker.converted} transactions to {currency} using FX rates; "
            f"{tracker.excluded} transactions in other currencies are excluded because "
            "no FX rate applies."
        )
    else:
        note = (
            f"Only {currency} transactions are included; {tracker.excluded} transactions in "
            "other currencies are excluded because v1 has no FX conversion."
        )
    return MonthlyReport(
        month=month_label(month),
        currency=currency,
        income_minor=income,
        expenses_minor=expenses,
        net_minor=income - expenses,
        top_categories=top_categories,
        top_counterparties=top_counterparties,
        subscriptions=subscriptions,
        budget_variance=variance,
        excluded_transactions=tracker.excluded,
        note=note,
        converted_transactions=tracker.converted,
        applied_rates=applied_rates_payload(tracker.applied_rates()),
    )


async def forecast(
    session: AsyncSession, user_id: UUID, months: int, currency: str
) -> ForecastResponse:
    current = utc_today().replace(day=1)
    resolver = await load_fx_resolver(session, user_id)
    tracker = ConversionTracker()
    considered: list[tuple[int, int]] = []
    for offset in _HISTORY_OFFSETS:
        start = add_months(current, -offset)
        income, expenses, count = await _window_totals(
            session, user_id, start, add_months(start, 1), currency, resolver, tracker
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
            session, user_id, currency, current, add_months(current, months), resolver, tracker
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
        converted_transactions=tracker.converted,
        excluded_transactions=tracker.excluded,
        applied_rates=applied_rates_payload(tracker.applied_rates()),
    )


async def _native_category_totals(
    session: AsyncSession, user_id: UUID, start: date, end: date, currency: str
) -> dict[tuple[UUID | None, str], int]:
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
            Transaction.transfer_id.is_(None),
            Transaction.currency == currency,
            Transaction.amount_minor < 0,
            Transaction.date >= start,
            Transaction.date < end,
        )
        .group_by(Transaction.category_id, name)
    )
    return {(row[0], str(row[1])): int(row[2]) for row in rows.all()}


async def _native_counterparty_totals(
    session: AsyncSession, user_id: UUID, start: date, end: date, currency: str
) -> dict[str, int]:
    label = func.coalesce(func.nullif(Transaction.counterparty, ""), "Unknown")
    total = func.sum(-Transaction.amount_minor)
    rows = await session.execute(
        select(label.label("counterparty"), total.label("amount"))
        .select_from(Transaction)
        .where(
            Transaction.user_id == user_id,
            Transaction.deleted_at.is_(None),
            Transaction.transfer_id.is_(None),
            Transaction.currency == currency,
            Transaction.amount_minor < 0,
            Transaction.date >= start,
            Transaction.date < end,
        )
        .group_by(label)
    )
    return {str(row[0]): int(row[1]) for row in rows.all()}


async def _subscription_summary(
    session: AsyncSession,
    user_id: UUID,
    currency: str,
    resolver: FxResolver,
    rate_date: date,
    tracker: ConversionTracker,
) -> SubscriptionSummary:
    subscriptions = (
        await session.scalars(
            select(Subscription).where(
                Subscription.user_id == user_id,
                Subscription.deleted_at.is_(None),
                Subscription.status.in_(_ACTIVE_SUBSCRIPTION_STATUSES),
            )
        )
    ).all()
    count = 0
    monthly = 0
    for subscription in subscriptions:
        amount = subscription.amount_minor
        if subscription.currency != currency:
            result = resolver.convert(
                subscription.amount_minor, subscription.currency, currency, rate_date
            )
            if result is None:
                continue
            amount, rate = result
            tracker.record_rate(rate)
        count += 1
        monthly += _normalized_monthly_minor(amount, subscription.cadence)
    return SubscriptionSummary(count=count, monthly_minor=monthly)


async def _renewal_buckets(
    session: AsyncSession,
    user_id: UUID,
    currency: str,
    window_start: date,
    window_end: date,
    resolver: FxResolver,
    tracker: ConversionTracker,
) -> dict[str, list[RenewalItem]]:
    subscriptions = (
        await session.scalars(
            select(Subscription)
            .where(
                Subscription.user_id == user_id,
                Subscription.deleted_at.is_(None),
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
                amount: int | None = subscription.amount_minor
                if subscription.currency != currency:
                    result = resolver.convert(
                        subscription.amount_minor,
                        subscription.currency,
                        currency,
                        occurrence,
                    )
                    if result is None:
                        amount = None
                    else:
                        amount, rate = result
                        tracker.record_rate(rate)
                if amount is not None:
                    buckets.setdefault(month_label(occurrence), []).append(
                        RenewalItem(
                            subscription_id=subscription.id,
                            merchant=subscription.merchant,
                            amount_minor=amount,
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
