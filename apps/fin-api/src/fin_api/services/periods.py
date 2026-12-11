"""Calendar helpers for budgets, reports and forecasts."""

from __future__ import annotations

from datetime import date

from py_core.errors import AppError, ErrorCode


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
        return date(year, month, 1)
    except ValueError as exc:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "month must use YYYY-MM",
            details={"month": value},
        ) from exc


def month_label(value: date) -> str:
    return f"{value.year:04d}-{value.month:02d}"


def add_months(start: date, months: int) -> date:
    total = start.year * 12 + (start.month - 1) + months
    return date(total // 12, total % 12 + 1, 1)


def month_bounds(month: date) -> tuple[date, date]:
    return month, add_months(month, 1)


def period_bounds(period: str, month: date) -> tuple[date, date]:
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
        "period must be month, quarter or year",
        details={"period": period},
    )
