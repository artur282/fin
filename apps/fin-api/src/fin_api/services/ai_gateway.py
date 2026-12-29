"""AI gateway: constrained context, provider calls, citations and categorization."""

from __future__ import annotations

import json
from datetime import UTC, date, datetime
from typing import Any, Literal
from uuid import UUID, uuid4

import httpx
from py_core.ai.adapters.anthropic import AnthropicProvider
from py_core.ai.adapters.gemini import GeminiProvider
from py_core.ai.adapters.mock import MockProvider
from py_core.ai.adapters.openai_compatible import OpenAICompatibleProvider
from py_core.ai.pricing import ModelPricing, estimate_cost_micros, resolve_model_pricing
from py_core.ai.provider import Provider
from py_core.ai.types import ChatRequest, ChatResponse, Message, Role, Usage
from py_core.config import ProviderConfig, ProviderType, builtin_providers
from py_core.errors import AppError, ErrorCode
from pydantic import BaseModel, ConfigDict, Field, ValidationError
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.config import Settings
from fin_api.crypto import decrypt_secret, master_key_bytes
from fin_api.entities import transaction_payload
from fin_api.models import (
    Account,
    AIProvider,
    Category,
    CategoryRule,
    FxRate,
    Goal,
    Investment,
    PlannedEvent,
    PlanningSettings,
    Reminder,
    Subscription,
    Transaction,
    User,
)
from fin_api.mutations import apply_mutation
from fin_api.schemas import (
    AIAskAttachment,
    AIAskHistoryMessage,
    AIAskResponse,
    AICategorizeBulkResponse,
    AICategorizeResponse,
    AICategorizeSource,
    AICitationOut,
    AIProposedActionOut,
    AIUsageOut,
    TransactionOut,
    normalize_currency,
)
from fin_api.services.ai_usage import enforce_cost_caps, record_usage
from fin_api.services.amount_format import format_minor
from fin_api.services.balances import account_balance
from fin_api.services.budgets import budget_status
from fin_api.services.normalization import normalize_counterparty
from fin_api.services.periods import parse_month, utc_today
from fin_api.services.planning import goal_progress
from fin_api.services.reports import forecast, monthly_report

_ANSWER_SCHEMA: dict[str, Any] = {
    "type": "object",
    "additionalProperties": False,
    "required": ["answer", "insufficient_data", "citations"],
    "properties": {
        "answer": {"type": "string", "minLength": 1, "maxLength": 4000},
        "insufficient_data": {"type": "boolean"},
        "citations": {
            "type": "object",
            "additionalProperties": False,
            "required": ["transaction_ids", "aggregate_ids"],
            "properties": {
                "transaction_ids": {"type": "array", "items": {"type": "string"}},
                "aggregate_ids": {"type": "array", "items": {"type": "string"}},
            },
        },
    },
}

_CATEGORIZE_SCHEMA: dict[str, Any] = {
    "type": "object",
    "additionalProperties": False,
    "required": ["category_id", "confidence"],
    "properties": {
        "category_id": {"type": ["string", "null"]},
        "confidence": {"type": "integer", "minimum": 0, "maximum": 100},
    },
}

_ASK_SYSTEM = """You are the Fin financial assistant. Use ONLY the JSON data provided (the
whole app context: accounts, categories, transactions, month report, budgets, goals,
subscriptions, planned_events, investments, reminders, planning allocation, forecast, fx_rates
and aggregates), the attachment facts and the results of read-only tools. Never invent
transactions, amounts, categories or dates. Answer in the user's preferred_language from the
data (en or es) when present; otherwise answer in the same language as the question. Cite
every factual claim about existing data with transaction_ids from provided or tool-returned
transactions and/or aggregate_ids from the provided aggregates or tool results. You may
request read-only tools by returning tool_calls with a name and arguments object; available
tools are recent_transactions, category_totals, budget_status, list_subscriptions and
forecast.

You can help the user record or set up money by returning proposed_actions drafts. You never
execute writes yourself; the user confirms each draft in the app. Return proposed_actions
when the user asks to register, create, add or record an expense or income transaction, a
recurring monthly/planned income or expense, a subscription, a goal, a budget, a new account
(including a new currency) or a new category. Use only account_id, category_id and other id
values present in the provided data (accounts, categories and goals); never invent ids.
Currencies are NOT a fixed list: any 3-10 letter/digit code is valid (for example USD, EUR,
USDC, USDT, BTC, VES). Never tell the user that a currency does not exist. When the user wants
to register savings, a balance or movement in a currency without a matching active account,
propose kind create_account with a clear name, the currency code, an account_type
(checking|savings|cash|credit_card|loan|other) and, when they give an opening amount, use
amount_minor as that positive opening balance with direction "income" (omit the amount and
use amount_minor 0 to create an empty account). If they also need a new spending/income
category, propose kind create_category with name, direction income|expense and optionally
bucket needs|wants|savings. Propose create_account before a follow-up transaction draft for
that account; do not reference an account_id that does not exist yet. Transaction actions
require an account_id whose currency matches the action currency and a date (YYYY-MM-DD); use
as_of for "today" or "hoy". direction is "income" for money received (salary, received bank
transfers, refunds) and "expense" for money spent (purchases, invoices, money sent).
amount_minor is always the positive magnitude; direction carries the sign. For recurring
events use kind create_planned_event, a short name, date as the first occurrence, and
recurrence none|weekly|monthly|quarterly|yearly. For a subscription use kind
create_subscription (recurring expense or income) with name or counterparty, direction
income|expense, a positive amount_minor, currency, recurrence as the cadence
weekly|monthly|quarterly|yearly, and date as the next renewal date. For a goal use kind
create_goal with name, a positive target amount in amount_minor, currency, date as the target
date, and optionally an account_id whose currency matches the goal currency. For a budget use
kind create_budget with a positive amount_minor, currency, period week|month|quarter|year in
the period field, and optionally a category_id of an expense category. If an attachment fact
has direction "income", propose an income action; if "expense", propose an expense action.
Use amount_formatted (major units) in prose; never convert amount_minor yourself. If required
values are missing or the request is ambiguous, ask the user instead of proposing an invalid
action. Whenever your answer says you prepared, created, scheduled or proposed a draft
("borrador", "draft", "ready"), that draft MUST be present in proposed_actions; never claim a
draft exists without returning it in the array. If the data does not answer a question and no
action is proposed, set insufficient_data to true and explain what is missing. Do not give
tax, legal or investment advice. Return JSON only."""

_CATEGORIZE_SYSTEM = """You suggest one expense category for a transaction. Choose only from the
provided categories. Return JSON only. If none fits, return category_id null and confidence 0."""


class _AnswerCitations(BaseModel):
    transaction_ids: list[str] = Field(default_factory=list)
    aggregate_ids: list[str] = Field(default_factory=list)


class _AnswerPayload(BaseModel):
    answer: str = Field(min_length=1, max_length=4000)
    insufficient_data: bool = False
    citations: _AnswerCitations = Field(default_factory=_AnswerCitations)


class _CategorizePayload(BaseModel):
    category_id: str | None = None
    confidence: int = Field(default=0, ge=0, le=100)


def _adapter(config: ProviderConfig, secret: str, client: httpx.AsyncClient) -> Provider:
    if config.type == ProviderType.ANTHROPIC:
        return AnthropicProvider(config, secret, client=client)
    if config.type == ProviderType.GEMINI:
        return GeminiProvider(config, secret, client=client)
    return OpenAICompatibleProvider(config, secret, client=client)


def _model_pricing(settings: Settings, provider: str, model: str) -> ModelPricing:
    overrides = settings.ai_pricing or None
    return resolve_model_pricing(provider, model, overrides=overrides)


def _provider_config(row: AIProvider) -> ProviderConfig:
    catalog = builtin_providers()
    base = catalog.get(row.provider)
    provider_type = base.type if base is not None else ProviderType.OPENAI_COMPATIBLE
    base_url = row.base_url or (base.base_url if base is not None else "https://api.openai.com/v1")
    capabilities = list(base.capabilities) if base is not None else ["chat"]
    extra_headers: dict[str, str] = {}
    if row.provider == "opencode":
        # The OpenCode Go gateway routes requests by session header.
        extra_headers["x-opencode-session"] = str(uuid4())
    return ProviderConfig(
        id=row.provider,
        type=provider_type,
        base_url=base_url,
        api_key_env=None,
        models=[row.model],
        capabilities=capabilities,
        default_model=row.model,
        extra_headers=extra_headers,
    )


