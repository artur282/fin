"""Long-term investments CRUD with gain and per-currency totals."""

from __future__ import annotations

from uuid import UUID

from fastapi import APIRouter, Depends, Response, status
from py_core.errors import AppError, ErrorCode
from py_core.ids import uuid7
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.db import get_session
from fin_api.deps import Principal, get_principal
from fin_api.models import Investment
from fin_api.schemas import (
    InvestmentCreate,
    InvestmentListOut,
    InvestmentOut,
    InvestmentTotalOut,
    InvestmentUpdate,
)

router = APIRouter(tags=["investments"])


def _out(row: Investment) -> InvestmentOut:
    return InvestmentOut(
        id=row.id,
        name=row.name,
        symbol=row.symbol,
        asset_class=row.asset_class,
        invested_minor=row.invested_minor,
        current_value_minor=row.current_value_minor,
        gain_minor=row.current_value_minor - row.invested_minor,
        currency=row.currency,
        notes=row.notes,
        created_at=row.created_at,
        updated_at=row.updated_at,
    )


async def _load(session: AsyncSession, principal: Principal, investment_id: UUID) -> Investment:
    row = await session.get(Investment, investment_id)
    if row is None or row.user_id != principal.user_id:
        raise AppError(
            ErrorCode.NOT_FOUND,
            "investment not found",
            details={"investment_id": str(investment_id)},
        )
    return row


@router.get("/investments", response_model=InvestmentListOut)
async def list_investments(
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> InvestmentListOut:
    rows = (
        await session.scalars(
            select(Investment)
            .where(Investment.user_id == principal.user_id)
            .order_by(Investment.created_at.asc(), Investment.id.asc())
        )
    ).all()
    items = [_out(row) for row in rows]
    totals: dict[str, list[int]] = {}
    for item in items:
        bucket = totals.setdefault(item.currency, [0, 0])
        bucket[0] += item.invested_minor
        bucket[1] += item.current_value_minor
    return InvestmentListOut(
        items=items,
        totals=[
            InvestmentTotalOut(
                currency=currency,
                invested_minor=values[0],
                current_value_minor=values[1],
                gain_minor=values[1] - values[0],
            )
            for currency, values in sorted(totals.items())
        ],
    )


@router.post("/investments", response_model=InvestmentOut, status_code=status.HTTP_201_CREATED)
async def create_investment(
    request: InvestmentCreate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> InvestmentOut:
    row = Investment(
        id=uuid7(),
        user_id=principal.user_id,
        name=request.name,
        symbol=request.symbol,
        asset_class=request.asset_class,
        invested_minor=request.invested_minor,
        current_value_minor=request.current_value_minor,
        currency=request.currency,
        notes=request.notes,
    )
    session.add(row)
    await session.commit()
    await session.refresh(row)
    return _out(row)


@router.patch("/investments/{investment_id}", response_model=InvestmentOut)
async def update_investment(
    investment_id: UUID,
    request: InvestmentUpdate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> InvestmentOut:
    row = await _load(session, principal, investment_id)
    for key, value in request.model_dump(exclude_unset=True).items():
        setattr(row, key, value)
    await session.commit()
    await session.refresh(row)
    return _out(row)


@router.delete("/investments/{investment_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_investment(
    investment_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> Response:
    row = await _load(session, principal, investment_id)
    await session.delete(row)
    await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)
