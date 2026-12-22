"""Linked two-account transfers as two server transactions sharing transfer_id."""

from __future__ import annotations

from uuid import UUID

from fastapi import APIRouter, Depends, Response, status
from py_core.errors import AppError, ErrorCode
from py_core.ids import uuid7
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.db import get_session
from fin_api.deps import Principal, get_principal
from fin_api.models import Account, Transaction
from fin_api.mutations import apply_mutation
from fin_api.schemas import TransferCreate, TransferOut
from fin_api.services.fx import convert_minor, divide_half_away, load_fx_resolver

router = APIRouter(tags=["transfers"])


async def _load_account(
    session: AsyncSession, user_id: UUID, account_id: UUID, label: str
) -> Account:
    account = await session.get(Account, account_id)
    if account is None or account.user_id != user_id or account.deleted_at is not None:
        raise AppError(
            ErrorCode.NOT_FOUND,
            f"{label} account not found",
            details={"account_id": str(account_id)},
        )
    return account


@router.post("/transfers", response_model=TransferOut, status_code=status.HTTP_201_CREATED)
async def create_transfer(
    request: TransferCreate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> TransferOut:
    if request.from_account_id == request.to_account_id:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "from and to accounts must differ",
            details={"account_id": str(request.from_account_id)},
        )
    source_account = await _load_account(
        session, principal.user_id, request.from_account_id, "source"
    )
    target_account = await _load_account(
        session, principal.user_id, request.to_account_id, "target"
    )

    if source_account.currency == target_account.currency:
        if request.to_amount_minor is not None and request.to_amount_minor != request.amount_minor:
            raise AppError(
                ErrorCode.INVALID_INPUT,
                "same-currency transfers require equal amounts",
                details={"amount_minor": request.amount_minor},
            )
        to_amount = request.amount_minor
        rate_micros = 1_000_000
    elif request.to_amount_minor is None:
        resolver = await load_fx_resolver(session, principal.user_id)
        converted = resolver.resolve(source_account.currency, target_account.currency, request.date)
        if converted is None:
            raise AppError(
                ErrorCode.INVALID_INPUT,
                "no FX rate applies on this date; provide to_amount_minor",
                details={
                    "from_currency": source_account.currency,
                    "to_currency": target_account.currency,
                    "date": request.date.isoformat(),
                },
            )
        to_amount = convert_minor(
            request.amount_minor,
            converted.rate_micros,
            reciprocal=converted.reciprocal,
        )
        if to_amount <= 0:
            raise AppError(
                ErrorCode.INVALID_INPUT,
                "converted amount must be positive",
                details={"amount_minor": request.amount_minor},
            )
        rate_micros = divide_half_away(to_amount * 1_000_000, request.amount_minor)
    else:
        to_amount = request.to_amount_minor
        rate_micros = divide_half_away(to_amount * 1_000_000, request.amount_minor)

    transfer_id = uuid7()
    description = request.description or (f"Transfer to {target_account.name}")
    common = {
        "date": request.date.isoformat(),
        "description": description,
        "notes": request.notes,
        "source": "transfer",
    }
    source_outcome = await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="transaction",
        entity_id=uuid7(),
        op="create",
        base_version=0,
        payload={
            **common,
            "account_id": str(source_account.id),
            "amount_minor": -request.amount_minor,
            "currency": source_account.currency,
            "counterparty": target_account.name,
        },
    )
    target_outcome = await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="transaction",
        entity_id=uuid7(),
        op="create",
        base_version=0,
        payload={
            **common,
            "account_id": str(target_account.id),
            "amount_minor": to_amount,
            "currency": target_account.currency,
            "counterparty": source_account.name,
        },
    )
    for outcome in (source_outcome, target_outcome):
        row = await session.get(Transaction, outcome.entity_id)
        if row is not None:
            row.transfer_id = transfer_id
    await session.commit()
    return TransferOut(
        id=transfer_id,
        from_account_id=source_account.id,
        to_account_id=target_account.id,
        date=request.date,
        amount_minor=request.amount_minor,
        to_amount_minor=to_amount,
        from_currency=source_account.currency,
        to_currency=target_account.currency,
        rate_micros=rate_micros,
        source_transaction_id=source_outcome.entity_id,
        target_transaction_id=target_outcome.entity_id,
    )


@router.delete("/transfers/{transfer_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_transfer(
    transfer_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> Response:
    rows = (
        await session.scalars(
            select(Transaction).where(
                Transaction.user_id == principal.user_id,
                Transaction.transfer_id == transfer_id,
                Transaction.deleted_at.is_(None),
            )
        )
    ).all()
    if not rows:
        raise AppError(
            ErrorCode.NOT_FOUND,
            "transfer not found",
            details={"transfer_id": str(transfer_id)},
        )
    for row in rows:
        await apply_mutation(
            session,
            user_id=principal.user_id,
            entity_name="transaction",
            entity_id=row.id,
            op="delete",
            base_version=row.version,
            payload={},
        )
    await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)
