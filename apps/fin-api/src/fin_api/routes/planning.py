"""Planning routes: planned events, projection, plan-vs-real, allocation and runway."""

from __future__ import annotations

from datetime import date
from typing import Any
from uuid import UUID

from fastapi import APIRouter, Depends, Query, Response, status
from py_core.errors import AppError, ErrorCode
from py_core.ids import uuid7
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.db import get_session
from fin_api.deps import Principal, get_current_user, get_principal
from fin_api.models import (
    Account,
    Category,
    PlannedEvent,
    PlanningSettings,
    Transaction,
    User,
)
from fin_api.mutations import apply_mutation
from fin_api.schemas import (
    AllocationBucketOut,
    AllocationOut,
    PlannedEventActionOut,
    PlannedEventCreate,
    PlannedEventOut,
    PlannedEventUpdate,
    PlanningSettingsOut,
    PlanningSettingsUpdate,
    PlanVsRealOut,
    PlanVsRealRow,
    ProjectionCurrencyOut,
    ProjectionEventOut,
    ProjectionOut,
    RunwayOut,
)
from fin_api.services.fx import convert_minor, load_fx_resolver
from fin_api.services.periods import add_months, month_label, parse_month, utc_today
from fin_api.services.planning import (
    account_totals_by_currency,
    add_interval,
    expand_occurrences,
    goals_required_monthly,
)
from fin_api.services.reports import resolve_currency

router = APIRouter(tags=["planning"])


def _event_out(row: PlannedEvent) -> PlannedEventOut:
    return PlannedEventOut(
        id=row.id,
        name=row.name,
        date=row.date,
        direction=row.direction,
        amount_minor=row.amount_minor,
        currency=row.currency,
        scenario=row.scenario,
        status=row.status,
        include_in_projection=row.include_in_projection,
        recurrence=row.recurrence,
        account_id=row.account_id,
        category_id=row.category_id,
        counterparty=row.counterparty,
        notes=row.notes,
        created_at=row.created_at,
        updated_at=row.updated_at,
    )


async def _load_event(session: AsyncSession, principal: Principal, event_id: UUID) -> PlannedEvent:
    row = await session.get(PlannedEvent, event_id)
    if row is None or row.user_id != principal.user_id:
        raise AppError(
            ErrorCode.NOT_FOUND,
            "planned event not found",
            details={"event_id": str(event_id)},
        )
    return row


async def _validate_refs(
    session: AsyncSession,
    user_id: UUID,
    account_id: UUID | None,
    category_id: UUID | None,
) -> None:
    if account_id is not None:
        account = await session.get(Account, account_id)
        if account is None or account.user_id != user_id or account.deleted_at is not None:
            raise AppError(
                ErrorCode.NOT_FOUND,
                "account not found",
                details={"account_id": str(account_id)},
            )
    if category_id is not None:
        category = await session.get(Category, category_id)
        if category is None or category.user_id != user_id or category.deleted_at is not None:
            raise AppError(
                ErrorCode.NOT_FOUND,
                "category not found",
                details={"category_id": str(category_id)},
            )