async def _load_provider(
    session: AsyncSession, user_id: UUID, provider_id: UUID | None
) -> AIProvider:
    if provider_id is not None:
        row = await session.get(AIProvider, provider_id)
        if row is None or row.user_id != user_id:
            raise AppError(
                ErrorCode.NOT_FOUND,
                "AI provider not found",
                details={"provider_id": str(provider_id)},
            )
    else:
        row = await session.scalar(
            select(AIProvider)
            .where(AIProvider.user_id == user_id, AIProvider.enabled.is_(True))
            .order_by(AIProvider.created_at.asc(), AIProvider.id.asc())
            .limit(1)
        )
    if row is None:
        raise AppError(
            ErrorCode.AI_UNAVAILABLE,
            "no AI provider is configured",
            details={"hint": "Add a provider in Settings > AI."},
        )
    if not row.enabled:
        raise AppError(
            ErrorCode.AI_UNAVAILABLE,
            "the selected AI provider is disabled",
            details={"provider": row.provider},
        )
    return row


def _safe_provider_error(exc: AppError, provider: str) -> AppError:
    """Keep the typed code but never echo a provider response body.

    Provider 4xx bodies can quote the submitted key, so only the provider id
    and HTTP status may leave the gateway.
    """

    details: dict[str, Any] = {"provider": provider}
    status = exc.details.get("status")
    if isinstance(status, int):
        details["status"] = status
    return AppError(exc.code, exc.message, details=details, request_id=exc.request_id)


async def _call_provider(
    settings: Settings,
    row: AIProvider,
    messages: list[Message],
    *,
    model: str | None,
    response_schema: dict[str, Any],
    max_tokens: int,
) -> ChatResponse:
    request = ChatRequest(
        model=model or row.model,
        messages=messages,
        temperature=0.2,
        max_tokens=max_tokens,
        response_schema=response_schema,
    )
    if row.provider == "mock":
        try:
            return await MockProvider().chat(request)
        except AppError as exc:
            raise _safe_provider_error(exc, row.provider) from exc
    key = master_key_bytes(settings)
    if key is None:
        raise AppError(
            ErrorCode.AI_UNAVAILABLE,
            "FIN_MASTER_KEY is not configured; AI providers cannot be used",
            details={"env": "FIN_MASTER_KEY"},
        )
    if row.secret is None:
        raise AppError(
            ErrorCode.MISSING_API_KEY,
            "the provider has no API key",
            details={"provider": row.provider},
        )
    secret = decrypt_secret(key, row.secret, f"{row.user_id}|{row.provider}")
    config = _provider_config(row)
    async with httpx.AsyncClient(timeout=config.timeout_ms / 1000) as client:
        adapter = _adapter(config, secret, client)
        try:
            return await adapter.chat(request)
        except AppError as exc:
            raise _safe_provider_error(exc, row.provider) from exc
        except httpx.RequestError as exc:
            raise AppError(
                ErrorCode.NETWORK_ERROR,
                "the AI provider is unreachable",
                details={"provider": row.provider},
            ) from exc


async def build_context(
    session: AsyncSession, user: User
) -> tuple[dict[str, Any], dict[str, dict[str, Any]], list[Transaction]]:
    """Build a bounded, real-data context. No SQL is ever delegated to a model."""

    today = utc_today()
    month = today.replace(day=1)
    accounts = list(
        await session.scalars(
            select(Account)
            .where(Account.user_id == user.id, Account.deleted_at.is_(None))
            .order_by(Account.created_at.asc(), Account.id.asc())
        )
    )
    aggregates: dict[str, dict[str, Any]] = {}
    account_rows: list[dict[str, Any]] = []
    for account in accounts:
        balance = await account_balance(session, user.id, account)
        account_rows.append(
            {
                "account_id": str(account.id),
                "name": account.name,
                "currency": account.currency,
                "balance_minor": balance,
                "balance_formatted": format_minor(balance, account.currency),
            }
        )
        aggregates[f"account.{account.id}.balance"] = {
            "label": f"{account.name} balance",
            "amount_minor": balance,
            "currency": account.currency,
        }

    report = await monthly_report(session, user.id, month, user.base_currency)
    aggregates["month.income"] = {
        "label": "Income this month",
        "amount_minor": report.income_minor,
        "currency": report.currency,
    }
    aggregates["month.expenses"] = {
        "label": "Expenses this month",
        "amount_minor": report.expenses_minor,
        "currency": report.currency,
    }
    aggregates["month.net"] = {
        "label": "Net cashflow this month",
        "amount_minor": report.net_minor,
        "currency": report.currency,
    }

    month_payload = report.model_dump(mode="json")
    month_payload["income_formatted"] = format_minor(report.income_minor, report.currency)
    month_payload["expenses_formatted"] = format_minor(report.expenses_minor, report.currency)
    month_payload["net_formatted"] = format_minor(report.net_minor, report.currency)

    budgets = await budget_status(session, user.id, month)
    budget_rows = [item.model_dump(mode="json") for item in budgets]
    for row in budget_rows:
        row["amount_formatted"] = format_minor(row["amount_minor"], row["currency"])
        row["spent_formatted"] = format_minor(row["spent_minor"], row["currency"])
        row["remaining_formatted"] = format_minor(row["remaining_minor"], row["currency"])
    for item in budgets:
        aggregates[f"budget.{item.budget_id}.spent"] = {
            "label": f"Spent in budget {item.category_name or 'all expenses'}",
            "amount_minor": item.spent_minor,
            "currency": item.currency,
        }
        aggregates[f"budget.{item.budget_id}.amount"] = {
            "label": f"Limit of budget {item.category_name or 'all expenses'}",
            "amount_minor": item.amount_minor,
            "currency": item.currency,
        }

    goals = list(
        await session.scalars(
            select(Goal)
            .where(Goal.user_id == user.id, Goal.deleted_at.is_(None))
            .order_by(Goal.created_at.asc(), Goal.id.asc())
        )
    )
    goal_rows: list[dict[str, Any]] = []
    for goal in goals:
        progress = await goal_progress(session, user.id, goal)
        goal_rows.append(
            {
                "goal_id": str(goal.id),
                "name": goal.name,
                "target_minor": goal.target_minor,
                "target_formatted": format_minor(goal.target_minor, goal.currency),
                "currency": goal.currency,
                "target_date": goal.target_date.isoformat(),
                "priority": goal.priority,
                "progress_minor": progress,
                "progress_formatted": format_minor(progress, goal.currency),
            }
        )
        aggregates[f"goal.{goal.id}.progress"] = {
            "label": f"Goal progress: {goal.name}",
            "amount_minor": progress,
            "currency": goal.currency,
        }
        aggregates[f"goal.{goal.id}.target"] = {
            "label": f"Goal target: {goal.name}",
            "amount_minor": goal.target_minor,
            "currency": goal.currency,
        }

    forecast_data = await forecast(session, user.id, 6, user.base_currency)
    forecast_payload = forecast_data.model_dump(mode="json")
    for month_item in forecast_payload["months"]:
        month_item["expected_income_formatted"] = format_minor(
            month_item["expected_income_minor"], forecast_data.currency
        )
        month_item["expected_expenses_formatted"] = format_minor(
            month_item["expected_expenses_minor"], forecast_data.currency
        )
        month_item["expected_net_formatted"] = format_minor(
            month_item["expected_net_minor"], forecast_data.currency
        )
    for month_item in forecast_data.months:
        aggregates[f"forecast.{month_item.month}.net"] = {
            "label": f"Forecast net for {month_item.month}",
            "amount_minor": month_item.expected_net_minor,
            "currency": forecast_data.currency,
        }

    subscriptions = list(
        await session.scalars(
            select(Subscription)
            .where(
                Subscription.user_id == user.id,
                Subscription.deleted_at.is_(None),
                Subscription.status.in_(("detected", "confirmed")),
            )
            .order_by(Subscription.next_renewal.asc(), Subscription.id.asc())
        )
    )
    subscription_rows = [
        {
            "subscription_id": str(item.id),
            "merchant": item.merchant,
            "amount_minor": item.amount_minor,
            "amount_formatted": format_minor(item.amount_minor, item.currency),
            "currency": item.currency,
            "cadence": item.cadence,
            "next_renewal": item.next_renewal.isoformat(),
            "status": item.status,
            "direction": item.direction,
        }
        for item in subscriptions
    ]

    recent = list(
        await session.scalars(
            select(Transaction)
            .where(
                Transaction.user_id == user.id,
                Transaction.deleted_at.is_(None),
                Transaction.transfer_id.is_(None),
            )
            .order_by(Transaction.date.desc(), Transaction.id.desc())
            .limit(20)
        )
    )
    transaction_rows = [
        {
            "transaction_id": str(item.id),
            "date": item.date.isoformat(),
            "amount_minor": item.amount_minor,
            "amount_formatted": format_minor(item.amount_minor, item.currency),
            "currency": item.currency,
            "counterparty": item.counterparty,
            "description": item.description,
            "category_id": str(item.category_id) if item.category_id else None,
        }
        for item in recent
    ]

    categories = list(
        await session.scalars(
            select(Category)
            .where(Category.user_id == user.id, Category.deleted_at.is_(None))
            .order_by(Category.name.asc(), Category.id.asc())
            .limit(200)
        )
    )
    category_rows = [
        {
            "category_id": str(item.id),
            "name": item.name,
            "kind": item.kind,
            "bucket": item.bucket,
        }
        for item in categories
    ]
    planned_events = list(
        await session.scalars(
            select(PlannedEvent)
            .where(
                PlannedEvent.user_id == user.id,
                PlannedEvent.status.in_(("planned", "pending")),
            )
            .order_by(PlannedEvent.date.asc(), PlannedEvent.id.asc())
            .limit(20)
        )
    )
    planned_event_rows = [
        {
            "planned_event_id": str(item.id),
            "name": item.name,
            "date": item.date.isoformat(),
            "direction": item.direction,
            "amount_minor": item.amount_minor,
            "amount_formatted": format_minor(item.amount_minor, item.currency),
            "currency": item.currency,
            "recurrence": item.recurrence,
            "scenario": item.scenario,
            "status": item.status,
            "account_id": str(item.account_id) if item.account_id else None,
            "category_id": str(item.category_id) if item.category_id else None,
            "counterparty": item.counterparty,
            "notes": item.notes,
        }
        for item in planned_events
    ]

    investments = list(
        await session.scalars(
            select(Investment)
            .where(Investment.user_id == user.id)
            .order_by(Investment.created_at.asc(), Investment.id.asc())
            .limit(20)
        )
    )
    investment_rows = [
        {
            "investment_id": str(item.id),
            "name": item.name,
            "symbol": item.symbol,
            "asset_class": item.asset_class,
            "invested_minor": item.invested_minor,
            "invested_formatted": format_minor(item.invested_minor, item.currency),
            "current_value_minor": item.current_value_minor,
            "current_value_formatted": format_minor(item.current_value_minor, item.currency),
            "currency": item.currency,
            "notes": item.notes,
        }
        for item in investments
    ]

    reminders = list(
        await session.scalars(
            select(Reminder)
            .where(Reminder.user_id == user.id, Reminder.completed_at.is_(None))
            .order_by(Reminder.due_date.asc(), Reminder.id.asc())
            .limit(20)
        )
    )
    reminder_rows = [
        {
            "reminder_id": str(item.id),
            "title": item.title,
            "due_date": item.due_date.isoformat(),
            "cadence": item.cadence,
            "notes": item.notes,
        }
        for item in reminders
    ]

    fx_rates = list(
        await session.scalars(
            select(FxRate)
            .where(FxRate.user_id == user.id, FxRate.deleted_at.is_(None))
            .order_by(FxRate.rate_date.desc(), FxRate.id.desc())
            .limit(20)
        )
    )
    fx_rows = [
        {
            "from_currency": item.from_currency,
            "to_currency": item.to_currency,
            "rate_date": item.rate_date.isoformat(),
            "rate_micros": item.rate_micros,
            "source": item.source,
        }
        for item in fx_rates
    ]

    planning = await session.get(PlanningSettings, user.id)
    planning_payload: dict[str, Any] | None = None
    if planning is not None:
        expected = planning.expected_monthly_income_minor
        planning_payload = {
            "needs_pct": planning.needs_pct,
            "wants_pct": planning.wants_pct,
            "savings_pct": planning.savings_pct,
            "expected_monthly_income_minor": expected,
            "expected_monthly_income_formatted": (
                format_minor(expected, user.base_currency) if expected is not None else None
            ),
        }

    for entry in aggregates.values():
        entry["amount_formatted"] = format_minor(entry["amount_minor"], entry["currency"])

    context = {
        "as_of": today.isoformat(),
        "preferred_language": user.preferred_language,
        "currency": user.base_currency,
        "accounts": account_rows,
        "categories": category_rows,
        "month": month_payload,
        "budgets": budget_rows,
        "goals": goal_rows,
        "subscriptions": subscription_rows,
        "planned_events": planned_event_rows,
        "investments": investment_rows,
        "reminders": reminder_rows,
        "fx_rates": fx_rows,
        "planning": planning_payload,
        "forecast": forecast_payload,
        "transactions": transaction_rows,
        "aggregates": aggregates,
    }
    return context, aggregates, recent


