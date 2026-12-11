"""Accounts routes: CRUD over the shared mutation service."""

from __future__ import annotations

from uuid import UUID

from fastapi import APIRouter, Depends, Query, Response, status
from py_core.errors import AppError, ErrorCode
from py_core.ids import uuid7
from sqlalchemy import and_, func, select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.db import get_session
from fin_api.deps import Principal, get_principal, idempotency_key
from fin_api.entities import account_payload
from fin_api.models import Account, Transaction
from fin_api.mutations import apply_mutation
from fin_api.schemas import AccountBalanceOut, AccountCreate, AccountOut, AccountUpdate

router = APIRouter(tags=["accounts"])


async def _load_account(session: AsyncSession, principal: Principal, account_id: UUID) -> Account:
    account = await session.get(Account, account_id)
    if account is None or account.user_id != principal.user_id or account.deleted_at is not None:
        raise AppError(
            ErrorCode.NOT_FOUND,
            "account not found",
            details={"account_id": str(account_id)},
        )
    return account


@router.get("/accounts", response_model=list[AccountOut])
async def list_accounts(
    include_archived: bool = Query(default=False),
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> list[AccountOut]:
    statement = select(Account).where(
        Account.user_id == principal.user_id, Account.deleted_at.is_(None)
    )
    if not include_archived:
        statement = statement.where(Account.archived_at.is_(None))
    rows = (
        await session.scalars(statement.order_by(Account.created_at.asc(), Account.id.asc()))
    ).all()
    return [AccountOut.model_validate(account_payload(row)) for row in rows]


@router.get("/accounts/balances", response_model=list[AccountBalanceOut])
async def list_account_balances(
    include_archived: bool = Query(default=False),
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> list[AccountBalanceOut]:
    statement = (
        select(Account, func.coalesce(func.sum(Transaction.amount_minor), 0))
        .outerjoin(
            Transaction,
            and_(
                Transaction.account_id == Account.id,
                Transaction.deleted_at.is_(None),
            ),
        )
        .where(Account.user_id == principal.user_id, Account.deleted_at.is_(None))
    )
    if not include_archived:
        statement = statement.where(Account.archived_at.is_(None))
    statement = statement.group_by(Account.id).order_by(Account.created_at.asc(), Account.id.asc())
    rows = (await session.execute(statement)).all()
    return [
        AccountBalanceOut(
            account_id=account.id,
            name=account.name,
            currency=account.currency,
            balance_minor=account.opening_balance_minor + int(total or 0),
        )
        for account, total in rows
    ]


@router.post("/accounts", response_model=AccountOut, status_code=status.HTTP_201_CREATED)
async def create_account(
    request: AccountCreate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> AccountOut:
    outcome = await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="account",
        entity_id=uuid7(),
        op="create",
        base_version=0,
        payload=request.model_dump(mode="json"),
        mutation_id=mutation_id,
    )
    await session.commit()
    return AccountOut.model_validate(outcome.payload)


@router.get("/accounts/{account_id}", response_model=AccountOut)
async def get_account(
    account_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> AccountOut:
    account = await _load_account(session, principal, account_id)
    return AccountOut.model_validate(account_payload(account))


@router.patch("/accounts/{account_id}", response_model=AccountOut)
async def update_account(
    account_id: UUID,
    request: AccountUpdate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> AccountOut:
    account = await _load_account(session, principal, account_id)
    outcome = await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="account",
        entity_id=account.id,
        op="update",
        base_version=account.version,
        payload=request.model_dump(mode="json", exclude_unset=True),
        mutation_id=mutation_id,
    )
    await session.commit()
    return AccountOut.model_validate(outcome.payload)


@router.delete("/accounts/{account_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_account(
    account_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> Response:
    account = await _load_account(session, principal, account_id)
    await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="account",
        entity_id=account.id,
        op="delete",
        base_version=account.version,
        payload={},
        mutation_id=mutation_id,
    )
    await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)
