"""Goals routes: CRUD over the shared mutation service with live account progress."""

from __future__ import annotations

from typing import Any
from uuid import UUID

from fastapi import APIRouter, Depends, Response, status
from py_core.errors import AppError, ErrorCode
from py_core.ids import uuid7
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.db import get_session
from fin_api.deps import Principal, get_principal, idempotency_key
from fin_api.entities import goal_payload
from fin_api.models import Account, Goal
from fin_api.mutations import apply_mutation
from fin_api.schemas import GoalCreate, GoalOut, GoalUpdate
from fin_api.services.balances import account_balance

router = APIRouter(tags=["goals"])


async def _load_goal(session: AsyncSession, principal: Principal, goal_id: UUID) -> Goal:
    goal = await session.get(Goal, goal_id)
    if goal is None or goal.user_id != principal.user_id or goal.deleted_at is not None:
        raise AppError(
            ErrorCode.NOT_FOUND,
            "goal not found",
            details={"goal_id": str(goal_id)},
        )
    return goal


async def _with_progress(session: AsyncSession, user_id: UUID, payload: dict[str, Any]) -> GoalOut:
    goal = GoalOut.model_validate(payload)
    if goal.account_id is not None:
        account = await session.get(Account, goal.account_id)
        if account is not None and account.user_id == user_id and account.deleted_at is None:
            goal.progress_minor = await account_balance(session, user_id, account)
    return goal


@router.get("/goals", response_model=list[GoalOut])
async def list_goals(
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> list[GoalOut]:
    rows = (
        await session.scalars(
            select(Goal)
            .where(Goal.user_id == principal.user_id, Goal.deleted_at.is_(None))
            .order_by(Goal.created_at.asc(), Goal.id.asc())
        )
    ).all()
    return [await _with_progress(session, principal.user_id, goal_payload(row)) for row in rows]


@router.get("/goals/{goal_id}", response_model=GoalOut)
async def get_goal(
    goal_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> GoalOut:
    goal = await _load_goal(session, principal, goal_id)
    return await _with_progress(session, principal.user_id, goal_payload(goal))


@router.post("/goals", response_model=GoalOut, status_code=status.HTTP_201_CREATED)
async def create_goal(
    request: GoalCreate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> GoalOut:
    outcome = await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="goal",
        entity_id=uuid7(),
        op="create",
        base_version=0,
        payload=request.model_dump(mode="json"),
        mutation_id=mutation_id,
    )
    await session.commit()
    return await _with_progress(session, principal.user_id, outcome.payload)


@router.patch("/goals/{goal_id}", response_model=GoalOut)
async def update_goal(
    goal_id: UUID,
    request: GoalUpdate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> GoalOut:
    goal = await _load_goal(session, principal, goal_id)
    outcome = await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="goal",
        entity_id=goal.id,
        op="update",
        base_version=goal.version,
        payload=request.model_dump(mode="json", exclude_unset=True),
        mutation_id=mutation_id,
    )
    await session.commit()
    return await _with_progress(session, principal.user_id, outcome.payload)


@router.delete("/goals/{goal_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_goal(
    goal_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> Response:
    goal = await _load_goal(session, principal, goal_id)
    await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="goal",
        entity_id=goal.id,
        op="delete",
        base_version=goal.version,
        payload={},
        mutation_id=mutation_id,
    )
    await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)