def parse_answer(text: str) -> _AnswerPayload:
    try:
        return _AnswerPayload.model_validate_json(text)
    except ValidationError:
        start = text.find("{")
        end = text.rfind("}")
        if start == -1 or end <= start:
            raise AppError(
                ErrorCode.AI_INVALID_RESPONSE,
                "the AI provider returned an invalid answer",
            ) from None
        try:
            return _AnswerPayload.model_validate_json(text[start : end + 1])
        except ValidationError as exc:
            raise AppError(
                ErrorCode.AI_INVALID_RESPONSE,
                "the AI provider returned an invalid answer",
            ) from exc


async def probe_provider(
    session: AsyncSession,
    settings: Settings,
    row: AIProvider,
) -> tuple[bool, str]:
    """Check that a provider is reachable without exposing the key or its error body."""

    messages = [Message(role=Role.USER, content="ping")]
    pricing = _model_pricing(settings, row.provider, row.model)
    await enforce_cost_caps(
        session,
        settings,
        user_id=row.user_id,
        provider=row.provider,
        pricing=pricing,
        messages=messages,
        max_tokens=1,
    )
    if row.provider == "mock":
        record_usage(
            session,
            user_id=row.user_id,
            row=row,
            kind="probe",
            usage=Usage(),
            cost_micros=0,
        )
        return True, "mock provider always available"
    key = master_key_bytes(settings)
    if key is None:
        return False, "FIN_MASTER_KEY is not configured"
    if row.secret is None:
        return False, "the provider has no API key"
    try:
        secret = decrypt_secret(key, row.secret, f"{row.user_id}|{row.provider}")
    except AppError as exc:
        return False, exc.message
    config = _provider_config(row)
    async with httpx.AsyncClient(timeout=config.timeout_ms / 1000) as client:
        adapter = _adapter(config, secret, client)
        try:
            # A minimal chat proves reachability and key validity; list_models()
            # only returns the configured catalog and never opens a connection.
            chat = await adapter.chat(
                ChatRequest(
                    model=row.model,
                    messages=messages,
                    temperature=0,
                    max_tokens=1,
                )
            )
        except AppError as exc:
            if exc.code == ErrorCode.AI_INVALID_RESPONSE:
                # Some reasoning models spend the tiny probe budget before writing
                # text; a 200 response still proves reachability and key validity.
                record_usage(
                    session,
                    user_id=row.user_id,
                    row=row,
                    kind="probe",
                    usage=Usage(),
                    cost_micros=0,
                )
                return True, f"{row.model} responded"
            return False, exc.message
        except httpx.RequestError:
            return False, "the AI provider is unreachable"
    record_usage(
        session,
        user_id=row.user_id,
        row=row,
        kind="probe",
        usage=chat.usage,
        cost_micros=estimate_cost_micros(pricing, chat.usage),
    )
    return True, f"{row.model} responded"


# Reasoning models spend completion tokens on hidden reasoning before writing the
# answer, so the output budgets leave room for both.
_ASK_MAX_TOKENS = 3000
_SUMMARY_MAX_TOKENS = 1500
_CATEGORIZE_MAX_TOKENS = 600

