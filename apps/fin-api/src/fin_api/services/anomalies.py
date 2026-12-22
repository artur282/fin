"""Deterministic anomaly detection: duplicates, unusual amounts and price changes."""

from __future__ import annotations

import statistics
from collections import defaultdict
from datetime import date, timedelta
from typing import Any
from uuid import UUID

from py_core.ai.pricing import estimate_cost_micros
from py_core.ai.types import Message, Role, Usage
from py_core.errors import AppError, ErrorCode
from pydantic import BaseModel, Field, ValidationError
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.config import Settings
from fin_api.models import Category, Subscription, Transaction, User
from fin_api.schemas import AnomalyOut
from fin_api.services import ai_gateway
from fin_api.services.ai_usage import enforce_cost_caps, record_usage
from fin_api.services.normalization import normalize_counterparty
from fin_api.services.periods import utc_today

_INSIGHT_SCHEMA: dict[str, Any] = {
    "type": "object",
    "additionalProperties": False,
    "required": ["summary"],
    "properties": {"summary": {"type": "string", "minLength": 1, "maxLength": 1200}},
}

_INSIGHT_SYSTEM = """You explain deterministic financial anomalies in plain language.
Use ONLY the provided anomaly list. Do not invent transactions, amounts or causes. Return
JSON only with a short summary."""


class _InsightPayload(BaseModel):
    summary: str = Field(min_length=1, max_length=1200)


def _format_minor(amount_minor: int, currency: str) -> str:
    return f"{abs(amount_minor) / 100:.2f} {currency}"


async def _detect_duplicates(session: AsyncSession, user_id: UUID, today: date) -> list[AnomalyOut]:
    window_start = today - timedelta(days=180)
    rows = list(
        await session.scalars(
            select(Transaction).where(
                Transaction.user_id == user_id,
                Transaction.deleted_at.is_(None),
                Transaction.transfer_id.is_(None),
                Transaction.date >= window_start,
            )
        )
    )
    groups: dict[tuple[Any, ...], list[Transaction]] = defaultdict(list)
    for row in rows:
        key_merchant = normalize_counterparty(row.counterparty)
        if not key_merchant:
            key_merchant = (row.description or "").casefold().strip()
        if not key_merchant:
            continue
        key = (row.date, row.amount_minor, row.currency, key_merchant)
        groups[key].append(row)
    anomalies: list[AnomalyOut] = []
    for (tx_date, amount_minor, currency, merchant), group in groups.items():
        if len(group) < 2:
            continue
        ordered = sorted(group, key=lambda row: (row.created_at, str(row.id)))
        anomalies.append(
            AnomalyOut(
                id=f"duplicate:{tx_date}:{amount_minor}:{currency}:{merchant}",
                type="duplicate",
                severity="warning",
                title="Possible duplicate transactions",
                detail=(
                    f"{len(ordered)} transactions on {tx_date.isoformat()} for "
                    f"{_format_minor(amount_minor, currency)} at "
                    f"{ordered[0].counterparty or 'unknown'}."
                ),
                transaction_ids=[row.id for row in ordered],
                amount_minor=amount_minor,
                currency=currency,
                date=tx_date,
            )
        )
    return anomalies


async def _detect_unusual_amounts(
    session: AsyncSession, user_id: UUID, today: date
) -> list[AnomalyOut]:
    history_start = today - timedelta(days=180)
    candidate_start = today - timedelta(days=30)
    rows = list(
        await session.scalars(
            select(Transaction).where(
                Transaction.user_id == user_id,
                Transaction.deleted_at.is_(None),
                Transaction.transfer_id.is_(None),
                Transaction.amount_minor < 0,
                Transaction.date >= history_start,
                Transaction.date <= today,
            )
        )
    )
    categories = {
        row.id: row.name
        for row in await session.scalars(select(Category).where(Category.user_id == user_id))
    }
    anomalies: list[AnomalyOut] = []
    for candidate in rows:
        if candidate.date < candidate_start:
            continue
        history = [
            abs(row.amount_minor)
            for row in rows
            if row.id != candidate.id
            and row.category_id == candidate.category_id
            and row.currency == candidate.currency
            and row.date < candidate.date
        ]
        if len(history) < 5:
            continue
        median = statistics.median(history)
        if median <= 0:
            continue
        amount = abs(candidate.amount_minor)
        if amount <= median * 3 or amount - median < 2000:
            continue
        category_name = categories.get(candidate.category_id) if candidate.category_id else None
        ratio = amount / median
        anomalies.append(
            AnomalyOut(
                id=f"unusual_amount:{candidate.id}",
                type="unusual_amount",
                severity="warning",
                title="Unusual spending amount",
                detail=(
                    f"Spend of {_format_minor(amount, candidate.currency)} at "
                    f"{candidate.counterparty or 'unknown'} is {ratio:.1f}x the recent median of "
                    f"{_format_minor(int(median), candidate.currency)} for "
                    f"{category_name or 'this category'}."
                ),
                transaction_ids=[candidate.id],
                amount_minor=candidate.amount_minor,
                currency=candidate.currency,
                date=candidate.date,
            )
        )
    return anomalies


