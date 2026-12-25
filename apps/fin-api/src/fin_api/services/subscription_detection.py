"""Deterministic subscription detection from recurring expense transactions."""

from __future__ import annotations

import calendar
import statistics
from collections import defaultdict
from datetime import date, timedelta
from uuid import UUID

from py_core.ids import uuid7
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.models import Category, Subscription, Transaction
from fin_api.mutations import apply_mutation
from fin_api.schemas import SubscriptionDetectionSummary
from fin_api.services.periods import utc_today

_PROTECTED_STATUSES = frozenset({"confirmed", "ignored", "cancelled"})
# Categories that describe essential recurring spending rather than subscriptions.
_ESSENTIAL_CATEGORY_HINTS = (
    "rent",
    "housing",
    "mortgage",
    "grocer",
    "supermarket",
    "food",
    "transport",
    "transit",
    "utilit",
    "bill",
    "insurance",
    "health",
    # Spanish category names (for example "Comida", "Alquiler", "Internet").
    "aliment",
    "comida",
    "comestible",
    "supermercado",
    "mercado",
    "alquiler",
    "renta",
    "vivienda",
    "hipoteca",
    "transporte",
    "utilidad",
    "servicio",
    "factura",
    "recibo",
    "seguro",
    "salud",
    "farmacia",
    "colegio",
    "educaci",
    "internet",
    "electricidad",
    "agua",
    "gas",
)
_CADENCE_BANDS: tuple[tuple[int, int, str], ...] = (
    (6, 8, "weekly"),
    (27, 32, "monthly"),
    (85, 95, "quarterly"),
    (360, 370, "yearly"),
)


def _normalize_merchant(value: str) -> str:
    """Collapse whitespace and casefold so merchant variants share one group."""

    return " ".join(value.split()).casefold()


def _display_merchant(value: str) -> str:
    return " ".join(value.split())


def _months_ago(today: date, months: int) -> date:
    index = today.year * 12 + today.month - 1 - months
    year, month_index = divmod(index, 12)
    month = month_index + 1
    day = min(today.day, calendar.monthrange(year, month)[1])
    return date(year, month, day)


def _cadence_for(interval: int) -> str | None:
    for low, high, cadence in _CADENCE_BANDS:
        if low <= interval <= high:
            return cadence
    return None


async def detect_subscriptions(
    session: AsyncSession, user_id: UUID
) -> SubscriptionDetectionSummary:
    """Scan recurring expenses and upsert detected subscriptions through mutations.

    Essential categories (housing, groceries, transport, utilities, health and
    insurance) are ignored so recurring rent or supermarket bills are not
    classified as subscriptions; uncategorized spending is still eligible.
    """

    today = utc_today()
    # 36 months keeps three yearly occurrences inside the scan window.
    window_start = _months_ago(today, 36)
    category_names = {
        row.id: row.name.casefold()
        for row in await session.scalars(select(Category).where(Category.user_id == user_id))
    }
    transactions = list(
        await session.scalars(
            select(Transaction).where(
                Transaction.user_id == user_id,
                Transaction.deleted_at.is_(None),
                Transaction.transfer_id.is_(None),
                Transaction.amount_minor < 0,
                Transaction.date >= window_start,
                Transaction.counterparty.is_not(None),
                func.length(func.trim(Transaction.counterparty)) > 0,
            )
        )
    )

    groups: dict[tuple[str, str], list[Transaction]] = defaultdict(list)
    for row in transactions:
        if row.counterparty is None or not row.counterparty.strip():
            continue
        if row.category_id is not None:
            category_name = category_names.get(row.category_id, "")
            if any(hint in category_name for hint in _ESSENTIAL_CATEGORY_HINTS):
                continue
        groups[(_normalize_merchant(row.counterparty), row.currency)].append(row)

    detected = 0
    updated = 0
    skipped = 0
    for (merchant_key, currency), rows in groups.items():
        if len(rows) < 3:
            skipped += 1
            continue
        abs_amounts = [abs(row.amount_minor) for row in rows]
        median_amount = statistics.median(abs_amounts)
        kept = [
            row
            for row in rows
            if abs(row.amount_minor) * 5 >= median_amount * 4
            and abs(row.amount_minor) * 5 <= median_amount * 6
        ]
        if len(kept) < 3:
            skipped += 1
            continue

        kept.sort(key=lambda row: (row.date, row.id))
        intervals = [
            (kept[index + 1].date - kept[index].date).days for index in range(len(kept) - 1)
        ]
        median_interval = round(statistics.median(intervals))
        cadence = _cadence_for(median_interval)
        if cadence is None:
            skipped += 1
            continue

        next_renewal = kept[-1].date + timedelta(days=median_interval)
        amount_minor = int(statistics.median([abs(row.amount_minor) for row in kept]))
        confidence = round(len(kept) * 100 / len(rows))
        merchant = _display_merchant(kept[0].counterparty or merchant_key)

        candidates = (
            await session.scalars(
                select(Subscription)
                .where(
                    Subscription.user_id == user_id,
                    Subscription.currency == currency,
                    Subscription.deleted_at.is_(None),
                )
                .order_by(Subscription.created_at.asc(), Subscription.id.asc())
            )
        ).all()
        existing = next(
            (row for row in candidates if _normalize_merchant(row.merchant) == merchant_key),
            None,
        )
        if existing is not None:
            if existing.status in _PROTECTED_STATUSES:
                skipped += 1
                continue
            await apply_mutation(
                session,
                user_id=user_id,
                entity_name="subscription",
                entity_id=existing.id,
                op="update",
                base_version=existing.version,
                payload={
                    "merchant": merchant,
                    "amount_minor": amount_minor,
                    "cadence": cadence,
                    "next_renewal": next_renewal,
                    "confidence": confidence,
                },
            )
            updated += 1
            continue
        await apply_mutation(
            session,
            user_id=user_id,
            entity_name="subscription",
            entity_id=uuid7(),
            op="create",
            base_version=0,
            payload={
                "merchant": merchant,
                "amount_minor": amount_minor,
                "currency": currency,
                "cadence": cadence,
                "next_renewal": next_renewal,
                "status": "detected",
                "confidence": confidence,
            },
        )
        detected += 1

    return SubscriptionDetectionSummary(detected=detected, updated=updated, skipped=skipped)
