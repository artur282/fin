"""Calendar helpers for budgets, reports and forecasts."""

from __future__ import annotations

from datetime import UTC, date, datetime, timedelta

from py_core.errors import AppError, ErrorCode


def utc_today() -> date:
    """Return today's calendar date in UTC for server-side default boundaries."""

    return datetime.now(UTC).date()


def parse_month(value: str) -> date:
    """Parse a YYYY-MM label into its first day."""

    parts = value.split("-")
    if len(parts) != 2:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "month must use YYYY-MM",
            details={"month": value},
        )
    try:
        year, month = int(parts[0]), int(parts[1])
    except ValueError as exc:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "month must use YYYY-MM",
            details={"month": value},
        ) from exc
    if not 1900 <= year <= 2100 or not 1 <= month <= 12:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "month must use YYYY-MM between 1900-01 and 2100-12",
            details={"month": value, "range": "1900-01..2100-12"},
        )
    return date(year, month, 1)


def month_label(value: date) -> str:
    return f"{value.year:04d}-{value.month:02d}"


def add_months(start: date, months: int) -> date:
    total = start.year * 12 + (start.month - 1) + months
    return date(total // 12, total % 12 + 1, 1)


def month_bounds(month: date) -> tuple[date, date]:
    return month, add_months(month, 1)


def period_bounds(period: str, month: date) -> tuple[date, date]:
    if period == "week":
        return month, month + timedelta(days=7)
    if period == "month":
        return month_bounds(month)
    if period == "quarter":
        start = date(month.year, ((month.month - 1) // 3) * 3 + 1, 1)
        return start, add_months(start, 3)
    if period == "year":
        start = date(month.year, 1, 1)
        return start, add_months(start, 12)
    raise AppError(
        ErrorCode.INVALID_INPUT,
        "period must be week, month, quarter or year",
        details={"period": period},
    )