@router.get("/planned-events", response_model=list[PlannedEventOut])
async def list_planned_events(
    scenario: str | None = Query(default=None),
    status_filter: str | None = Query(default=None, alias="status"),
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> list[PlannedEventOut]:
    statement = select(PlannedEvent).where(PlannedEvent.user_id == principal.user_id)
    if scenario is not None:
        statement = statement.where(PlannedEvent.scenario == scenario)
    if status_filter is not None:
        statement = statement.where(PlannedEvent.status == status_filter)
    rows = (
        await session.scalars(statement.order_by(PlannedEvent.date.asc(), PlannedEvent.id.asc()))
    ).all()
    return [_event_out(row) for row in rows]


@router.post("/planned-events", response_model=PlannedEventOut, status_code=status.HTTP_201_CREATED)
async def create_planned_event(
    request: PlannedEventCreate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> PlannedEventOut:
    await _validate_refs(session, principal.user_id, request.account_id, request.category_id)
    row = PlannedEvent(
        id=uuid7(),
        user_id=principal.user_id,
        name=request.name,
        date=request.date,
        direction=request.direction,
        amount_minor=request.amount_minor,
        currency=request.currency,
        scenario=request.scenario,
        status=request.status,
        include_in_projection=request.include_in_projection,
        recurrence=request.recurrence,
        account_id=request.account_id,
        category_id=request.category_id,
        counterparty=request.counterparty,
        notes=request.notes,
    )
    session.add(row)
    await session.commit()
    await session.refresh(row)
    return _event_out(row)


@router.patch("/planned-events/{event_id}", response_model=PlannedEventOut)
async def update_planned_event(
    event_id: UUID,
    request: PlannedEventUpdate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> PlannedEventOut:
    row = await _load_event(session, principal, event_id)
    changes = request.model_dump(exclude_unset=True)
    await _validate_refs(
        session,
        principal.user_id,
        changes.get("account_id", row.account_id),
        changes.get("category_id", row.category_id),
    )
    for key, value in changes.items():
        setattr(row, key, value)
    await session.commit()
    await session.refresh(row)
    return _event_out(row)


@router.delete("/planned-events/{event_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_planned_event(
    event_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> Response:
    row = await _load_event(session, principal, event_id)
    await session.delete(row)
    await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)


async def _post_event_transaction(
    session: AsyncSession,
    principal: Principal,
    event: PlannedEvent,
    on_date: date,
) -> UUID:
    if event.account_id is None:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "planned event has no account",
            details={"event_id": str(event.id)},
        )
    signed = event.amount_minor if event.direction == "income" else -event.amount_minor
    payload: dict[str, Any] = {
        "account_id": str(event.account_id),
        "date": on_date.isoformat(),
        "amount_minor": signed,
        "currency": event.currency,
        "description": event.name,
        "source": "planned",
    }
    if event.counterparty is not None:
        payload["counterparty"] = event.counterparty
    if event.category_id is not None:
        payload["category_id"] = str(event.category_id)
    if event.notes is not None:
        payload["notes"] = event.notes
    tx_id = uuid7()
    await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="transaction",
        entity_id=tx_id,
        op="create",
        base_version=0,
        payload=payload,
    )
    return tx_id


@router.post("/planned-events/{event_id}/settle", response_model=PlannedEventActionOut)
async def settle_planned_event(
    event_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> PlannedEventActionOut:
    event = await _load_event(session, principal, event_id)
    if event.status == "settled":
        raise AppError(
            ErrorCode.CONFLICT,
            "planned event already settled",
            details={"reason": "already_settled", "event_id": str(event.id)},
        )
    transaction_id = await _post_event_transaction(session, principal, event, event.date)
    event.status = "settled"
    await session.commit()
    await session.refresh(event)
    return PlannedEventActionOut(event=_event_out(event), transaction_id=transaction_id)


@router.post("/planned-events/{event_id}/post", response_model=PlannedEventActionOut)
async def post_planned_event(
    event_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> PlannedEventActionOut:
    event = await _load_event(session, principal, event_id)
    if event.status == "cancelled":
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "planned event is cancelled",
            details={"event_id": str(event.id)},
        )
    occurrence_date = event.date
    transaction_id = await _post_event_transaction(session, principal, event, occurrence_date)
    if event.recurrence != "none":
        next_date = add_interval(event.date, event.recurrence)
        if next_date <= event.date:
            raise AppError(ErrorCode.INVALID_INPUT, "invalid recurrence")
        event.date = next_date
    await session.commit()
    await session.refresh(event)
    return PlannedEventActionOut(event=_event_out(event), transaction_id=transaction_id)


def _convert(
    amount_minor: int, from_currency: str, to_currency: str, on_date: date, resolver: Any
) -> int | None:
    if from_currency == to_currency:
        return amount_minor
    resolved = resolver.resolve(from_currency, to_currency, on_date)
    if resolved is None:
        return None
    return convert_minor(amount_minor, resolved.rate_micros, reciprocal=resolved.reciprocal)


@router.get("/planning/projection", response_model=ProjectionOut)
async def get_projection(
    to: date | None = Query(default=None),
    scenario: str = Query(default="base"),
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> ProjectionOut:
    today = utc_today()
    target = to or today
    if target < today:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "to must not be in the past",
            details={"to": target.isoformat()},
        )
    starting = await account_totals_by_currency(session, principal.user_id)
    events = (
        await session.scalars(
            select(PlannedEvent).where(
                PlannedEvent.user_id == principal.user_id,
                PlannedEvent.scenario == scenario,
                PlannedEvent.status.in_(("planned", "pending")),
                PlannedEvent.include_in_projection.is_(True),
            )
        )
    ).all()
    per_currency: dict[str, dict[str, Any]] = {
        currency: {
            "starting": amount,
            "income": 0,
            "expenses": 0,
            "events": [],
        }
        for currency, amount in starting.items()
    }
    for event in events:
        for occurrence in expand_occurrences(event.date, event.recurrence, target):
            if occurrence < today:
                continue
            bucket = per_currency.setdefault(
                event.currency,
                {"starting": 0, "income": 0, "expenses": 0, "events": []},
            )
            if event.direction == "income":
                bucket["income"] += event.amount_minor
            else:
                bucket["expenses"] += event.amount_minor
            bucket["events"].append(
                ProjectionEventOut(
                    id=event.id,
                    name=event.name,
                    date=occurrence,
                    direction=event.direction,
                    amount_minor=event.amount_minor,
                    currency=event.currency,
                    recurrence=event.recurrence,
                )
            )
    currencies = [
        ProjectionCurrencyOut(
            currency=currency,
            starting_minor=values["starting"],
            planned_income_minor=values["income"],
            planned_expenses_minor=values["expenses"],
            projected_minor=values["starting"] + values["income"] - values["expenses"],
            events=sorted(values["events"], key=lambda item: (item.date, str(item.id))),
        )
        for currency, values in sorted(per_currency.items())
    ]
    return ProjectionOut(to=target, scenario=scenario, currencies=currencies)


@router.get("/planning/plan-vs-real", response_model=PlanVsRealOut)
async def get_plan_vs_real(
    from_month: str | None = Query(default=None, alias="from"),
    to_month: str | None = Query(default=None, alias="to"),
    currency: str | None = Query(default=None),
    scenario: str = Query(default="base"),
    user: User = Depends(get_current_user),
    session: AsyncSession = Depends(get_session),
) -> PlanVsRealOut:
    target_currency = resolve_currency(currency, user.base_currency)
    start_month = parse_month(from_month) if from_month else utc_today().replace(day=1)
    end_month = parse_month(to_month) if to_month else start_month
    if end_month < start_month:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "from must be before or equal to to",
            details={"from": from_month, "to": to_month},
        )
    month_count = (
        (end_month.year - start_month.year) * 12 + (end_month.month - start_month.month) + 1
    )
    if month_count > 36:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "range must span at most 36 months",
            details={"months": month_count},
        )
    resolver = await load_fx_resolver(session, user.id)
    events = (
        await session.scalars(
            select(PlannedEvent).where(
                PlannedEvent.user_id == user.id,
                PlannedEvent.scenario == scenario,
                PlannedEvent.status != "cancelled",
            )
        )
    ).all()
    rows: list[PlanVsRealRow] = []
    for offset in range(month_count):
        month_start = add_months(start_month, offset)
        month_end = add_months(month_start, 1)
        transactions = (
            await session.execute(
                select(Transaction.amount_minor, Transaction.currency, Transaction.date).where(
                    Transaction.user_id == user.id,
                    Transaction.deleted_at.is_(None),
                    Transaction.transfer_id.is_(None),
                    Transaction.date >= month_start,
                    Transaction.date < month_end,
                )
            )
        ).all()
        actual_income = 0
        actual_expenses = 0
        for amount_minor, row_currency, row_date in transactions:
            amount = _convert(amount_minor, row_currency, target_currency, row_date, resolver)
            if amount is None:
                continue
            if amount > 0:
                actual_income += amount
            elif amount < 0:
                actual_expenses += -amount
        planned_income = 0
        planned_expenses = 0
        for event in events:
            for occurrence in expand_occurrences(event.date, event.recurrence, month_end):
                if occurrence < month_start:
                    continue
                if occurrence >= month_end:
                    break
                converted = _convert(
                    event.amount_minor,
                    event.currency,
                    target_currency,
                    occurrence,
                    resolver,
                )
                if converted is None:
                    continue
                if event.direction == "income":
                    planned_income += converted
                else:
                    planned_expenses += converted
        actual_net = actual_income - actual_expenses
        planned_net = planned_income - planned_expenses
        rows.append(
            PlanVsRealRow(
                month=month_label(month_start),
                currency=target_currency,
                actual_income_minor=actual_income,
                actual_expenses_minor=actual_expenses,
                actual_net_minor=actual_net,
                planned_income_minor=planned_income,
                planned_expenses_minor=planned_expenses,
                planned_net_minor=planned_net,
                difference_minor=actual_net - planned_net,
            )
        )
    return PlanVsRealOut(currency=target_currency, rows=rows)


