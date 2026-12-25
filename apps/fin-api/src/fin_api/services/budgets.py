"""Budget progress shared by the budgets routes and the monthly report."""

from __future__ import annotations

from datetime import date, timedelta
from uuid import UUID

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.models import Budget, Category, Transaction
from fin_api.schemas import BudgetStatus, BudgetSuggestionOut
from fin_api.services.fx import (
    ConversionTracker,
    FxResolver,
    applied_rates_payload,
    load_fx_resolver,
)
from fin_api.services.periods import add_months, period_bounds, utc_today


def _children_map(rows: list[tuple[UUID, UUID | None]]) -> dict[UUID | None, list[UUID]]:
    children: dict[UUID | None, list[UUID]] = {}
    for child_id, parent_id in rows:
        children.setdefault(parent_id, []).append(child_id)
    return children


def _subtree_from_children(category_id: UUID, children: dict[UUID | None, list[UUID]]) -> set[UUID]:
    result = {category_id}
    stack = [category_id]
    while stack:
        current = stack.pop()
        for child_id in children.get(current, []):
            if child_id not in result:
                result.add(child_id)
                stack.append(child_id)
    return result


async def category_subtree(session: AsyncSession, user_id: UUID, category_id: UUID) -> set[UUID]:
    rows = (
        await session.execute(
            select(Category.id, Category.parent_id).where(
                Category.user_id == user_id, Category.deleted_at.is_(None)
            )
        )
    ).all()
    return _subtree_from_children(category_id, _children_map([(row[0], row[1]) for row in rows]))


async def budget_status(
    session: AsyncSession, user_id: UUID, month: date, period: str | None = None
) -> list[BudgetStatus]:
    statement = select(Budget).where(Budget.user_id == user_id, Budget.deleted_at.is_(None))
    if period is not None:
        statement = statement.where(Budget.period == period)
    budgets = (await session.scalars(statement.order_by(Budget.created_at.asc()))).all()

    category_rows = (
        await session.scalars(
            select(Category).where(Category.user_id == user_id, Category.deleted_at.is_(None))
        )
    ).all()
    categories = {row.id: row for row in category_rows}
    children = _children_map([(row.id, row.parent_id) for row in category_rows])
    resolver = await load_fx_resolver(session, user_id)

    statuses: list[BudgetStatus] = []
    for budget in budgets:
        subtree: set[UUID] | None = None
        if budget.category_id is not None:
            subtree = _subtree_from_children(budget.category_id, children)
        spent = 0
        tracker = ConversionTracker()
        if budget.period == "week":
            # A weekly budget covers every week window of the requested month,
            # anchored on its first day and clipped to the month end.
            month_start, month_end = period_bounds("month", month)
            start, end = month_start, month_end
            window_start = month_start
            while window_start < month_end:
                window_end = min(window_start + timedelta(days=7), month_end)
                spent += await _native_spent(
                    session, user_id, budget, window_start, window_end, subtree
                )
                spent += await _converted_spent(
                    session,
                    user_id,
                    budget,
                    window_start,
                    window_end,
                    subtree,
                    resolver,
                    tracker,
                )
                window_start = window_end
        else:
            start, end = period_bounds(budget.period, month)
            spent = await _native_spent(session, user_id, budget, start, end, subtree)
            spent += await _converted_spent(
                session, user_id, budget, start, end, subtree, resolver, tracker
            )
        remaining = budget.amount_minor - spent
        percent = (spent * 100) // budget.amount_minor if budget.amount_minor else 0
        alert = "over" if spent > budget.amount_minor else ("warning" if percent >= 80 else "ok")
        category = categories.get(budget.category_id) if budget.category_id else None
        statuses.append(
            BudgetStatus(
                budget_id=budget.id,
                category_id=budget.category_id,
                category_name=category.name if category is not None else None,
                currency=budget.currency,
                period=budget.period,
                window_start=start,
                window_end=end,
                amount_minor=budget.amount_minor,
                spent_minor=spent,
                remaining_minor=remaining,
                percent=percent,
                alert=alert,
                converted_transactions=tracker.converted,
                excluded_transactions=tracker.excluded,
                applied_rates=applied_rates_payload(tracker.applied_rates()),
            )
        )
    return statuses


