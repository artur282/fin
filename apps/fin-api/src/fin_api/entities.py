"""Entity registry: validation, cross-entity checks and canonical payloads."""

from __future__ import annotations

from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from datetime import UTC, date, datetime
from typing import Any
from uuid import UUID

from py_core.errors import AppError, ErrorCode
from pydantic import BaseModel, ValidationError
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.models import Account, Budget, Category, FxRate, Goal, Subscription, Transaction
from fin_api.schemas import (
    AccountCreate,
    AccountUpdate,
    BudgetCreate,
    BudgetUpdate,
    CategoryCreate,
    CategoryUpdate,
    FxRateCreate,
    FxRateUpdate,
    GoalCreate,
    GoalUpdate,
    SubscriptionCreate,
    SubscriptionUpdate,
    TransactionCreate,
    TransactionUpdate,
)
from fin_api.services.periods import utc_today

Prepare = Callable[[AsyncSession, UUID, dict[str, Any], Any], Awaitable[dict[str, Any]]]

_NOT_NULLABLE = {
    "account": ("name", "type", "currency", "opening_balance_minor"),
    "category": ("name", "kind"),
    "transaction": ("account_id", "date", "amount_minor", "currency"),
    "subscription": (
        "merchant",
        "amount_minor",
        "currency",
        "cadence",
        "next_renewal",
        "status",
        "confidence",
        "direction",
    ),
    "budget": ("period", "amount_minor", "currency", "rollover"),
    "goal": ("name", "target_minor", "currency", "target_date"),
    "fx_rate": ("from_currency", "to_currency", "rate_date", "rate_micros"),
}


def _reject_nulls(entity: str, data: dict[str, Any]) -> dict[str, Any]:
    for field in _NOT_NULLABLE[entity]:
        if field in data and data[field] is None:
            raise AppError(
                ErrorCode.INVALID_INPUT,
                f"{field} cannot be null",
                details={"field": field},
            )
    return data


def iso(value: datetime | date | None) -> str | None:
    return value.isoformat() if value is not None else None


def account_payload(row: Account) -> dict[str, Any]:
    return {
        "id": str(row.id),
        "name": row.name,
        "type": row.type,
        "currency": row.currency,
        "institution": row.institution,
        "opening_balance_minor": row.opening_balance_minor,
        "archived_at": iso(row.archived_at),
        "version": row.version,
        "created_at": iso(row.created_at),
        "updated_at": iso(row.updated_at),
        "deleted_at": iso(row.deleted_at),
    }


def category_payload(row: Category) -> dict[str, Any]:
    return {
        "id": str(row.id),
        "parent_id": str(row.parent_id) if row.parent_id else None,
        "name": row.name,
        "kind": row.kind,
        "color": row.color,
        "bucket": row.bucket,
        "version": row.version,
        "created_at": iso(row.created_at),
        "updated_at": iso(row.updated_at),
        "deleted_at": iso(row.deleted_at),
    }


def transaction_payload(row: Transaction) -> dict[str, Any]:
    return {
        "id": str(row.id),
        "account_id": str(row.account_id),
        "date": row.date.isoformat(),
        "amount_minor": row.amount_minor,
        "currency": row.currency,
        "counterparty": row.counterparty,
        "description": row.description,
        "category_id": str(row.category_id) if row.category_id else None,
        "notes": row.notes,
        "source": row.source,
        "external_id": row.external_id,
        "transfer_id": str(row.transfer_id) if row.transfer_id else None,
        "version": row.version,
        "created_at": iso(row.created_at),
        "updated_at": iso(row.updated_at),
        "deleted_at": iso(row.deleted_at),
    }


def subscription_payload(row: Subscription) -> dict[str, Any]:
    return {
        "id": str(row.id),
        "merchant": row.merchant,
        "amount_minor": row.amount_minor,
        "currency": row.currency,
        "cadence": row.cadence,
        "next_renewal": row.next_renewal.isoformat(),
        "status": row.status,
        "confidence": row.confidence,
        "direction": row.direction,
        "version": row.version,
        "created_at": iso(row.created_at),
        "updated_at": iso(row.updated_at),
        "deleted_at": iso(row.deleted_at),
    }


