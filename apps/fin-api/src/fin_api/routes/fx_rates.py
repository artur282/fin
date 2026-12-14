"""FX rates routes: CRUD over the shared mutation service."""

from __future__ import annotations

from uuid import UUID

from fastapi import APIRouter, Depends, Response, status
from py_core.errors import AppError, ErrorCode
from py_core.ids import uuid7
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.db import get_session
from fin_api.deps import Principal, get_principal, idempotency_key
from fin_api.entities import fx_rate_payload
from fin_api.models import FxRate
from fin_api.mutations import apply_mutation
from fin_api.schemas import FxRateCreate, FxRateOut, FxRateUpdate

router = APIRouter(tags=["fx-rates"])


async def _load_fx_rate(session: AsyncSession, principal: Principal, fx_rate_id: UUID) -> FxRate:
    fx_rate = await session.get(FxRate, fx_rate_id)
    if fx_rate is None or fx_rate.user_id != principal.user_id or fx_rate.deleted_at is not None:
        raise AppError(
            ErrorCode.NOT_FOUND,
            "fx rate not found",
            details={"fx_rate_id": str(fx_rate_id)},
        )
    return fx_rate


@router.get("/fx-rates", response_model=list[FxRateOut])
async def list_fx_rates(
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> list[FxRateOut]:
    rows = (
        await session.scalars(
            select(FxRate)
            .where(FxRate.user_id == principal.user_id, FxRate.deleted_at.is_(None))
            .order_by(FxRate.created_at.asc(), FxRate.id.asc())
        )
    ).all()
    return [FxRateOut.model_validate(fx_rate_payload(row)) for row in rows]


@router.post("/fx-rates", response_model=FxRateOut, status_code=status.HTTP_201_CREATED)
async def create_fx_rate(
    request: FxRateCreate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> FxRateOut:
    outcome = await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="fx_rate",
        entity_id=uuid7(),
        op="create",
        base_version=0,
        payload=request.model_dump(mode="json"),
        mutation_id=mutation_id,
    )
    await session.commit()
    return FxRateOut.model_validate(outcome.payload)


@router.get("/fx-rates/{fx_rate_id}", response_model=FxRateOut)
async def get_fx_rate(
    fx_rate_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> FxRateOut:
    fx_rate = await _load_fx_rate(session, principal, fx_rate_id)
    return FxRateOut.model_validate(fx_rate_payload(fx_rate))


@router.patch("/fx-rates/{fx_rate_id}", response_model=FxRateOut)
async def update_fx_rate(
    fx_rate_id: UUID,
    request: FxRateUpdate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> FxRateOut:
    fx_rate = await _load_fx_rate(session, principal, fx_rate_id)
    outcome = await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="fx_rate",
        entity_id=fx_rate.id,
        op="update",
        base_version=fx_rate.version,
        payload=request.model_dump(mode="json", exclude_unset=True),
        mutation_id=mutation_id,
    )
    await session.commit()
    return FxRateOut.model_validate(outcome.payload)


@router.delete("/fx-rates/{fx_rate_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_fx_rate(
    fx_rate_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> Response:
    fx_rate = await _load_fx_rate(session, principal, fx_rate_id)
    await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="fx_rate",
        entity_id=fx_rate.id,
        op="delete",
        base_version=fx_rate.version,
        payload={},
        mutation_id=mutation_id,
    )
    await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)