_ASK_TOOL_NAMES = (
    "recent_transactions",
    "category_totals",
    "budget_status",
    "list_subscriptions",
    "forecast",
)
_PROPOSED_ACTION_SCHEMA: dict[str, Any] = {
    "type": "object",
    "additionalProperties": False,
    "required": [
        "kind",
        "direction",
        "amount_minor",
        "currency",
        "account_id",
        "date",
        "counterparty",
        "description",
        "category_id",
        "name",
        "recurrence",
        "period",
        "notes",
        "account_type",
        "bucket",
    ],
    "properties": {
        "kind": {
            "type": "string",
            "enum": [
                "create_transaction",
                "create_planned_event",
                "create_subscription",
                "create_goal",
                "create_budget",
                "create_account",
                "create_category",
            ],
        },
        "direction": {"type": "string", "enum": ["income", "expense"]},
        "amount_minor": {"type": "integer", "minimum": 0},
        "currency": {"type": "string"},
        "account_id": {"type": ["string", "null"]},
        "date": {"type": ["string", "null"]},
        "counterparty": {"type": ["string", "null"]},
        "description": {"type": ["string", "null"]},
        "category_id": {"type": ["string", "null"]},
        "name": {"type": ["string", "null"]},
        "recurrence": {"type": ["string", "null"]},
        "period": {"type": ["string", "null"]},
        "notes": {"type": ["string", "null"]},
        "account_type": {
            "type": ["string", "null"],
            "enum": [
                "checking",
                "savings",
                "cash",
                "credit_card",
                "loan",
                "other",
                None,
            ],
        },
        "bucket": {"type": ["string", "null"], "enum": ["needs", "wants", "savings", None]},
    },
}
_ASK_TOOL_SCHEMA: dict[str, Any] = {
    "type": "object",
    "additionalProperties": False,
    "required": ["answer", "insufficient_data", "citations", "tool_calls", "proposed_actions"],
    "properties": {
        "answer": {"type": "string", "maxLength": 4000},
        "insufficient_data": {"type": "boolean"},
        "citations": {
            "type": "object",
            "additionalProperties": False,
            "required": ["transaction_ids", "aggregate_ids"],
            "properties": {
                "transaction_ids": {"type": "array", "items": {"type": "string"}},
                "aggregate_ids": {"type": "array", "items": {"type": "string"}},
            },
        },
        "tool_calls": {
            "type": "array",
            "maxItems": 2,
            "items": {
                "type": "object",
                "additionalProperties": False,
                "required": ["name", "arguments"],
                "properties": {
                    "name": {"type": "string", "enum": list(_ASK_TOOL_NAMES)},
                    "arguments": {"type": "object"},
                },
            },
        },
        "proposed_actions": {
            "type": "array",
            "maxItems": 3,
            "items": _PROPOSED_ACTION_SCHEMA,
        },
    },
}


class _ToolCall(BaseModel):
    model_config = ConfigDict(extra="forbid")

    name: Literal[
        "recent_transactions",
        "category_totals",
        "budget_status",
        "list_subscriptions",
        "forecast",
    ]
    arguments: dict[str, Any] = Field(default_factory=dict)


class _AskStepPayload(BaseModel):
    answer: str = ""
    insufficient_data: bool = False
    citations: _AnswerCitations = Field(default_factory=_AnswerCitations)
    tool_calls: list[_ToolCall] = Field(default_factory=list)
    proposed_actions: list[dict[str, Any]] = Field(default_factory=list)


class _ProposedActionDraft(BaseModel):
    model_config = ConfigDict(extra="ignore")

    kind: Literal[
        "create_transaction",
        "create_planned_event",
        "create_subscription",
        "create_goal",
        "create_budget",
        "create_account",
        "create_category",
    ]
    direction: Literal["income", "expense"]
    amount_minor: int = Field(ge=0, le=9_223_372_036_854_775_807)
    currency: str = Field(min_length=3, max_length=10)
    account_id: str | None = None
    date_value: date | None = Field(default=None, alias="date")
    counterparty: str | None = Field(default=None, max_length=160)
    description: str | None = Field(default=None, max_length=2000)
    category_id: str | None = None
    name: str | None = Field(default=None, max_length=120)
    recurrence: Literal["none", "weekly", "monthly", "quarterly", "yearly"] | None = None
    period: Literal["week", "month", "quarter", "year"] | None = None
    notes: str | None = Field(default=None, max_length=2000)
    account_type: Literal["checking", "savings", "cash", "credit_card", "loan", "other"] | None = (
        None
    )
    bucket: Literal["needs", "wants", "savings"] | None = None


class _RecentTransactionsArgs(BaseModel):
    model_config = ConfigDict(extra="forbid")

    from_date: date | None = Field(default=None, alias="from")
    to: date | None = None
    category_id: UUID | None = None
    counterparty: str | None = Field(default=None, max_length=160)
    limit: int = Field(default=10, ge=1, le=20)


class _MonthArgs(BaseModel):
    model_config = ConfigDict(extra="forbid")

    month: str | None = Field(default=None, pattern=r"^\d{4}-\d{2}$")


class _ForecastArgs(BaseModel):
    model_config = ConfigDict(extra="forbid")

    months: int = Field(default=6, ge=3, le=12)


class _SubscriptionsArgs(BaseModel):
    model_config = ConfigDict(extra="forbid")

    status: Literal["detected", "confirmed", "ignored", "cancelled"] | None = None


def parse_tool_step(text: str) -> _AskStepPayload:
    try:
        return _AskStepPayload.model_validate_json(text)
    except ValidationError:
        start = text.find("{")
        end = text.rfind("}")
        if start == -1 or end <= start:
            raise AppError(
                ErrorCode.AI_INVALID_RESPONSE,
                "the AI provider returned an invalid answer",
            ) from None
        try:
            return _AskStepPayload.model_validate_json(text[start : end + 1])
        except ValidationError as exc:
            raise AppError(
                ErrorCode.AI_INVALID_RESPONSE,
                "the AI provider returned an invalid answer",
            ) from exc


def _month_value(value: str | None) -> date:
    return parse_month(value) if value is not None else utc_today().replace(day=1)


async def _tool_recent_transactions(
    session: AsyncSession,
    user: User,
    arguments: dict[str, Any],
    tool_transactions: dict[str, Transaction],
) -> dict[str, Any]:
    args = _RecentTransactionsArgs.model_validate(arguments)
    statement = select(Transaction).where(
        Transaction.user_id == user.id,
        Transaction.deleted_at.is_(None),
        Transaction.transfer_id.is_(None),
    )
    if args.from_date is not None:
        statement = statement.where(Transaction.date >= args.from_date)
    if args.to is not None:
        statement = statement.where(Transaction.date <= args.to)
    if args.category_id is not None:
        statement = statement.where(Transaction.category_id == args.category_id)
    if args.counterparty:
        statement = statement.where(Transaction.counterparty.ilike(f"%{args.counterparty}%"))
    rows = list(
        await session.scalars(
            statement.order_by(Transaction.date.desc(), Transaction.id.desc()).limit(args.limit)
        )
    )
    for row in rows:
        tool_transactions[str(row.id)] = row
    return {
        "transactions": [
            {
                "transaction_id": str(row.id),
                "date": row.date.isoformat(),
                "amount_minor": row.amount_minor,
                "amount_formatted": format_minor(row.amount_minor, row.currency),
                "currency": row.currency,
                "counterparty": row.counterparty,
                "description": row.description,
                "category_id": str(row.category_id) if row.category_id else None,
            }
            for row in rows
        ]
    }


