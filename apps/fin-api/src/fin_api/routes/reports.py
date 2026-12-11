"""Reports and cashflow forecast routes."""

from __future__ import annotations

from datetime import date

from fastapi import APIRouter, Depends, Query
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.db import get_session
from fin_api.deps import get_current_user
from fin_api.models import User
from fin_api.schemas import ForecastResponse, MonthlyReport
from fin_api.services.periods import parse_month
from fin_api.services.reports import forecast, monthly_report, resolve_currency

router = APIRouter(tags=["reports"])


@router.get("/reports/monthly", response_model=MonthlyReport)
async def get_monthly_report(
    month: str | None = Query(default=None, description="YYYY-MM label, defaults to this month"),
    currency: str | None = Query(default=None, description="ISO-4217 code, defaults to base"),
    user: User = Depends(get_current_user),
    session: AsyncSession = Depends(get_session),
) -> MonthlyReport:
    resolved_month = parse_month(month) if month is not None else date.today().replace(day=1)
    return await monthly_report(
        session,
        user.id,
        resolved_month,
        resolve_currency(currency, user.base_currency),
    )


@router.get("/forecast", response_model=ForecastResponse)
async def get_forecast(
    months: int = Query(default=6, ge=3, le=12),
    currency: str | None = Query(default=None, description="ISO-4217 code, defaults to base"),
    user: User = Depends(get_current_user),
    session: AsyncSession = Depends(get_session),
) -> ForecastResponse:
    return await forecast(
        session,
        user.id,
        months,
        resolve_currency(currency, user.base_currency),
    )
