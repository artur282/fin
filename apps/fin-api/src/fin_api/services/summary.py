"""Monthly narrative summary: deterministic key points plus optional AI narrative."""

from __future__ import annotations

import json
from datetime import date
from typing import Any
from uuid import UUID

from py_core.ai.pricing import estimate_cost_micros
from py_core.ai.types import Message, Role, Usage
from py_core.errors import AppError, ErrorCode
from pydantic import BaseModel, Field, ValidationError
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.config import Settings
from fin_api.models import AIProvider, User
from fin_api.schemas import AISummaryResponse, AIUsageOut
from fin_api.services import ai_gateway
from fin_api.services.ai_usage import enforce_cost_caps, record_usage
from fin_api.services.periods import add_months, utc_today
from fin_api.services.reports import monthly_report, resolve_currency

_SUMMARY_SCHEMA: dict[str, Any] = {
    "type": "object",
    "additionalProperties": False,
    "required": ["narrative"],
    "properties": {"narrative": {"type": "string", "minLength": 1, "maxLength": 1200}},
}

_SUMMARY_SYSTEM = """You write a short monthly personal-finance summary from the provided
deterministic report facts. Use ONLY those facts; never invent amounts, categories or causes.
Write 2 to 4 plain sentences in English. Do not give tax, legal or investment advice. Return
JSON only."""


class _SummaryPayload(BaseModel):
    narrative: str = Field(min_length=1, max_length=1200)


def _money(amount_minor: int, currency: str) -> str:
    sign = "-" if amount_minor < 0 else ""
    units, cents = divmod(abs(amount_minor), 100)
    return f"{sign}{units}.{cents:02d} {currency}"


def _percent_change(current: int, previous: int) -> str | None:
    if previous <= 0:
        return None
    change = (current - previous) * 100 / previous
    direction = "up" if change >= 0 else "down"
    return f"{direction} {abs(change):.1f}%"


async def deterministic_summary(
    session: AsyncSession,
    user: User,
    month: date,
    currency: str,
) -> tuple[list[str], dict[str, Any]]:
    report = await monthly_report(session, user.id, month, currency)
    previous = await monthly_report(session, user.id, add_months(month, -1), currency)
    key_points: list[str] = [
        (
            f"Income was {_money(report.income_minor, report.currency)}, expenses were "
            f"{_money(report.expenses_minor, report.currency)} and net was "
            f"{_money(report.net_minor, report.currency)}."
        )
    ]
    if report.top_categories:
        top = report.top_categories[0]
        key_points.append(
            f"Largest expense category: {top.name} at {_money(top.amount_minor, report.currency)}."
        )
    change = _percent_change(report.expenses_minor, previous.expenses_minor)
    if change is not None:
        key_points.append(
            f"Expenses are {change} versus the previous month "
            f"({_money(previous.expenses_minor, report.currency)})."
        )
    if report.budget_variance:
        over = [item for item in report.budget_variance if item.alert == "over"]
        warning = [item for item in report.budget_variance if item.alert == "warning"]
        if over or warning:
            parts = []
            if over:
                parts.append(
                    "over budget: "
                    + ", ".join(item.category_name or "all expenses" for item in over)
                )
            if warning:
                parts.append(
                    "near limit: "
                    + ", ".join(item.category_name or "all expenses" for item in warning)
                )
            key_points.append("Budgets need attention (" + "; ".join(parts) + ").")
        else:
            key_points.append("All covering budgets are on track.")
    if report.subscriptions.count > 0:
        key_points.append(
            f"{report.subscriptions.count} active subscriptions cost "
            f"{_money(report.subscriptions.monthly_minor, report.currency)} per month."
        )
    if report.excluded_transactions > 0:
        key_points.append(
            f"{report.excluded_transactions} transactions were excluded because no FX rate "
            "was available."
        )
    facts: dict[str, Any] = {
        "month": report.month,
        "currency": report.currency,
        "income_minor": report.income_minor,
        "expenses_minor": report.expenses_minor,
        "net_minor": report.net_minor,
        "top_categories": [
            {"name": item.name, "amount_minor": item.amount_minor} for item in report.top_categories
        ],
        "top_counterparties": [
            {"counterparty": item.counterparty, "amount_minor": item.amount_minor}
            for item in report.top_counterparties
        ],
        "subscriptions": {
            "count": report.subscriptions.count,
            "monthly_minor": report.subscriptions.monthly_minor,
        },
        "budget_alerts": [
            {
                "category": item.category_name,
                "alert": item.alert,
                "percent": item.percent,
                "remaining_minor": item.remaining_minor,
            }
            for item in report.budget_variance
        ],
        "previous_month_expenses_minor": previous.expenses_minor,
        "excluded_transactions": report.excluded_transactions,
        "key_points": key_points,
    }
    return key_points, facts


