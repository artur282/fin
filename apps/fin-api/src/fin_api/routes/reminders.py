"""Reminders CRUD with recurring completion."""

from __future__ import annotations

from datetime import UTC, datetime
from uuid import UUID

from fastapi import APIRouter, Depends, Response, status
from py_core.errors import AppError, ErrorCode
from py_core.ids import uuid7
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.db import get_session
from fin_api.deps import Principal, get_principal
from fin_api.models import Reminder
from fin_api.schemas import ReminderCreate, ReminderOut, ReminderUpdate
from fin_api.services.planning import add_interval

router = APIRouter(tags=["reminders"])


def _out(row: Reminder) -> ReminderOut:
    return ReminderOut(
        id=row.id,
        title=row.title,
        due_date=row.due_date,
        cadence=row.cadence,
        notes=row.notes,
        completed_at=row.completed_at,
        created_at=row.created_at,
        updated_at=row.updated_at,
    )


async def _load(session: AsyncSession, principal: Principal, reminder_id: UUID) -> Reminder:
    row = await session.get(Reminder, reminder_id)
    if row is None or row.user_id != principal.user_id:
        raise AppError(
            ErrorCode.NOT_FOUND,
            "reminder not found",
            details={"reminder_id": str(reminder_id)},
        )
    return row


@router.get("/reminders", response_model=list[ReminderOut])
async def list_reminders(
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> list[ReminderOut]:
    rows = (
        await session.scalars(
            select(Reminder)
            .where(Reminder.user_id == principal.user_id)
            .order_by(Reminder.due_date.asc(), Reminder.id.asc())
        )
    ).all()
    return [_out(row) for row in rows]


@router.post("/reminders", response_model=ReminderOut, status_code=status.HTTP_201_CREATED)
async def create_reminder(
    request: ReminderCreate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> ReminderOut:
    row = Reminder(
        id=uuid7(),
        user_id=principal.user_id,
        title=request.title,
        due_date=request.due_date,
        cadence=request.cadence,
        notes=request.notes,
    )
    session.add(row)
    await session.commit()
    await session.refresh(row)
    return _out(row)


@router.patch("/reminders/{reminder_id}", response_model=ReminderOut)
async def update_reminder(
    reminder_id: UUID,
    request: ReminderUpdate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> ReminderOut:
    row = await _load(session, principal, reminder_id)
    for key, value in request.model_dump(exclude_unset=True).items():
        setattr(row, key, value)
    await session.commit()
    await session.refresh(row)
    return _out(row)


@router.delete("/reminders/{reminder_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_reminder(
    reminder_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> Response:
    row = await _load(session, principal, reminder_id)
    await session.delete(row)
    await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.post("/reminders/{reminder_id}/complete", response_model=ReminderOut)
async def complete_reminder(
    reminder_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> ReminderOut:
    row = await _load(session, principal, reminder_id)
    if row.cadence == "none":
        row.completed_at = datetime.now(UTC)
    else:
        next_due = add_interval(row.due_date, row.cadence)
        if next_due <= row.due_date:
            raise AppError(ErrorCode.INVALID_INPUT, "invalid reminder cadence")
        row.due_date = next_due
        row.completed_at = None
    await session.commit()
    await session.refresh(row)
    return _out(row)
