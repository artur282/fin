"""Account balance derived from the opening balance and live transactions."""

from __future__ import annotations

from uuid import UUID

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.models import Account, Transaction


async def account_balance(session: AsyncSession, user_id: UUID, account: Account) -> int:
    total = await session.scalar(
        select(func.coalesce(func.sum(Transaction.amount_minor), 0)).where(
            Transaction.user_id == user_id,
            Transaction.account_id == account.id,
            Transaction.deleted_at.is_(None),
        )
    )
    return account.opening_balance_minor + int(total or 0)
