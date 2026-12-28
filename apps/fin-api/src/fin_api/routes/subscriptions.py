"""Subscriptions routes: listing, creation, detection, update and delete."""

from __future__ import annotations

from datetime import timedelta
from uuid import UUID

from fastapi import APIRouter, Depends, Query, Response, status
from py_core.errors import AppError, ErrorCode
from py_core.ids import uuid7
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.db import get_session
from fin_api.deps import Principal, get_principal, idempotency_key
from fin_api.entities import subscription_payload
from fin_api.models import Subscription
from fin_api.mutations import apply_mutation
from fin_api.schemas import (
    SubscriptionCreate,
    SubscriptionDetectionSummary,
    SubscriptionOut,
    SubscriptionStatus,
    SubscriptionUpdate,
)
from fin_api.services.periods import utc_today
from fin_api.services.subscription_detection import detect_subscriptions

router = APIRouter(tags=["subscriptions"])


async def _load_subscription(
    session: AsyncSession, principal: Principal, subscription_id: UUID
) -> Subscription:
    subscription = await session.get(Subscription, subscription_id)
    if (
        subscription is None
        or subscription.user_id != principal.user_id
        or subscription.deleted_at is not None
    ):
        raise AppError(
            ErrorCode.NOT_FOUND,
            "subscription not found",
            details={"subscription_id": str(subscription_id)},
        )
    return subscription


@router.get("/subscriptions", response_model=list[SubscriptionOut])
async def list_subscriptions(
    status_filter: SubscriptionStatus | None = Query(default=None, alias="status"),
    renewing_days: int | None = Query(default=None, ge=0, le=365),
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> list[SubscriptionOut]:
    statement = select(Subscription).where(
        Subscription.user_id == principal.user_id, Subscription.deleted_at.is_(None)
    )
    if status_filter is not None:
        statement = statement.where(Subscription.status == status_filter)
    if renewing_days is not None:
        threshold = utc_today() + timedelta(days=renewing_days)
        statement = statement.where(Subscription.next_renewal <= threshold)
    rows = await session.scalars(
        statement.order_by(Subscription.next_renewal.asc(), Subscription.id.asc())
    )
    return [SubscriptionOut.model_validate(subscription_payload(row)) for row in rows]


@router.post("/subscriptions", response_model=SubscriptionOut, status_code=status.HTTP_201_CREATED)
async def create_subscription(
    request: SubscriptionCreate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> SubscriptionOut:
    outcome = await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="subscription",
        entity_id=uuid7(),
        op="create",
        base_version=0,
        payload=request.model_dump(mode="json"),
        mutation_id=mutation_id,
    )
    await session.commit()
    return SubscriptionOut.model_validate(outcome.payload)


@router.post("/subscriptions/detect", response_model=SubscriptionDetectionSummary)
async def detect(
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> SubscriptionDetectionSummary:
    summary = await detect_subscriptions(session, principal.user_id)
    await session.commit()
    return summary


@router.patch("/subscriptions/{subscription_id}", response_model=SubscriptionOut)
async def update_subscription(
    subscription_id: UUID,
    request: SubscriptionUpdate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> SubscriptionOut:
    subscription = await _load_subscription(session, principal, subscription_id)
    outcome = await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="subscription",
        entity_id=subscription.id,
        op="update",
        base_version=subscription.version,
        payload=request.model_dump(mode="json", exclude_unset=True),
        mutation_id=mutation_id,
    )
    await session.commit()
    return SubscriptionOut.model_validate(outcome.payload)


@router.delete("/subscriptions/{subscription_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_subscription(
    subscription_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> Response:
    subscription = await _load_subscription(session, principal, subscription_id)
    await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="subscription",
        entity_id=subscription.id,
        op="delete",
        base_version=subscription.version,
        payload={},
        mutation_id=mutation_id,
    )
    await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)
