"""Persistent AI usage ledger and pre-call cost-cap enforcement (UTC days)."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta
from typing import Literal
from uuid import UUID

from py_core.ai.pricing import ModelPricing, estimate_request_cost_micros
from py_core.ai.types import Message, Usage
from py_core.errors import AppError, ErrorCode
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.config import Settings
from fin_api.models import AIProvider, AIUsage

UsageKind = Literal["ask", "categorize", "probe", "ocr", "summary", "insight", "import_mapping"]


def utc_day_bounds(now: datetime | None = None) -> tuple[datetime, datetime]:
    """Return [start, end) for the current UTC day."""

    current = (now or datetime.now(UTC)).astimezone(UTC)
    start = current.replace(hour=0, minute=0, second=0, microsecond=0)
    return start, start + timedelta(days=1)


async def daily_spend_micros(
    session: AsyncSession,
    user_id: UUID,
    *,
    now: datetime | None = None,
) -> int:
    start, end = utc_day_bounds(now)
    total = await session.scalar(
        select(func.coalesce(func.sum(AIUsage.cost_micros), 0)).where(
            AIUsage.user_id == user_id,
            AIUsage.created_at >= start,
            AIUsage.created_at < end,
        )
    )
    return int(total or 0)


async def enforce_cost_caps(
    session: AsyncSession,
    settings: Settings,
    *,
    user_id: UUID,
    provider: str,
    pricing: ModelPricing,
    messages: list[Message],
    max_tokens: int,
) -> None:
    """Reject over-cap requests before any decrypt or provider HTTP call."""

    estimated = estimate_request_cost_micros(pricing, messages, max_tokens)
    request_cap = settings.ai_max_cost_micros_per_request
    if request_cap > 0 and estimated > request_cap:
        raise AppError(
            ErrorCode.COST_CAP_EXCEEDED,
            "the request exceeds the per-request AI cost cap",
            details={
                "scope": "request",
                "provider": provider,
                "limit_micros": request_cap,
                "estimated_micros": estimated,
            },
        )
    daily_cap = settings.ai_daily_cost_cap_micros
    if daily_cap > 0:
        spent = await daily_spend_micros(session, user_id)
        if spent + estimated > daily_cap:
            raise AppError(
                ErrorCode.COST_CAP_EXCEEDED,
                "the daily AI cost cap is reached",
                details={
                    "scope": "daily",
                    "provider": provider,
                    "limit_micros": daily_cap,
                    "spent_micros": spent,
                    "estimated_micros": estimated,
                },
            )


def record_usage(
    session: AsyncSession,
    *,
    user_id: UUID,
    row: AIProvider,
    kind: UsageKind,
    usage: Usage,
    cost_micros: int,
) -> AIUsage:
    """Append one ledger row in the caller's transaction."""

    entry = AIUsage(
        user_id=user_id,
        provider_id=row.id,
        provider=row.provider,
        kind=kind,
        input_tokens=usage.input_tokens,
        output_tokens=usage.output_tokens,
        total_tokens=usage.total_tokens,
        cost_micros=cost_micros,
        created_at=datetime.now(UTC),
    )
    session.add(entry)
    return entry
