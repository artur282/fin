"""Transactions routes: CRUD, filtering, cursor pagination and bulk categorize."""

from __future__ import annotations

import base64
import json
from datetime import date
from typing import Any
from uuid import UUID

from fastapi import APIRouter, Depends, Query, Response, status
from py_core.errors import AppError, ErrorCode
from py_core.ids import uuid7
from sqlalchemy import and_, or_, select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.db import get_session
from fin_api.deps import Principal, get_principal, idempotency_key
from fin_api.entities import transaction_payload
from fin_api.models import Transaction
from fin_api.mutations import apply_mutation
from fin_api.schemas import (
    BulkCategorizeRequest,
    TransactionCreate,
    TransactionOut,
    TransactionPage,
    TransactionUpdate,
)
from fin_api.services.ai_gateway import learn_category_rule

router = APIRouter(tags=["transactions"])


def _encode_cursor(row: Transaction) -> str:
    payload = json.dumps({"d": row.date.isoformat(), "id": str(row.id)}, separators=(",", ":"))
    return base64.urlsafe_b64encode(payload.encode("utf-8")).decode("ascii")


def _decode_cursor(cursor: str) -> tuple[date, UUID]:
    try:
        raw = base64.urlsafe_b64decode(cursor.encode("utf-8"))
        data: Any = json.loads(raw)
        return date.fromisoformat(str(data["d"])), UUID(str(data["id"]))
    except (ValueError, KeyError, TypeError) as exc:
        raise AppError(
            ErrorCode.INVALID_INPUT, "invalid cursor", details={"cursor": cursor}
        ) from exc


async def _load_transaction(
    session: AsyncSession, principal: Principal, transaction_id: UUID
) -> Transaction:
    transaction = await session.get(Transaction, transaction_id)
    if (
        transaction is None
        or transaction.user_id != principal.user_id
        or transaction.deleted_at is not None
    ):
        raise AppError(
            ErrorCode.NOT_FOUND,
            "transaction not found",
            details={"transaction_id": str(transaction_id)},
        )
    return transaction


@router.get("/transactions", response_model=TransactionPage)
async def list_transactions(
    from_date: date | None = Query(default=None, alias="from"),
    to_date: date | None = Query(default=None, alias="to"),
    account_id: UUID | None = Query(default=None),
    category_id: UUID | None = Query(default=None),
    currency: str | None = Query(default=None),
    q: str | None = Query(default=None),
    limit: int = Query(default=50, ge=1, le=200),
    cursor: str | None = Query(default=None),
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> TransactionPage:
    statement = select(Transaction).where(
        Transaction.user_id == principal.user_id, Transaction.deleted_at.is_(None)
    )
    if from_date is not None:
        statement = statement.where(Transaction.date >= from_date)
    if to_date is not None:
        statement = statement.where(Transaction.date <= to_date)
    if account_id is not None:
        statement = statement.where(Transaction.account_id == account_id)
    if category_id is not None:
        statement = statement.where(Transaction.category_id == category_id)
    if currency is not None:
        statement = statement.where(Transaction.currency == currency.strip().upper())
    if q:
        pattern = f"%{q}%"
        statement = statement.where(
            or_(Transaction.counterparty.ilike(pattern), Transaction.description.ilike(pattern))
        )
    if cursor is not None:
        cursor_date, cursor_id = _decode_cursor(cursor)
        statement = statement.where(
            or_(
                Transaction.date < cursor_date,
                and_(Transaction.date == cursor_date, Transaction.id < cursor_id),
            )
        )

    rows = list(
        (
            await session.scalars(
                statement.order_by(Transaction.date.desc(), Transaction.id.desc()).limit(limit + 1)
            )
        ).all()
    )
    has_more = len(rows) > limit
    items = rows[:limit]
    return TransactionPage(
        items=[TransactionOut.model_validate(transaction_payload(row)) for row in items],
        next_cursor=_encode_cursor(items[-1]) if has_more and items else None,
    )


@router.post("/transactions", response_model=TransactionOut, status_code=status.HTTP_201_CREATED)
async def create_transaction(
    request: TransactionCreate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> TransactionOut:
    outcome = await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="transaction",
        entity_id=uuid7(),
        op="create",
        base_version=0,
        payload=request.model_dump(mode="json"),
        mutation_id=mutation_id,
    )
    await session.commit()
    return TransactionOut.model_validate(outcome.payload)


@router.post("/transactions/bulk-categorize")
async def bulk_categorize(
    request: BulkCategorizeRequest,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> dict[str, Any]:
    rows = (
        await session.scalars(
            select(Transaction).where(
                Transaction.user_id == principal.user_id,
                Transaction.id.in_(request.transaction_ids),
                Transaction.deleted_at.is_(None),
            )
        )
    ).all()
    by_id = {row.id: row for row in rows}
    category_id = str(request.category_id) if request.category_id is not None else None
    updated = 0
    skipped: list[UUID] = []
    for transaction_id in request.transaction_ids:
        transaction = by_id.get(transaction_id)
        if transaction is None:
            skipped.append(transaction_id)
            continue
        await apply_mutation(
            session,
            user_id=principal.user_id,
            entity_name="transaction",
            entity_id=transaction.id,
            op="update",
            base_version=transaction.version,
            payload={"category_id": category_id},
            mutation_id=None,
        )
        if request.category_id is not None:
            await learn_category_rule(
                session, principal.user_id, transaction.counterparty, request.category_id
            )
        updated += 1
    await session.commit()
    return {"updated": updated, "skipped": skipped}


@router.get("/transactions/{transaction_id}", response_model=TransactionOut)
async def get_transaction(
    transaction_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> TransactionOut:
    transaction = await _load_transaction(session, principal, transaction_id)
    return TransactionOut.model_validate(transaction_payload(transaction))


@router.patch("/transactions/{transaction_id}", response_model=TransactionOut)
async def update_transaction(
    transaction_id: UUID,
    request: TransactionUpdate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> TransactionOut:
    transaction = await _load_transaction(session, principal, transaction_id)
    outcome = await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="transaction",
        entity_id=transaction.id,
        op="update",
        base_version=transaction.version,
        payload=request.model_dump(mode="json", exclude_unset=True),
        mutation_id=mutation_id,
    )
    if request.category_id is not None:
        counterparty = (
            request.counterparty
            if "counterparty" in request.model_fields_set
            else transaction.counterparty
        )
        await learn_category_rule(session, principal.user_id, counterparty, request.category_id)
    await session.commit()
    return TransactionOut.model_validate(outcome.payload)


@router.delete("/transactions/{transaction_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_transaction(
    transaction_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> Response:
    transaction = await _load_transaction(session, principal, transaction_id)
    await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="transaction",
        entity_id=transaction.id,
        op="delete",
        base_version=transaction.version,
        payload={},
        mutation_id=mutation_id,
    )
    await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)