async def _tool_category_totals(
    session: AsyncSession,
    user: User,
    arguments: dict[str, Any],
    tool_aggregates: dict[str, dict[str, Any]],
) -> dict[str, Any]:
    args = _MonthArgs.model_validate(arguments)
    month = _month_value(args.month)
    month_key = month.strftime("%Y-%m")
    report = await monthly_report(session, user.id, month, user.base_currency)
    for key, label, amount in (
        ("income", f"Income for {month_key}", report.income_minor),
        ("expenses", f"Expenses for {month_key}", report.expenses_minor),
        ("net", f"Net for {month_key}", report.net_minor),
    ):
        aggregate_id = f"tool.category_totals.{month_key}.{key}"
        tool_aggregates[aggregate_id] = {
            "label": label,
            "amount_minor": amount,
            "amount_formatted": format_minor(amount, report.currency),
            "currency": report.currency,
        }
    categories: list[dict[str, Any]] = []
    for item in report.top_categories:
        key = str(item.category_id) if item.category_id else item.name
        aggregate_id = f"tool.category_totals.{month_key}.{key}"
        tool_aggregates[aggregate_id] = {
            "label": f"{item.name} spending for {month_key}",
            "amount_minor": item.amount_minor,
            "amount_formatted": format_minor(item.amount_minor, report.currency),
            "currency": report.currency,
        }
        categories.append(
            {
                "aggregate_id": aggregate_id,
                "category_id": str(item.category_id) if item.category_id else None,
                "name": item.name,
                "amount_minor": item.amount_minor,
                "amount_formatted": format_minor(item.amount_minor, report.currency),
            }
        )
    return {
        "month": month_key,
        "currency": report.currency,
        "income_aggregate_id": f"tool.category_totals.{month_key}.income",
        "expenses_aggregate_id": f"tool.category_totals.{month_key}.expenses",
        "net_aggregate_id": f"tool.category_totals.{month_key}.net",
        "income_minor": report.income_minor,
        "expenses_minor": report.expenses_minor,
        "net_minor": report.net_minor,
        "income_formatted": format_minor(report.income_minor, report.currency),
        "expenses_formatted": format_minor(report.expenses_minor, report.currency),
        "net_formatted": format_minor(report.net_minor, report.currency),
        "top_categories": categories,
    }


async def _tool_budget_status(
    session: AsyncSession,
    user: User,
    arguments: dict[str, Any],
    tool_aggregates: dict[str, dict[str, Any]],
) -> dict[str, Any]:
    args = _MonthArgs.model_validate(arguments)
    month = _month_value(args.month)
    month_key = month.strftime("%Y-%m")
    statuses = await budget_status(session, user.id, month)
    rows: list[dict[str, Any]] = []
    for item in statuses:
        spent_id = f"tool.budget.{item.budget_id}.{month_key}.spent"
        amount_id = f"tool.budget.{item.budget_id}.{month_key}.amount"
        budget_name = item.category_name or "all expenses"
        tool_aggregates[spent_id] = {
            "label": f"Spent in budget {budget_name} ({month_key})",
            "amount_minor": item.spent_minor,
            "amount_formatted": format_minor(item.spent_minor, item.currency),
            "currency": item.currency,
        }
        tool_aggregates[amount_id] = {
            "label": f"Limit of budget {budget_name} ({month_key})",
            "amount_minor": item.amount_minor,
            "amount_formatted": format_minor(item.amount_minor, item.currency),
            "currency": item.currency,
        }
        rows.append(
            {
                "budget_id": str(item.budget_id),
                "category_name": item.category_name,
                "currency": item.currency,
                "amount_minor": item.amount_minor,
                "amount_formatted": format_minor(item.amount_minor, item.currency),
                "spent_minor": item.spent_minor,
                "spent_formatted": format_minor(item.spent_minor, item.currency),
                "remaining_minor": item.remaining_minor,
                "remaining_formatted": format_minor(item.remaining_minor, item.currency),
                "percent": item.percent,
                "alert": item.alert,
                "spent_aggregate_id": spent_id,
                "amount_aggregate_id": amount_id,
            }
        )
    return {"month": month_key, "budgets": rows}


async def _tool_list_subscriptions(
    session: AsyncSession,
    user: User,
    arguments: dict[str, Any],
) -> dict[str, Any]:
    args = _SubscriptionsArgs.model_validate(arguments)
    statement = select(Subscription).where(
        Subscription.user_id == user.id,
        Subscription.deleted_at.is_(None),
    )
    if args.status is not None:
        statement = statement.where(Subscription.status == args.status)
    else:
        statement = statement.where(Subscription.status.in_(("detected", "confirmed")))
    rows = list(
        await session.scalars(
            statement.order_by(Subscription.next_renewal.asc(), Subscription.id.asc())
        )
    )
    return {
        "subscriptions": [
            {
                "subscription_id": str(row.id),
                "merchant": row.merchant,
                "amount_minor": row.amount_minor,
                "amount_formatted": format_minor(row.amount_minor, row.currency),
                "currency": row.currency,
                "cadence": row.cadence,
                "next_renewal": row.next_renewal.isoformat(),
                "status": row.status,
                "direction": row.direction,
            }
            for row in rows
        ]
    }


async def _tool_forecast(
    session: AsyncSession,
    user: User,
    arguments: dict[str, Any],
    tool_aggregates: dict[str, dict[str, Any]],
) -> dict[str, Any]:
    args = _ForecastArgs.model_validate(arguments)
    data = await forecast(session, user.id, args.months, user.base_currency)
    months: list[dict[str, Any]] = []
    for item in data.months:
        net_id = f"tool.forecast.{item.month}.net"
        tool_aggregates[net_id] = {
            "label": f"Forecast net for {item.month}",
            "amount_minor": item.expected_net_minor,
            "amount_formatted": format_minor(item.expected_net_minor, data.currency),
            "currency": data.currency,
        }
        months.append(
            {
                "month": item.month,
                "expected_income_minor": item.expected_income_minor,
                "expected_income_formatted": format_minor(
                    item.expected_income_minor, data.currency
                ),
                "expected_expenses_minor": item.expected_expenses_minor,
                "expected_expenses_formatted": format_minor(
                    item.expected_expenses_minor, data.currency
                ),
                "expected_net_minor": item.expected_net_minor,
                "expected_net_formatted": format_minor(item.expected_net_minor, data.currency),
                "lower_minor": item.lower_minor,
                "upper_minor": item.upper_minor,
                "net_aggregate_id": net_id,
            }
        )
    return {"currency": data.currency, "months": months}


async def _execute_tool(
    session: AsyncSession,
    user: User,
    call: _ToolCall,
    tool_transactions: dict[str, Transaction],
    tool_aggregates: dict[str, dict[str, Any]],
) -> dict[str, Any]:
    try:
        if call.name == "recent_transactions":
            return await _tool_recent_transactions(session, user, call.arguments, tool_transactions)
        if call.name == "category_totals":
            return await _tool_category_totals(session, user, call.arguments, tool_aggregates)
        if call.name == "budget_status":
            return await _tool_budget_status(session, user, call.arguments, tool_aggregates)
        if call.name == "list_subscriptions":
            return await _tool_list_subscriptions(session, user, call.arguments)
        return await _tool_forecast(session, user, call.arguments, tool_aggregates)
    except ValidationError as exc:
        details = [{"loc": list(error["loc"]), "msg": error["msg"]} for error in exc.errors()[:3]]
        return {"error": "invalid tool arguments", "details": details}
    except AppError as exc:
        return {"error": exc.message}