@router.get("/planning/settings", response_model=PlanningSettingsOut)
async def get_planning_settings(
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> PlanningSettingsOut:
    row = await session.get(PlanningSettings, principal.user_id)
    if row is None:
        return PlanningSettingsOut(
            needs_pct=50, wants_pct=30, savings_pct=20, expected_monthly_income_minor=None
        )
    return PlanningSettingsOut(
        needs_pct=row.needs_pct,
        wants_pct=row.wants_pct,
        savings_pct=row.savings_pct,
        expected_monthly_income_minor=row.expected_monthly_income_minor,
    )


@router.patch("/planning/settings", response_model=PlanningSettingsOut)
async def update_planning_settings(
    request: PlanningSettingsUpdate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> PlanningSettingsOut:
    row = await session.get(PlanningSettings, principal.user_id)
    if row is None:
        row = PlanningSettings(user_id=principal.user_id)
        session.add(row)
    changes = request.model_dump(exclude_unset=True)
    for key, value in changes.items():
        setattr(row, key, value)
    if row.needs_pct + row.wants_pct + row.savings_pct != 100:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "needs_pct + wants_pct + savings_pct must equal 100",
            details={
                "needs_pct": row.needs_pct,
                "wants_pct": row.wants_pct,
                "savings_pct": row.savings_pct,
            },
        )
    await session.commit()
    await session.refresh(row)
    return PlanningSettingsOut(
        needs_pct=row.needs_pct,
        wants_pct=row.wants_pct,
        savings_pct=row.savings_pct,
        expected_monthly_income_minor=row.expected_monthly_income_minor,
    )


@router.get("/planning/allocation", response_model=AllocationOut)
async def get_allocation(
    month: str | None = Query(default=None),
    currency: str | None = Query(default=None),
    user: User = Depends(get_current_user),
    session: AsyncSession = Depends(get_session),
) -> AllocationOut:
    target_currency = resolve_currency(currency, user.base_currency)
    month_start = parse_month(month) if month else utc_today().replace(day=1)
    month_end = add_months(month_start, 1)
    settings_row = await session.get(PlanningSettings, user.id)
    needs_pct = settings_row.needs_pct if settings_row else 50
    wants_pct = settings_row.wants_pct if settings_row else 30
    savings_pct = settings_row.savings_pct if settings_row else 20
    resolver = await load_fx_resolver(session, user.id)
    rows = (
        await session.execute(
            select(
                Transaction.amount_minor,
                Transaction.currency,
                Transaction.date,
                Transaction.category_id,
            ).where(
                Transaction.user_id == user.id,
                Transaction.deleted_at.is_(None),
                Transaction.transfer_id.is_(None),
                Transaction.date >= month_start,
                Transaction.date < month_end,
            )
        )
    ).all()
    categories = {
        row.id: row
        for row in (
            await session.scalars(select(Category).where(Category.user_id == user.id))
        ).all()
    }
    income = 0
    bucket_spent = {"needs": 0, "wants": 0, "savings": 0}
    uncategorized = 0
    for amount_minor, row_currency, row_date, category_id in rows:
        amount = _convert(amount_minor, row_currency, target_currency, row_date, resolver)
        if amount is None:
            continue
        if amount > 0:
            income += amount
            continue
        spent = -amount
        category = categories.get(category_id) if category_id else None
        bucket_name = category.bucket if category is not None else None
        if bucket_name in bucket_spent:
            bucket_spent[bucket_name] += spent
        elif category_id is None or category is None or bucket_name is None:
            uncategorized += spent
    today = utc_today()
    goals_required = await goals_required_monthly(
        session, user.id, target_currency, resolver, today
    )
    needs_target = income * needs_pct // 100
    wants_target = income * wants_pct // 100
    savings_target = max(income * savings_pct // 100, goals_required)
    pocket = income - bucket_spent["needs"] - bucket_spent["wants"] - savings_target

    def make_bucket(name: str, pct: int, target: int, spent: int) -> AllocationBucketOut:
        return AllocationBucketOut(
            bucket=name,
            pct=pct,
            target_minor=target,
            spent_minor=spent,
            remaining_minor=target - spent,
        )

    return AllocationOut(
        month=month_label(month_start),
        currency=target_currency,
        income_minor=income,
        needs=make_bucket("needs", needs_pct, needs_target, bucket_spent["needs"]),
        wants=make_bucket("wants", wants_pct, wants_target, bucket_spent["wants"]),
        savings=make_bucket("savings", savings_pct, savings_target, bucket_spent["savings"]),
        goals_required_monthly_minor=goals_required,
        pocket_minor=pocket,
        uncategorized_spent_minor=uncategorized,
    )


@router.get("/planning/runway", response_model=RunwayOut)
async def get_runway(
    currency: str | None = Query(default=None),
    user: User = Depends(get_current_user),
    session: AsyncSession = Depends(get_session),
) -> RunwayOut:
    target_currency = resolve_currency(currency, user.base_currency)
    today = utc_today()
    resolver = await load_fx_resolver(session, user.id)
    totals = await account_totals_by_currency(session, user.id)
    total_assets = 0
    for account_currency, balance in totals.items():
        converted = _convert(balance, account_currency, target_currency, today, resolver)
        if converted is not None:
            total_assets += converted
    current_month = today.replace(day=1)
    window_start = add_months(current_month, -2)
    window_end = add_months(current_month, 1)
    rows = (
        await session.execute(
            select(
                Transaction.amount_minor,
                Transaction.currency,
                Transaction.date,
                Transaction.category_id,
            ).where(
                Transaction.user_id == user.id,
                Transaction.deleted_at.is_(None),
                Transaction.transfer_id.is_(None),
                Transaction.amount_minor < 0,
                Transaction.date >= window_start,
                Transaction.date < window_end,
            )
        )
    ).all()
    categories = {
        row.id: row
        for row in (
            await session.scalars(select(Category).where(Category.user_id == user.id))
        ).all()
    }
    essential = 0
    for amount_minor, row_currency, row_date, category_id in rows:
        category = categories.get(category_id) if category_id else None
        if category is None or category.bucket != "needs":
            continue
        converted = _convert(amount_minor, row_currency, target_currency, row_date, resolver)
        if converted is None:
            continue
        essential += -converted
    monthly_essential = essential // 3
    months_covered = round(total_assets / monthly_essential, 2) if monthly_essential > 0 else None
    return RunwayOut(
        currency=target_currency,
        total_assets_minor=total_assets,
        monthly_essential_minor=monthly_essential,
        months_covered=months_covered,
        target_3_months_minor=monthly_essential * 3,
        target_6_months_minor=monthly_essential * 6,
    )