async def monthly_summary(
    session: AsyncSession,
    settings: Settings,
    user: User,
    *,
    month: date | None = None,
    currency: str | None = None,
    provider_id: UUID | None = None,
    model: str | None = None,
) -> AISummaryResponse:
    target_month = month or utc_today().replace(day=1)
    resolved_currency = resolve_currency(currency, user.base_currency)
    month_label = target_month.strftime("%Y-%m")
    key_points, facts = await deterministic_summary(session, user, target_month, resolved_currency)
    deterministic_text = " ".join(key_points) if key_points else "No activity recorded this month."
    provider: AIProvider | None
    if provider_id is not None:
        provider = await ai_gateway._load_provider(session, user.id, provider_id)
    else:
        provider = await ai_gateway._first_enabled(session, user.id)
    if provider is None:
        return AISummaryResponse(
            month=month_label,
            currency=resolved_currency,
            narrative=deterministic_text,
            key_points=key_points,
            generated_by="deterministic",
        )
    messages = [
        Message(role=Role.SYSTEM, content=_SUMMARY_SYSTEM),
        Message(
            role=Role.USER,
            content=json.dumps(facts, ensure_ascii=False),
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
                max_tokens=ai_gateway._SUMMARY_MAX_TOKENS,
            )
            usage = Usage()
            record_usage(
                session,
                user_id=user.id,
                row=provider,
                kind="summary",
                usage=usage,
                cost_micros=0,
            )
            return AISummaryResponse(
                month=month_label,
                currency=resolved_currency,
                narrative="(mock) " + deterministic_text,
                key_points=key_points,
                generated_by="ai",
                provider=provider.provider,
                model=provider.model,
                usage=AIUsageOut(**usage.model_dump(), estimated_cost_micros=0),
            )
        await enforce_cost_caps(
            session,
            settings,
            user_id=user.id,
            provider=provider.provider,
            pricing=pricing,
            messages=messages,
            max_tokens=ai_gateway._SUMMARY_MAX_TOKENS,
        )
        chat = await ai_gateway._call_provider(
            settings,
            provider,
            messages,
            model=model or provider.model,
            response_schema=_SUMMARY_SCHEMA,
            max_tokens=ai_gateway._SUMMARY_MAX_TOKENS,
        )
        parsed = _SummaryPayload.model_validate_json(chat.text)
        cost = estimate_cost_micros(pricing, chat.usage)
        record_usage(
            session,
            user_id=user.id,
            row=provider,
            kind="summary",
            usage=chat.usage,
            cost_micros=cost,
        )
    except AppError as exc:
        if exc.code == ErrorCode.COST_CAP_EXCEEDED:
            raise
        provider.last_error = exc.message[:255]
        return AISummaryResponse(
            month=month_label,
            currency=resolved_currency,
            narrative=deterministic_text,
            key_points=key_points,
            generated_by="deterministic",
        )
    except ValidationError:
        return AISummaryResponse(
            month=month_label,
            currency=resolved_currency,
            narrative=deterministic_text,
            key_points=key_points,
            generated_by="deterministic",
        )
    return AISummaryResponse(
        month=month_label,
        currency=resolved_currency,
        narrative=parsed.narrative,
        key_points=key_points,
        generated_by="ai",
        provider=chat.provider,
        model=chat.model,
        usage=AIUsageOut(**chat.usage.model_dump(), estimated_cost_micros=cost),
    )