async def _finalize_proposed_actions(
    session: AsyncSession, user: User, raw_actions: list[dict[str, Any]]
) -> list[AIProposedActionOut]:
    """Validate model drafts against real accounts/categories; never write to the ledger."""

    if not raw_actions:
        return []
    accounts = list(
        await session.scalars(
            select(Account)
            .where(Account.user_id == user.id, Account.deleted_at.is_(None))
            .order_by(Account.created_at.asc(), Account.id.asc())
        )
    )
    categories = list(
        await session.scalars(
            select(Category).where(Category.user_id == user.id, Category.deleted_at.is_(None))
        )
    )
    accounts_by_id = {str(item.id): item for item in accounts}
    categories_by_id = {str(item.id): item for item in categories}
    finalized: list[AIProposedActionOut] = []
    for raw in raw_actions[:3]:
        if not isinstance(raw, dict):
            continue
        try:
            draft = _ProposedActionDraft.model_validate(raw)
        except ValidationError:
            continue
        try:
            currency = normalize_currency(draft.currency)
        except ValueError:
            if draft.kind != "create_category":
                continue
            currency = normalize_currency(user.base_currency)
        direction = draft.direction
        if draft.kind not in ("create_account", "create_category") and draft.amount_minor <= 0:
            continue
        signed_minor = draft.amount_minor if direction == "income" else -draft.amount_minor
        account = accounts_by_id.get(draft.account_id or "")
        if account is not None and (
            account.archived_at is not None or account.currency.upper() != currency
        ):
            account = None
        if account is None:
            matches = [
                item
                for item in accounts
                if item.archived_at is None and item.currency.upper() == currency
            ]
            if len(matches) == 1:
                account = matches[0]
        expected_kind = "income" if direction == "income" else "expense"
        category = categories_by_id.get(draft.category_id or "")
        if category is not None and category.kind != expected_kind:
            category = None
        if draft.kind == "create_transaction":
            if account is None or draft.date_value is None:
                continue
            duplicates = list(
                await session.scalars(
                    select(Transaction)
                    .where(
                        Transaction.user_id == user.id,
                        Transaction.deleted_at.is_(None),
                        Transaction.transfer_id.is_(None),
                        Transaction.date == draft.date_value,
                        Transaction.currency == currency,
                        func.abs(Transaction.amount_minor) == draft.amount_minor,
                    )
                    .order_by(Transaction.date.desc(), Transaction.id.desc())
                    .limit(5)
                )
            )
            finalized.append(
                AIProposedActionOut(
                    kind=draft.kind,
                    direction=direction,
                    amount_minor=signed_minor,
                    amount_formatted=format_minor(signed_minor, currency),
                    currency=currency,
                    account_id=account.id,
                    account_name=account.name,
                    date=draft.date_value,
                    counterparty=draft.counterparty,
                    description=draft.description,
                    category_id=category.id if category else None,
                    category_name=category.name if category else None,
                    name=draft.name,
                    recurrence=None,
                    notes=draft.notes,
                    duplicate_transactions=[
                        TransactionOut.model_validate(transaction_payload(row))
                        for row in duplicates
                    ],
                )
            )
        elif draft.kind == "create_planned_event":
            name = (draft.name or draft.counterparty or "").strip()
            if draft.date_value is None or not name:
                continue
            finalized.append(
                AIProposedActionOut(
                    kind=draft.kind,
                    direction=direction,
                    amount_minor=signed_minor,
                    amount_formatted=format_minor(signed_minor, currency),
                    currency=currency,
                    account_id=account.id if account else None,
                    account_name=account.name if account else None,
                    date=draft.date_value,
                    counterparty=draft.counterparty,
                    description=draft.description,
                    category_id=category.id if category else None,
                    category_name=category.name if category else None,
                    name=name,
                    recurrence=draft.recurrence or "none",
                    notes=draft.notes,
                    duplicate_transactions=[],
                )
            )
        elif draft.kind == "create_subscription":
            name = (draft.name or draft.counterparty or "").strip()
            if draft.date_value is None or not name:
                continue
            cadence = (
                draft.recurrence
                if draft.recurrence in ("weekly", "monthly", "quarterly", "yearly")
                else "monthly"
            )
            finalized.append(
                AIProposedActionOut(
                    kind="create_subscription",
                    direction=draft.direction,
                    amount_minor=signed_minor,
                    amount_formatted=format_minor(signed_minor, currency),
                    currency=currency,
                    account_id=None,
                    account_name=None,
                    date=draft.date_value,
                    counterparty=draft.counterparty,
                    description=draft.description,
                    category_id=None,
                    category_name=None,
                    name=name,
                    recurrence=cadence,
                    notes=draft.notes,
                    duplicate_transactions=[],
                )
            )
        elif draft.kind == "create_goal":
            name = (draft.name or draft.counterparty or "").strip()
            if draft.date_value is None or not name:
                continue
            goal_account = (
                account if account is not None and account.currency.upper() == currency else None
            )
            finalized.append(
                AIProposedActionOut(
                    kind="create_goal",
                    direction=draft.direction,
                    amount_minor=draft.amount_minor,
                    amount_formatted=format_minor(draft.amount_minor, currency),
                    currency=currency,
                    account_id=goal_account.id if goal_account else None,
                    account_name=goal_account.name if goal_account else None,
                    date=draft.date_value,
                    counterparty=None,
                    description=draft.description,
                    category_id=None,
                    category_name=None,
                    name=name,
                    recurrence=None,
                    notes=draft.notes,
                    duplicate_transactions=[],
                )
            )
        elif draft.kind == "create_budget":
            period = draft.period or "month"
            budget_category = categories_by_id.get(draft.category_id or "")
            if budget_category is not None and budget_category.kind != "expense":
                budget_category = None
            finalized.append(
                AIProposedActionOut(
                    kind="create_budget",
                    direction="expense",
                    amount_minor=draft.amount_minor,
                    amount_formatted=format_minor(draft.amount_minor, currency),
                    currency=currency,
                    account_id=None,
                    account_name=None,
                    date=None,
                    counterparty=None,
                    description=None,
                    category_id=budget_category.id if budget_category else None,
                    category_name=budget_category.name if budget_category else None,
                    name=draft.name,
                    recurrence=None,
                    notes=draft.notes,
                    duplicate_transactions=[],
                    period=period,
                )
            )
        elif draft.kind == "create_account":
            account_name = (draft.name or draft.counterparty or "").strip()
            if not account_name:
                continue
            finalized.append(
                AIProposedActionOut(
                    kind="create_account",
                    direction=direction,
                    amount_minor=signed_minor,
                    amount_formatted=format_minor(signed_minor, currency),
                    currency=currency,
                    account_id=None,
                    account_name=None,
                    date=None,
                    counterparty=None,
                    description=draft.description,
                    category_id=None,
                    category_name=None,
                    name=account_name,
                    recurrence=None,
                    notes=draft.notes,
                    duplicate_transactions=[],
                    account_type=draft.account_type or "other",
                )
            )
        elif draft.kind == "create_category":
            category_name = (draft.name or "").strip()[:80].strip()
            if not category_name:
                continue
            finalized.append(
                AIProposedActionOut(
                    kind="create_category",
                    direction="income" if direction == "income" else "expense",
                    amount_minor=0,
                    amount_formatted=format_minor(0, currency),
                    currency=currency,
                    account_id=None,
                    account_name=None,
                    date=None,
                    counterparty=None,
                    description=draft.description,
                    category_id=None,
                    category_name=None,
                    name=category_name,
                    recurrence=None,
                    notes=draft.notes,
                    duplicate_transactions=[],
                    bucket=draft.bucket,
                )
            )
    return finalized


