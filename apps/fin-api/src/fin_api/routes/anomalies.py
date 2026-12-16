"""Anomaly insight routes."""

from __future__ import annotations

from datetime import UTC, datetime

from fastapi import APIRouter, Depends, Query
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.config import Settings
from fin_api.db import get_session
from fin_api.deps import get_app_settings, get_current_user
from fin_api.models import User
from fin_api.schemas import AnomalyList
from fin_api.services.anomalies import (
    detect_anomalies,
    deterministic_summary,
    explain_anomalies,
)

router = APIRouter(tags=["insights"])


@router.get("/anomalies", response_model=AnomalyList)
async def list_anomalies(
    explain: bool = Query(default=False),
    user: User = Depends(get_current_user),
    settings: Settings = Depends(get_app_settings),
    session: AsyncSession = Depends(get_session),
) -> AnomalyList:
    anomalies = await detect_anomalies(session, user.id)
    summary = deterministic_summary(anomalies)
    ai_summary = await explain_anomalies(session, settings, user, anomalies) if explain else None
    await session.commit()
    return AnomalyList(
        anomalies=anomalies,
        summary=summary,
        ai_summary=ai_summary,
        generated_at=datetime.now(UTC),
    )
