"""Deterministic demo data for local development and demos."""

from __future__ import annotations

from datetime import date, timedelta
from uuid import UUID

from py_core.ids import uuid7
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.config import Settings
from fin_api.db import Database
from fin_api.models import AIProvider, User
from fin_api.mutations import apply_mutation
from fin_api.security import hash_password

_DEMO_CATEGORIES = [
    ("Salary", "income", None),
    ("Housing", "expense", None),
    ("Groceries", "expense", None),
    ("Transport", "expense", None),
    ("Subscriptions", "expense", None),
    ("Leisure", "expense", None),
]


def _month_starts(today: date, count: int) -> list[date]:
    starts: list[date] = []
    year, month = today.year, today.month
    for _ in range(count):
        starts.append(date(year, month, 1))
        month -= 1
        if month == 0:
            month = 12
            year -= 1
    return list(reversed(starts))


async def _create(
    session: AsyncSession, user_id: UUID, entity: str, payload: dict[str, object]
) -> UUID:
    entity_id = uuid7()
    await apply_mutation(
        session,
        user_id=user_id,
        entity_name=entity,
        entity_id=entity_id,
        op="create",
        base_version=0,
        payload=payload,
    )
    return entity_id


async def seed_demo_data(
    settings: Settings, *, email: str, password: str, today: date | None = None
) -> bool:
    database = Database(settings.database_url)
    try:
        async with database.session_factory() as session:
            existing = await session.scalar(select(User).where(User.email == email.lower()))
            if existing is not None:
                return False
            user = User(
                email=email.lower(),
                password_hash=hash_password(password),
                base_currency=settings.base_currency,
            )
            session.add(user)
            await session.flush()

            checking = await _create(
                session,
                user.id,
                "account",
                {
                    "name": "Everyday checking",
                    "type": "checking",
                    "currency": settings.base_currency,
                    "institution": "Demo Bank",
                    "opening_balance_minor": 250_000,
                },
            )
            savings = await _create(
                session,
                user.id,
                "account",
                {
                    "name": "Savings",
                    "type": "savings",
                    "currency": settings.base_currency,
                    "institution": "Demo Bank",
                    "opening_balance_minor": 1_200_000,
                },
            )

            categories: dict[str, UUID] = {}
            for name, kind, parent in _DEMO_CATEGORIES:
                categories[name] = await _create(
                    session,
                    user.id,
                    "category",
                    {
                        "name": name,
                        "kind": kind,
                        "parent_id": categories.get(parent) if parent else None,
                    },
                )

            reference = today or date.today()
            for month_start in _month_starts(reference, 6):
                month_label = month_start.strftime("%B")
                await _create(
                    session,
                    user.id,
                    "transaction",
                    {
                        "account_id": str(checking),
                        "date": month_start.isoformat(),
                        "amount_minor": 320_000,
                        "currency": settings.base_currency,
                        "counterparty": "Acme Studio",
                        "description": f"Salary {month_label}",
                        "category_id": str(categories["Salary"]),
                        "source": "seed",
                    },
                )
                await _create(
                    session,
                    user.id,
                    "transaction",
                    {
                        "account_id": str(checking),
                        "date": (month_start + timedelta(days=2)).isoformat(),
                        "amount_minor": -95_000,
                        "currency": settings.base_currency,
                        "counterparty": "Landlord",
                        "description": "Rent",
                        "category_id": str(categories["Housing"]),
                        "source": "seed",
                    },
                )
                await _create(
                    session,
                    user.id,
                    "transaction",
                    {
                        "account_id": str(checking),
                        "date": (month_start + timedelta(days=5)).isoformat(),
                        "amount_minor": -21_450,
                        "currency": settings.base_currency,
                        "counterparty": "Mercadona",
                        "description": "Groceries",
                        "category_id": str(categories["Groceries"]),
                        "source": "seed",
                    },
                )
                await _create(
                    session,
                    user.id,
                    "transaction",
                    {
                        "account_id": str(checking),
                        "date": (month_start + timedelta(days=8)).isoformat(),
                        "amount_minor": -1_299,
                        "currency": settings.base_currency,
                        "counterparty": "Netflix",
                        "description": "Streaming subscription",
                        "category_id": str(categories["Subscriptions"]),
                        "source": "seed",
                    },
                )
                await _create(
                    session,
                    user.id,
                    "transaction",
                    {
                        "account_id": str(checking),
                        "date": (month_start + timedelta(days=12)).isoformat(),
                        "amount_minor": -4_500,
                        "currency": settings.base_currency,
                        "counterparty": "Metro",
                        "description": "Transport card",
                        "category_id": str(categories["Transport"]),
                        "source": "seed",
                    },
                )
                await _create(
                    session,
                    user.id,
                    "transaction",
                    {
                        "account_id": str(savings),
                        "date": (month_start + timedelta(days=15)).isoformat(),
                        "amount_minor": 50_000,
                        "currency": settings.base_currency,
                        "counterparty": "Transfer",
                        "description": "Monthly savings",
                        "source": "seed",
                    },
                )

            await _create(
                session,
                user.id,
                "budget",
                {
                    "category_id": str(categories["Groceries"]),
                    "period": "month",
                    "amount_minor": 40_000,
                    "currency": settings.base_currency,
                    "rollover": False,
                },
            )
            await _create(
                session,
                user.id,
                "budget",
                {
                    "category_id": str(categories["Housing"]),
                    "period": "month",
                    "amount_minor": 100_000,
                    "currency": settings.base_currency,
                    "rollover": False,
                },
            )
            await _create(
                session,
                user.id,
                "goal",
                {
                    "name": "Emergency fund",
                    "target_minor": 600_000,
                    "currency": settings.base_currency,
                    "target_date": (reference + timedelta(days=365)).isoformat(),
                    "account_id": str(savings),
                },
            )

            next_month = date(
                reference.year + (1 if reference.month == 12 else 0),
                1 if reference.month == 12 else reference.month + 1,
                1,
            )
            await _create(
                session,
                user.id,
                "subscription",
                {
                    "merchant": "Netflix",
                    "amount_minor": 1_299,
                    "currency": settings.base_currency,
                    "cadence": "monthly",
                    "next_renewal": (next_month + timedelta(days=8)).isoformat(),
                    "status": "confirmed",
                    "confidence": 100,
                },
            )

            # The mock provider makes /ask usable in a fresh demo without a key.
            session.add(
                AIProvider(
                    user_id=user.id,
                    provider="mock",
                    model="mock-1",
                    enabled=True,
                )
            )
            await session.commit()
            return True
    finally:
        await database.dispose()