def budget_payload(row: Budget) -> dict[str, Any]:
    return {
        "id": str(row.id),
        "category_id": str(row.category_id) if row.category_id else None,
        "period": row.period,
        "amount_minor": row.amount_minor,
        "currency": row.currency,
        "rollover": row.rollover,
        "version": row.version,
        "created_at": iso(row.created_at),
        "updated_at": iso(row.updated_at),
        "deleted_at": iso(row.deleted_at),
    }


def goal_payload(row: Goal) -> dict[str, Any]:
    return {
        "id": str(row.id),
        "name": row.name,
        "target_minor": row.target_minor,
        "currency": row.currency,
        "target_date": row.target_date.isoformat(),
        "account_id": str(row.account_id) if row.account_id else None,
        "priority": row.priority,
        "version": row.version,
        "created_at": iso(row.created_at),
        "updated_at": iso(row.updated_at),
        "deleted_at": iso(row.deleted_at),
    }


def fx_rate_payload(row: FxRate) -> dict[str, Any]:
    return {
        "id": str(row.id),
        "from_currency": row.from_currency,
        "to_currency": row.to_currency,
        "rate_date": row.rate_date.isoformat(),
        "rate_micros": row.rate_micros,
        "source": row.source,
        "version": row.version,
        "created_at": iso(row.created_at),
        "updated_at": iso(row.updated_at),
        "deleted_at": iso(row.deleted_at),
    }


async def prepare_account(
    session: AsyncSession, user_id: UUID, data: dict[str, Any], current: Account | None
) -> dict[str, Any]:
    data = _reject_nulls("account", data)
    provided_archived_at = data.pop("archived_at", None)
    if "archived" in data:
        archived = data.pop("archived")
        if archived or (current is None and provided_archived_at is not None):
            data["archived_at"] = provided_archived_at or datetime.now(UTC)
        else:
            data["archived_at"] = None
    elif provided_archived_at is not None:
        data["archived_at"] = provided_archived_at
    new_currency = data.get("currency")
    if current is not None and new_currency is not None and new_currency != current.currency:
        count = await session.scalar(
            select(func.count())
            .select_from(Transaction)
            .where(
                Transaction.account_id == current.id,
                Transaction.deleted_at.is_(None),
            )
        )
        if count:
            raise AppError(
                ErrorCode.INVALID_INPUT,
                "cannot change the currency of an account that has transactions",
                details={"account_id": str(current.id)},
            )
    return data


async def _load_parent_category(
    session: AsyncSession, user_id: UUID, category_id: UUID
) -> Category:
    parent = await session.get(Category, category_id)
    if parent is None or parent.user_id != user_id or parent.deleted_at is not None:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "parent category not found",
            details={"parent_id": str(category_id)},
        )
    return parent


async def prepare_category(
    session: AsyncSession, user_id: UUID, data: dict[str, Any], current: Category | None
) -> dict[str, Any]:
    data = _reject_nulls("category", data)

    if current is None:
        effective_parent_id = data.get("parent_id")
        effective_kind = data.get("kind", "expense")
    else:
        effective_parent_id = data.get("parent_id", current.parent_id)
        effective_kind = data.get("kind", current.kind)

    if effective_parent_id is not None:
        if current is not None and effective_parent_id == current.id:
            raise AppError(ErrorCode.INVALID_INPUT, "a category cannot be its own parent")
        parent = await _load_parent_category(session, user_id, effective_parent_id)

        # Walk the new ancestor chain to reject cycles (A -> B -> A).
        ancestor: Category | None = parent
        while ancestor is not None:
            if current is not None and ancestor.id == current.id:
                raise AppError(
                    ErrorCode.INVALID_INPUT,
                    "category hierarchy cannot contain a cycle",
                    details={"category_id": str(current.id), "parent_id": str(effective_parent_id)},
                )
            ancestor = (
                await session.get(Category, ancestor.parent_id)
                if ancestor.parent_id is not None
                else None
            )

        if effective_kind != parent.kind:
            raise AppError(
                ErrorCode.INVALID_INPUT,
                "child category kind must match the parent kind",
                details={"parent_kind": parent.kind, "kind": effective_kind},
            )

    if current is not None and effective_kind != current.kind:
        child_kinds = list(
            await session.scalars(
                select(Category.kind).where(
                    Category.parent_id == current.id,
                    Category.deleted_at.is_(None),
                )
            )
        )
        if any(kind != effective_kind for kind in child_kinds):
            raise AppError(
                ErrorCode.INVALID_INPUT,
                "cannot change the kind while child categories have another kind",
                details={"category_id": str(current.id), "kind": effective_kind},
            )

    return data


