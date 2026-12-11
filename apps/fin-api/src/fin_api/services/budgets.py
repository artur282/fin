"""Budget progress shared by the budgets routes and the monthly report."""

from __future__ import annotations

from datetime import date
from uuid import UUID

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.models import Budget, Category, Transaction
from fin_api.schemas import BudgetStatus
from fin_api.services.periods import period_bounds


async def category_subtree(session: AsyncSession, user_id: UUID, category_id: UUID) -> set[UUID]:
    rows = await session.execute(
        select(Category.id, Category.parent_id).where(
            Category.user_id == user_id, Category.deleted_at.is_(None)
        )
    )
    children: dict[UUID | None, list[UUID]] = {}
    for child_id, parent_id in rows.all():
        children.setdefault(parent_id, []).append(child_id)
    result = {category_id}
    stack = [category_id]
    while stack:
        current = stack.pop()
        for child_id in children.get(current, []):
            if child_id not in result:
                result.add(child_id)
                stack.append(child_id)
    return result


async def budget_status(
    session: AsyncSession, user_id: UUID, month: date, period: str | None = None
) -> list[BudgetStatus]:
    statement = select(Budget).where(Budget.user_id == user_id, Budget.deleted_at.is_(None))
    if period is not None:
        statement = statement.where(Budget.period == period)
    budgets = (await session.scalars(statement.order_by(Budget.created_at.asc()))).all()

    categories = {
        row.id: row
        for row in (
            await session.scalars(
                select(Category).where(Category.user_id == user_id, Category.deleted_at.is_(None))
            )
        ).all()
    }

    statuses: list[BudgetStatus] = []
    for budget in budgets:
        start, end = period_bounds(budget.period, month)
        spent_statement = select(func.coalesce(func.sum(-Transaction.amount_minor), 0)).where(
            Transaction.user_id == user_id,
            Transaction.deleted_at.is_(None),
            Transaction.currency == budget.currency,
            Transaction.amount_minor < 0,
            Transaction.date >= start,
            Transaction.date < end,
        )
        if budget.category_id is not None:
            subtree = await category_subtree(session, user_id, budget.category_id)
            spent_statement = spent_statement.where(Transaction.category_id.in_(subtree))
        spent = int(await session.scalar(spent_statement) or 0)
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
            )
        )
    return statuses