async def _native_spent(
    session: AsyncSession,
    user_id: UUID,
    budget: Budget,
    start: date,
    end: date,
    subtree: set[UUID] | None,
) -> int:
    statement = select(func.coalesce(func.sum(-Transaction.amount_minor), 0)).where(
        Transaction.user_id == user_id,
        Transaction.deleted_at.is_(None),
        Transaction.transfer_id.is_(None),
        Transaction.currency == budget.currency,
        Transaction.amount_minor < 0,
        Transaction.date >= start,
        Transaction.date < end,
    )
    if subtree is not None:
        statement = statement.where(Transaction.category_id.in_(subtree))
    return int(await session.scalar(statement) or 0)


async def _converted_spent(
    session: AsyncSession,
    user_id: UUID,
    budget: Budget,
    start: date,
    end: date,
    subtree: set[UUID] | None,
    resolver: FxResolver,
    tracker: ConversionTracker,
) -> int:
    statement = select(Transaction.amount_minor, Transaction.currency, Transaction.date).where(
        Transaction.user_id == user_id,
        Transaction.deleted_at.is_(None),
        Transaction.transfer_id.is_(None),
        Transaction.currency != budget.currency,
        Transaction.amount_minor < 0,
        Transaction.date >= start,
        Transaction.date < end,
    )
    if subtree is not None:
        statement = statement.where(Transaction.category_id.in_(subtree))
    rows = (await session.execute(statement)).all()
    spent = 0
    for amount_minor, currency, transaction_date in rows:
        result = resolver.convert(amount_minor, currency, budget.currency, transaction_date)
        if result is None:
            tracker.record_excluded()
            continue
        converted, rate = result
        tracker.record_conversion(rate)
        spent += -converted
    return spent


async def suggest_budgets(
    session: AsyncSession,
    user_id: UUID,
    currency: str,
    *,
    months: int = 3,
    today: date | None = None,
) -> list[BudgetSuggestionOut]:
    """Suggest monthly budgets from recent base-currency category spending."""

    current = today or utc_today()
    current_month = current.replace(day=1)
    start = add_months(current_month, -(months - 1))
    end = add_months(current_month, 1)
    categories = {
        row.id: row.name
        for row in await session.scalars(
            select(Category)
            .where(Category.user_id == user_id, Category.deleted_at.is_(None))
            .order_by(Category.name.asc())
        )
    }
    existing_rows = list(
        await session.scalars(
            select(Budget)
            .where(
                Budget.user_id == user_id,
                Budget.deleted_at.is_(None),
                Budget.category_id.is_not(None),
            )
            .order_by(Budget.created_at.asc(), Budget.id.asc())
        )
    )
    existing = {
        (row.category_id, row.currency, row.period): row.id
        for row in existing_rows
        if row.category_id is not None
    }
    rows = (
        await session.execute(
            select(
                Transaction.category_id,
                func.sum(-Transaction.amount_minor),
                func.count(func.distinct(func.date_trunc("month", Transaction.date))),
            )
            .where(
                Transaction.user_id == user_id,
                Transaction.deleted_at.is_(None),
                Transaction.transfer_id.is_(None),
                Transaction.amount_minor < 0,
                Transaction.currency == currency,
                Transaction.category_id.is_not(None),
                Transaction.date >= start,
                Transaction.date < end,
            )
            .group_by(Transaction.category_id)
        )
    ).all()
    suggestions: list[BudgetSuggestionOut] = []
    for category_id, total, months_with_spending in rows:
        if category_id is None or category_id not in categories:
            continue
        total_minor = int(total or 0)
        if total_minor <= 0:
            continue
        average_minor = (total_minor + months // 2) // months
        suggested_minor = max(1, ((average_minor + 99) // 100) * 100)
        suggestions.append(
            BudgetSuggestionOut(
                category_id=category_id,
                category_name=categories[category_id],
                currency=currency,
                months_considered=months,
                months_with_spending=int(months_with_spending or 0),
                average_minor=average_minor,
                suggested_amount_minor=suggested_minor,
                existing_budget_id=existing.get((category_id, currency, "month")),
            )
        )
    suggestions.sort(key=lambda item: (-item.average_minor, item.category_name))
    return suggestions