async def prepare_transaction(
    session: AsyncSession, user_id: UUID, data: dict[str, Any], current: Transaction | None
) -> dict[str, Any]:
    account_id = (
        data.get("account_id")
        if "account_id" in data
        else (current.account_id if current is not None else None)
    )
    if account_id is None:
        raise AppError(ErrorCode.INVALID_INPUT, "account_id is required")
    account = await session.get(Account, account_id)
    if account is None or account.user_id != user_id or account.deleted_at is not None:
        raise AppError(
            ErrorCode.NOT_FOUND,
            "account not found",
            details={"account_id": str(account_id)},
        )
    effective_currency = data.get("currency")
    if effective_currency is None:
        effective_currency = current.currency if current is not None else account.currency
    if effective_currency != account.currency:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "transaction currency must match the account currency",
            details={"account_currency": account.currency, "currency": effective_currency},
        )
    data["currency"] = effective_currency
    category_id = data.get("category_id", current.category_id if current is not None else None)
    if category_id is not None:
        category = await session.get(Category, category_id)
        if category is None or category.user_id != user_id or category.deleted_at is not None:
            raise AppError(
                ErrorCode.NOT_FOUND,
                "category not found",
                details={"category_id": str(category_id)},
            )
        effective_amount = data.get(
            "amount_minor", current.amount_minor if current is not None else None
        )
        if effective_amount is not None:
            if category.kind == "income" and effective_amount <= 0:
                raise AppError(
                    ErrorCode.INVALID_INPUT,
                    "income categories require a positive amount",
                    details={
                        "category_id": str(category_id),
                        "kind": category.kind,
                        "amount_minor": effective_amount,
                    },
                )
            if category.kind == "expense" and effective_amount >= 0:
                raise AppError(
                    ErrorCode.INVALID_INPUT,
                    "expense categories require a negative amount",
                    details={
                        "category_id": str(category_id),
                        "kind": category.kind,
                        "amount_minor": effective_amount,
                    },
                )
    return data


async def prepare_subscription(
    session: AsyncSession, user_id: UUID, data: dict[str, Any], current: Subscription | None
) -> dict[str, Any]:
    return _reject_nulls("subscription", data)


async def prepare_budget(
    session: AsyncSession, user_id: UUID, data: dict[str, Any], current: Budget | None
) -> dict[str, Any]:
    data = _reject_nulls("budget", data)
    if data.get("category_id") is not None:
        category = await session.get(Category, data["category_id"])
        if category is None or category.user_id != user_id or category.deleted_at is not None:
            raise AppError(
                ErrorCode.INVALID_INPUT,
                "category not found",
                details={"category_id": str(data["category_id"])},
            )
    return data


async def prepare_goal(
    session: AsyncSession, user_id: UUID, data: dict[str, Any], current: Goal | None
) -> dict[str, Any]:
    data = _reject_nulls("goal", data)
    account_id = data.get("account_id", current.account_id if current is not None else None)
    effective_currency = data.get("currency", current.currency if current is not None else None)
    if account_id is not None:
        account = await session.get(Account, account_id)
        if account is None or account.user_id != user_id or account.deleted_at is not None:
            raise AppError(
                ErrorCode.INVALID_INPUT,
                "account not found",
                details={"account_id": str(account_id)},
            )
        if effective_currency is not None and effective_currency != account.currency:
            raise AppError(
                ErrorCode.INVALID_INPUT,
                "goal currency must match the linked account currency",
                details={"account_currency": account.currency, "currency": effective_currency},
            )
    target_date = data.get("target_date")
    if target_date is not None and (current is None or target_date != current.target_date):
        if isinstance(target_date, str):
            target_date = date.fromisoformat(target_date)
        if target_date < utc_today():
            raise AppError(
                ErrorCode.INVALID_INPUT,
                "target_date must not be in the past",
                details={"target_date": target_date.isoformat()},
            )
    return data