async def ask(
    session: AsyncSession,
    settings: Settings,
    user: User,
    question: str,
    provider_id: UUID | None = None,
    model: str | None = None,
    *,
    history: list[AIAskHistoryMessage] | None = None,
    attachments: list[AIAskAttachment] | None = None,
) -> AIAskResponse:
    row = await _load_provider(session, user.id, provider_id)
    question_text = question.strip() or "Register or analyze this attachment."
    attachment_facts: list[dict[str, Any]] = []
    if attachments:
        from fin_api.services.chat_attachments import prepare_chat_attachments

        attachment_facts = await prepare_chat_attachments(
            session,
            settings,
            user=user,
            provider_row=row,
            attachments=attachments,
        )
    context, aggregates, recent = await build_context(session, user)
    if attachment_facts:
        context["attachments"] = attachment_facts
    messages = [Message(role=Role.SYSTEM, content=_ASK_SYSTEM)]
    for entry in history or []:
        messages.append(
            Message(
                role=Role.USER if entry.role == "user" else Role.ASSISTANT,
                content=entry.content,
            )
        )
    messages.append(
        Message(
            role=Role.USER,
            content=json.dumps(
                {"question": question_text, "data": context, "attachments": attachment_facts},
                ensure_ascii=False,
                default=str,
            ),
        )
    )
    request_model = model or row.model
    pricing = _model_pricing(settings, row.provider, request_model)
    tools_used: list[str] = []
    tool_transactions: dict[str, Transaction] = {}
    tool_aggregates: dict[str, dict[str, Any]] = {}
    if row.provider == "mock":
        await enforce_cost_caps(
            session,
            settings,
            user_id=user.id,
            provider=row.provider,
            pricing=pricing,
            messages=messages,
            max_tokens=_ASK_MAX_TOKENS,
        )
        payload = _AnswerPayload(
            answer=f"(mock) {question_text}",
            citations=_AnswerCitations(
                transaction_ids=[str(recent[0].id)] if recent else [],
                aggregate_ids=["month.net"],
            ),
        )
        chat = ChatResponse(
            provider="mock",
            model=row.model,
            text=payload.model_dump_json(),
            usage=Usage(
                input_tokens=len(question.split()),
                output_tokens=len(payload.answer.split()),
                total_tokens=len(question.split()) + len(payload.answer.split()),
            ),
            finish_reason="stop",
        )
        total_usage = chat.usage
        cost_micros = estimate_cost_micros(pricing, chat.usage)
        final_step = _AskStepPayload(
            answer=payload.answer,
            insufficient_data=payload.insufficient_data,
            citations=payload.citations,
            tool_calls=[],
            proposed_actions=[],
        )
    else:
        total_in = 0
        total_out = 0
        total_tokens = 0
        cost_micros = 0
        final_step = _AskStepPayload()
        chat = None
        max_tool_rounds = 2
        for round_index in range(max_tool_rounds + 1):
            await enforce_cost_caps(
                session,
                settings,
                user_id=user.id,
                provider=row.provider,
                pricing=pricing,
                messages=messages,
                max_tokens=_ASK_MAX_TOKENS,
            )
            chat = await _call_provider(
                settings,
                row,
                messages,
                model=model,
                response_schema=_ASK_TOOL_SCHEMA,
                max_tokens=_ASK_MAX_TOKENS,
            )
            total_in += chat.usage.input_tokens
            total_out += chat.usage.output_tokens
            total_tokens += chat.usage.total_tokens
            cost_micros += estimate_cost_micros(pricing, chat.usage)
            step = parse_tool_step(chat.text)
            if step.tool_calls and round_index < max_tool_rounds:
                results = []
                for call in step.tool_calls:
                    tools_used.append(call.name)
                    result = await _execute_tool(
                        session,
                        user,
                        call,
                        tool_transactions,
                        tool_aggregates,
                    )
                    results.append(
                        {"name": call.name, "arguments": call.arguments, "result": result}
                    )
                messages.append(Message(role=Role.ASSISTANT, content=chat.text))
                messages.append(
                    Message(
                        role=Role.USER,
                        content=json.dumps({"tool_results": results}, default=str),
                    )
                )
                continue
            final_step = _AskStepPayload(
                answer=step.answer,
                insufficient_data=step.insufficient_data,
                citations=step.citations,
                tool_calls=[],
                proposed_actions=step.proposed_actions,
            )
            break
        total_usage = Usage(
            input_tokens=total_in,
            output_tokens=total_out,
            total_tokens=total_tokens,
        )
        if chat is None:
            raise AppError(
                ErrorCode.AI_INVALID_RESPONSE,
                "the AI provider returned an invalid answer",
            )
        if final_step.answer.strip() == "" and not final_step.proposed_actions:
            if chat.finish_reason == "length":
                raise AppError(
                    ErrorCode.AI_INVALID_RESPONSE,
                    "the AI provider ran out of output tokens before answering",
                    details={"reason": "length"},
                )
            raise AppError(
                ErrorCode.AI_INVALID_RESPONSE,
                "the AI provider returned an invalid answer",
            )
        if final_step.answer.strip() == "":
            final_step.answer = "Review the draft and confirm to register it."

    record_usage(
        session,
        user_id=user.id,
        row=row,
        kind="ask",
        usage=total_usage,
        cost_micros=cost_micros,
    )
    valid_transactions = {str(item.id): item for item in recent}
    valid_transactions.update(tool_transactions)
    valid_aggregates = {**aggregates, **tool_aggregates}
    cited_transactions = list(
        dict.fromkeys(
            transaction_id
            for transaction_id in final_step.citations.transaction_ids
            if transaction_id in valid_transactions
        )
    )
    cited_aggregates = list(
        dict.fromkeys(
            aggregate_id
            for aggregate_id in final_step.citations.aggregate_ids
            if aggregate_id in valid_aggregates
        )
    )
    proposed_actions = await _finalize_proposed_actions(session, user, final_step.proposed_actions)
    insufficient = final_step.insufficient_data
    answer = final_step.answer
    if (
        not insufficient
        and not cited_transactions
        and not cited_aggregates
        and not proposed_actions
    ):
        insufficient = True
        answer = "I don't have enough data in your records to answer that."

    row.last_used_at = datetime.now(UTC)
    row.last_error = None

    def count_label(count: int, singular: str, plural_form: str) -> str:
        return f"{count} {singular if count == 1 else plural_form}"

    context_summary = (
        f"{count_label(len(context['accounts']), 'account', 'accounts')}, "
        f"month {context['month']['month']}, "
        f"{count_label(len(context['budgets']), 'budget', 'budgets')}, "
        f"{count_label(len(context['subscriptions']), 'subscription', 'subscriptions')}, "
        f"{count_label(len(context['transactions']), 'recent transaction', 'recent transactions')}."
    )
    if tools_used:
        context_summary += f" Tools: {', '.join(dict.fromkeys(tools_used))}."
    if proposed_actions:
        context_summary += f" {count_label(len(proposed_actions), 'draft', 'drafts')} proposed."
    return AIAskResponse(
        answer=answer,
        insufficient_data=insufficient,
        citations=AICitationOut(
            transaction_ids=[UUID(item) for item in cited_transactions],
            aggregate_ids=cited_aggregates,
        ),
        cited_transactions=[
            TransactionOut.model_validate(transaction_payload(valid_transactions[item]))
            for item in cited_transactions
        ],
        provider=chat.provider if chat is not None else row.provider,
        model=chat.model if chat is not None else row.model,
        usage=AIUsageOut(**total_usage.model_dump(), estimated_cost_micros=cost_micros),
        context_summary=context_summary,
        tools_used=tools_used,
        proposed_actions=proposed_actions,
    )


async def learn_category_rule(
    session: AsyncSession,
    user_id: UUID,
    counterparty: str | None,
    category_id: UUID,
) -> CategoryRule | None:
    """Upsert the deterministic rule for a manually corrected counterparty."""

    pattern = normalize_counterparty(counterparty)
    if not pattern:
        return None
    category = await session.get(Category, category_id)
    if category is None or category.user_id != user_id or category.deleted_at is not None:
        return None
    existing = await session.scalar(
        select(CategoryRule).where(
            CategoryRule.user_id == user_id,
            CategoryRule.match_pattern == pattern,
            CategoryRule.deleted_at.is_(None),
        )
    )
    if existing is not None:
        if existing.category_id != category_id:
            existing.category_id = category_id
            existing.version += 1
        return existing
    rule = CategoryRule(
        user_id=user_id,
        match_pattern=pattern,
        category_id=category_id,
        version=1,
    )
    session.add(rule)
    return rule


async def record_manual_category(
    session: AsyncSession,
    user_id: UUID,
    transaction: Transaction,
    category_id: UUID | None,
) -> None:
    if category_id is None:
        return
    await learn_category_rule(session, user_id, transaction.counterparty, category_id)


async def _rule_suggestion(
    session: AsyncSession,
    user_id: UUID,
    counterparty: str | None,
    amount_minor: int,
) -> tuple[UUID, str, int, AICategorizeSource] | None:
    pattern = normalize_counterparty(counterparty)
    if not pattern:
        return None
    kind = "expense" if amount_minor < 0 else "income"
    row = await session.scalar(
        select(CategoryRule)
        .join(Category, Category.id == CategoryRule.category_id)
        .where(
            CategoryRule.user_id == user_id,
            CategoryRule.match_pattern == pattern,
            CategoryRule.deleted_at.is_(None),
            Category.user_id == user_id,
            Category.deleted_at.is_(None),
            Category.kind == kind,
        )
        .limit(1)
    )
    if row is None:
        return None
    category = await session.get(Category, row.category_id)
    if category is None or category.deleted_at is not None:
        return None
    return category.id, category.name, 95, "rule"


async def _history_suggestion(
    session: AsyncSession,
    user_id: UUID,
    *,
    counterparty: str | None,
    exclude_transaction_id: UUID | None = None,
) -> tuple[UUID, str, int, AICategorizeSource] | None:
    if not counterparty or not counterparty.strip():
        return None
    statement = select(Transaction.category_id, func.count()).where(
        Transaction.user_id == user_id,
        Transaction.deleted_at.is_(None),
        Transaction.transfer_id.is_(None),
        Transaction.counterparty == counterparty,
        Transaction.category_id.is_not(None),
    )
    if exclude_transaction_id is not None:
        statement = statement.where(Transaction.id != exclude_transaction_id)
    rows = (
        await session.execute(
            statement.group_by(Transaction.category_id).order_by(func.count().desc())
        )
    ).all()
    if not rows:
        return None
    total = sum(int(count) for _, count in rows)
    category_id, count = rows[0]
    if category_id is None:
        return None
    category = await session.get(Category, category_id)
    if category is None or category.user_id != user_id or category.deleted_at is not None:
        return None
    confidence = min(99, round(int(count) * 100 / total))
    return category_id, category.name, confidence, "history"