async def _detect_subscription_price_changes(
    session: AsyncSession, user_id: UUID
) -> list[AnomalyOut]:
    subscriptions = list(
        await session.scalars(
            select(Subscription).where(
                Subscription.user_id == user_id,
                Subscription.deleted_at.is_(None),
                Subscription.status.in_(("detected", "confirmed")),
            )
        )
    )
    anomalies: list[AnomalyOut] = []
    for subscription in subscriptions:
        pattern = normalize_counterparty(subscription.merchant)
        if not pattern:
            continue
        recent = list(
            await session.scalars(
                select(Transaction)
                .where(
                    Transaction.user_id == user_id,
                    Transaction.deleted_at.is_(None),
                    Transaction.transfer_id.is_(None),
                    Transaction.currency == subscription.currency,
                    Transaction.amount_minor < 0,
                )
                .order_by(Transaction.date.desc(), Transaction.id.desc())
                .limit(100)
            )
        )
        matching = [
            row
            for row in recent
            if pattern in normalize_counterparty(row.counterparty)
            or pattern in normalize_counterparty(row.description)
        ]
        if not matching:
            continue
        latest = matching[0]
        charged = abs(latest.amount_minor)
        difference = abs(charged - subscription.amount_minor)
        tolerance = max(1, round(subscription.amount_minor * 0.01))
        if difference < tolerance:
            continue
        anomalies.append(
            AnomalyOut(
                id=f"subscription_price_change:{subscription.id}:{latest.id}",
                type="subscription_price_change",
                severity="warning",
                title="Subscription price changed",
                detail=(
                    f"{subscription.merchant} was "
                    f"{_format_minor(subscription.amount_minor, subscription.currency)}"
                    f" and the latest charge on {latest.date.isoformat()} is "
                    f"{_format_minor(charged, subscription.currency)}."
                ),
                transaction_ids=[latest.id],
                subscription_id=subscription.id,
                amount_minor=latest.amount_minor,
                currency=latest.currency,
                date=latest.date,
            )
        )
    return anomalies


async def detect_anomalies(
    session: AsyncSession, user_id: UUID, *, today: date | None = None
) -> list[AnomalyOut]:
    """Run every deterministic anomaly detector and return a bounded sorted list."""

    current = today or utc_today()
    anomalies = [
        *await _detect_duplicates(session, user_id, current),
        *await _detect_unusual_amounts(session, user_id, current),
        *await _detect_subscription_price_changes(session, user_id),
    ]
    anomalies.sort(
        key=lambda item: (item.severity == "warning", item.date or date.min),
        reverse=True,
    )
    return anomalies[:50]


def deterministic_summary(anomalies: list[AnomalyOut]) -> str:
    if not anomalies:
        return "No anomalies detected."
    counts: dict[str, int] = {}
    for anomaly in anomalies:
        counts[anomaly.type] = counts.get(anomaly.type, 0) + 1

    def plural(count: int, singular: str, plural_form: str) -> str:
        return f"{count} {singular if count == 1 else plural_form}"

    parts = []
    if counts.get("duplicate"):
        parts.append(
            plural(counts["duplicate"], "possible duplicate group", "possible duplicate groups")
        )
    if counts.get("unusual_amount"):
        parts.append(plural(counts["unusual_amount"], "unusual expense", "unusual expenses"))
    if counts.get("subscription_price_change"):
        parts.append(
            plural(
                counts["subscription_price_change"],
                "subscription price change",
                "subscription price changes",
            )
        )
    return f"{plural(len(anomalies), 'anomaly', 'anomalies')} detected: {', '.join(parts)}."


async def explain_anomalies(
    session: AsyncSession,
    settings: Settings,
    user: User,
    anomalies: list[AnomalyOut],
) -> str | None:
    if not anomalies:
        return None
    provider = await ai_gateway._first_enabled(session, user.id)
    if provider is None:
        return None
    messages = [
        Message(role=Role.SYSTEM, content=_INSIGHT_SYSTEM),
        Message(
            role=Role.USER,
            content="\n".join(
                [f"- {item.type}: {item.title}. {item.detail}" for item in anomalies]
            ),
        ),
    ]
    pricing = ai_gateway._model_pricing(settings, provider.provider, provider.model)
    try:
        if provider.provider == "mock":
            await enforce_cost_caps(
                session,
                settings,
                user_id=user.id,
                provider=provider.provider,
                pricing=pricing,
                messages=messages,
                max_tokens=400,
            )
            record_usage(
                session,
                user_id=user.id,
                row=provider,
                kind="insight",
                usage=Usage(),
                cost_micros=0,
            )
            return "(mock) " + deterministic_summary(anomalies)
        await enforce_cost_caps(
            session,
            settings,
            user_id=user.id,
            provider=provider.provider,
            pricing=pricing,
            messages=messages,
            max_tokens=400,
        )
        chat = await ai_gateway._call_provider(
            settings,
            provider,
            messages,
            model=provider.model,
            response_schema=_INSIGHT_SCHEMA,
            max_tokens=400,
        )
        payload = _InsightPayload.model_validate_json(chat.text)
        record_usage(
            session,
            user_id=user.id,
            row=provider,
            kind="insight",
            usage=chat.usage,
            cost_micros=estimate_cost_micros(pricing, chat.usage),
        )
        return payload.summary
    except (AppError, ValidationError) as exc:
        if isinstance(exc, AppError) and exc.code == ErrorCode.COST_CAP_EXCEEDED:
            raise
        provider.last_error = str(getattr(exc, "message", exc))[:255]
        return None