async def prepare_fx_rate(
    session: AsyncSession, user_id: UUID, data: dict[str, Any], current: FxRate | None
) -> dict[str, Any]:
    data = _reject_nulls("fx_rate", data)
    effective_from = (
        data.get("from_currency")
        if "from_currency" in data
        else (current.from_currency if current is not None else None)
    )
    effective_to = (
        data.get("to_currency")
        if "to_currency" in data
        else (current.to_currency if current is not None else None)
    )
    if effective_from == effective_to:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "from_currency and to_currency must differ",
            details={"from_currency": effective_from, "to_currency": effective_to},
        )
    effective_date = (
        data.get("rate_date")
        if "rate_date" in data
        else (current.rate_date if current is not None else None)
    )
    effective_source = (
        data.get("source")
        if "source" in data
        else (current.source if current is not None else "manual")
    )
    if effective_date is not None:
        conditions = [
            FxRate.user_id == user_id,
            FxRate.from_currency == effective_from,
            FxRate.to_currency == effective_to,
            FxRate.rate_date == effective_date,
            FxRate.source == effective_source,
            FxRate.deleted_at.is_(None),
        ]
        if current is not None:
            conditions.append(FxRate.id != current.id)
        duplicate = await session.scalar(select(FxRate.id).where(*conditions))
        if duplicate is not None:
            raise AppError(
                ErrorCode.CONFLICT,
                "an active fx rate already exists for this pair, date and source",
                details={
                    "reason": "duplicate_fx_rate",
                    "from_currency": effective_from,
                    "to_currency": effective_to,
                    "rate_date": iso(effective_date),
                },
            )
    return data


@dataclass(frozen=True)
class EntitySpec:
    name: str
    model: type[Any]
    create_schema: type[BaseModel]
    update_schema: type[BaseModel]
    prepare: Prepare
    serialize: Callable[[Any], dict[str, Any]]


ENTITY_SPECS: dict[str, EntitySpec] = {
    "account": EntitySpec(
        name="account",
        model=Account,
        create_schema=AccountCreate,
        update_schema=AccountUpdate,
        prepare=prepare_account,
        serialize=account_payload,
    ),
    "category": EntitySpec(
        name="category",
        model=Category,
        create_schema=CategoryCreate,
        update_schema=CategoryUpdate,
        prepare=prepare_category,
        serialize=category_payload,
    ),
    "transaction": EntitySpec(
        name="transaction",
        model=Transaction,
        create_schema=TransactionCreate,
        update_schema=TransactionUpdate,
        prepare=prepare_transaction,
        serialize=transaction_payload,
    ),
    "subscription": EntitySpec(
        name="subscription",
        model=Subscription,
        create_schema=SubscriptionCreate,
        update_schema=SubscriptionUpdate,
        prepare=prepare_subscription,
        serialize=subscription_payload,
    ),
    "budget": EntitySpec(
        name="budget",
        model=Budget,
        create_schema=BudgetCreate,
        update_schema=BudgetUpdate,
        prepare=prepare_budget,
        serialize=budget_payload,
    ),
    "goal": EntitySpec(
        name="goal",
        model=Goal,
        create_schema=GoalCreate,
        update_schema=GoalUpdate,
        prepare=prepare_goal,
        serialize=goal_payload,
    ),
    "fx_rate": EntitySpec(
        name="fx_rate",
        model=FxRate,
        create_schema=FxRateCreate,
        update_schema=FxRateUpdate,
        prepare=prepare_fx_rate,
        serialize=fx_rate_payload,
    ),
}


def spec_for(entity: str) -> EntitySpec:
    try:
        return ENTITY_SPECS[entity]
    except KeyError as exc:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            f"unsupported entity: {entity}",
            details={"entity": entity, "available": sorted(ENTITY_SPECS)},
        ) from exc


def validated_payload(
    spec: EntitySpec, payload: dict[str, Any], *, partial: bool
) -> dict[str, Any]:
    schema = spec.update_schema if partial else spec.create_schema
    try:
        model = schema.model_validate(payload)
    except ValidationError as exc:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            f"invalid {spec.name} payload",
            details={"errors": exc.errors(include_url=False)},
        ) from exc
    dumped: dict[str, Any] = model.model_dump(exclude_unset=partial)
    return dumped