async def _name_suggestion(
    session: AsyncSession,
    user_id: UUID,
    *,
    counterparty: str | None,
    description: str | None,
) -> tuple[UUID, str, int, AICategorizeSource] | None:
    text = f"{description or ''} {counterparty or ''}".casefold()
    if not text.strip():
        return None
    categories = list(
        await session.scalars(
            select(Category).where(Category.user_id == user_id, Category.deleted_at.is_(None))
        )
    )
    matches = [
        category
        for category in categories
        if len(category.name) >= 3 and category.name.casefold() in text
    ]
    if not matches:
        return None
    best = max(matches, key=lambda category: len(category.name))
    return best.id, best.name, 60, "history"


async def _first_enabled(session: AsyncSession, user_id: UUID) -> AIProvider | None:
    return await session.scalar(
        select(AIProvider)
        .where(AIProvider.user_id == user_id, AIProvider.enabled.is_(True))
        .order_by(AIProvider.created_at.asc(), AIProvider.id.asc())
        .limit(1)
    )


async def _ai_suggestion(
    session: AsyncSession,
    settings: Settings,
    user: User,
    provider: AIProvider,
    *,
    counterparty: str | None,
    description: str | None,
    amount_minor: int,
    currency: str,
) -> tuple[UUID, str, int, AICategorizeSource] | None:
    kind = "expense" if amount_minor < 0 else "income"
    categories = list(
        await session.scalars(
            select(Category)
            .where(
                Category.user_id == user.id,
                Category.deleted_at.is_(None),
                Category.kind == kind,
            )
            .order_by(Category.name.asc())
        )
    )
    if not categories:
        return None
    by_id = {str(category.id): category for category in categories}
    pricing = _model_pricing(settings, provider.provider, provider.model)
    if provider.provider == "mock":
        await enforce_cost_caps(
            session,
            settings,
            user_id=user.id,
            provider=provider.provider,
            pricing=pricing,
            messages=[],
            max_tokens=0,
        )
        record_usage(
            session,
            user_id=user.id,
            row=provider,
            kind="categorize",
            usage=Usage(),
            cost_micros=0,
        )
        first = categories[0]
        return first.id, first.name, 50, "ai"

    messages = [
        Message(role=Role.SYSTEM, content=_CATEGORIZE_SYSTEM),
        Message(
            role=Role.USER,
            content=json.dumps(
                {
                    "counterparty": counterparty,
                    "description": description,
                    "amount_minor": amount_minor,
                    "currency": currency,
                    "categories": [
                        {"id": str(category.id), "name": category.name} for category in categories
                    ],
                },
                ensure_ascii=False,
            ),
        ),
    ]
    await enforce_cost_caps(
        session,
        settings,
        user_id=user.id,
        provider=provider.provider,
        pricing=pricing,
        messages=messages,
        max_tokens=_CATEGORIZE_MAX_TOKENS,
    )
    chat = await _call_provider(
        settings,
        provider,
        messages,
        model=provider.model,
        response_schema=_CATEGORIZE_SCHEMA,
        max_tokens=_CATEGORIZE_MAX_TOKENS,
    )
    record_usage(
        session,
        user_id=user.id,
        row=provider,
        kind="categorize",
        usage=chat.usage,
        cost_micros=estimate_cost_micros(pricing, chat.usage),
    )
    try:
        parsed = _CategorizePayload.model_validate_json(chat.text)
    except ValidationError:
        return None
    if parsed.category_id is None:
        return None
    category = by_id.get(parsed.category_id)
    if category is None:
        return None
    return category.id, category.name, parsed.confidence, "ai"


async def suggest_category(
    session: AsyncSession,
    settings: Settings,
    user: User,
    *,
    counterparty: str | None,
    description: str | None,
    amount_minor: int,
    currency: str,
    exclude_transaction_id: UUID | None = None,
    allow_ai: bool = True,
) -> tuple[UUID, str, int, AICategorizeSource] | None:
    """Deterministic rules first, then history, name match and optional AI."""

    suggestion = await _rule_suggestion(session, user.id, counterparty, amount_minor)
    if suggestion is None:
        suggestion = await _history_suggestion(
            session,
            user.id,
            counterparty=counterparty,
            exclude_transaction_id=exclude_transaction_id,
        )
    if suggestion is None:
        suggestion = await _name_suggestion(
            session,
            user.id,
            counterparty=counterparty,
            description=description,
        )
    if suggestion is None and allow_ai:
        provider = await _first_enabled(session, user.id)
        if provider is not None:
            try:
                suggestion = await _ai_suggestion(
                    session,
                    settings,
                    user,
                    provider,
                    counterparty=counterparty,
                    description=description,
                    amount_minor=amount_minor,
                    currency=currency,
                )
            except AppError as exc:
                if exc.code == ErrorCode.COST_CAP_EXCEEDED:
                    raise
                provider.last_error = exc.message[:255]
                suggestion = None
    return suggestion


async def categorize(
    session: AsyncSession,
    settings: Settings,
    user: User,
    transaction_id: UUID,
    apply: bool,
) -> AICategorizeResponse:
    transaction = await session.get(Transaction, transaction_id)
    if transaction is None or transaction.user_id != user.id or transaction.deleted_at is not None:
        raise AppError(
            ErrorCode.NOT_FOUND,
            "transaction not found",
            details={"transaction_id": str(transaction_id)},
        )

    suggestion = await suggest_category(
        session,
        settings,
        user,
        counterparty=transaction.counterparty,
        description=transaction.description,
        amount_minor=transaction.amount_minor,
        currency=transaction.currency,
        exclude_transaction_id=transaction.id,
    )
    return await _apply_suggestion(session, user, transaction, suggestion, apply)


async def _apply_suggestion(
    session: AsyncSession,
    user: User,
    transaction: Transaction,
    suggestion: tuple[UUID, str, int, AICategorizeSource] | None,
    apply: bool,
) -> AICategorizeResponse:
    if suggestion is None:
        return AICategorizeResponse(
            transaction_id=transaction.id,
            category_id=None,
            category_name=None,
            confidence=0,
            source="none",
            applied=False,
        )

    category_id, category_name, confidence, source = suggestion
    applied = False
    if apply:
        if transaction.category_id != category_id:
            await apply_mutation(
                session,
                user_id=user.id,
                entity_name="transaction",
                entity_id=transaction.id,
                op="update",
                base_version=transaction.version,
                payload={"category_id": str(category_id)},
            )
        await learn_category_rule(session, user.id, transaction.counterparty, category_id)
        applied = True
    return AICategorizeResponse(
        transaction_id=transaction.id,
        category_id=category_id,
        category_name=category_name,
        confidence=confidence,
        source=source,
        applied=applied,
    )


async def categorize_uncategorized(
    session: AsyncSession,
    settings: Settings,
    user: User,
    *,
    apply: bool,
    limit: int,
) -> AICategorizeBulkResponse:
    total = int(
        await session.scalar(
            select(func.count())
            .select_from(Transaction)
            .where(
                Transaction.user_id == user.id,
                Transaction.deleted_at.is_(None),
                Transaction.transfer_id.is_(None),
                Transaction.category_id.is_(None),
            )
        )
        or 0
    )
    pending = list(
        await session.scalars(
            select(Transaction)
            .where(
                Transaction.user_id == user.id,
                Transaction.deleted_at.is_(None),
                Transaction.transfer_id.is_(None),
                Transaction.category_id.is_(None),
            )
            .order_by(Transaction.date.desc(), Transaction.id.desc())
            .limit(limit)
        )
    )
    items: list[AICategorizeResponse] = []
    applied = 0
    for transaction in pending:
        suggestion = await suggest_category(
            session,
            settings,
            user,
            counterparty=transaction.counterparty,
            description=transaction.description,
            amount_minor=transaction.amount_minor,
            currency=transaction.currency,
            exclude_transaction_id=transaction.id,
        )
        response = await _apply_suggestion(session, user, transaction, suggestion, apply)
        if response.applied:
            applied += 1
        items.append(response)
    return AICategorizeBulkResponse(
        items=items,
        applied=applied,
        remaining_uncategorized=max(0, total - (applied if apply else 0)),
    )
