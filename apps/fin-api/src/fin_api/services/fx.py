"""Integer-only FX conversion helpers and the per-user rate resolver."""

from __future__ import annotations

from bisect import bisect_right
from collections.abc import Iterable
from dataclasses import dataclass
from datetime import date
from uuid import UUID

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.models import FxRate
from fin_api.schemas import AppliedFxRate

RATE_SCALE = 1_000_000


@dataclass(frozen=True)
class RateQuote:
    """One stored FX rate: 1 from_currency = rate_micros / 1_000_000 to_currency."""

    from_currency: str
    to_currency: str
    rate_date: date
    rate_micros: int


@dataclass(frozen=True)
class ResolvedRate:
    """The stored quote chosen for a conversion.

    When reciprocal is False the quote converts from_currency -> to_currency;
    when True the quote converts in the reverse direction (to_currency -> from_currency).
    """

    from_currency: str
    to_currency: str
    rate_date: date
    rate_micros: int
    reciprocal: bool = False


def divide_half_away(numerator: int, denominator: int) -> int:
    """Divide integers and round halves away from zero, without floats."""

    if denominator <= 0:
        raise ValueError("denominator must be positive")
    if numerator >= 0:
        return (numerator + denominator // 2) // denominator
    return -((-numerator + denominator // 2) // denominator)


def convert_minor(amount_minor: int, rate_micros: int, *, reciprocal: bool = False) -> int:
    """Convert minor units using an integer micros rate.

    Direct: amount_minor * rate_micros / 1_000_000.
    Reciprocal: amount_minor * 1_000_000 / rate_micros.
    Both round half away from zero with integer arithmetic only.
    """

    if rate_micros <= 0:
        raise ValueError("rate_micros must be positive")
    if reciprocal:
        return divide_half_away(amount_minor * RATE_SCALE, rate_micros)
    return divide_half_away(amount_minor * rate_micros, RATE_SCALE)


class FxResolver:
    """Resolve the latest effective rate for direct and reciprocal pairs."""

    def __init__(self, quotes: Iterable[RateQuote]) -> None:
        grouped: dict[tuple[str, str], list[RateQuote]] = {}
        for quote in quotes:
            grouped.setdefault((quote.from_currency, quote.to_currency), []).append(quote)
        self._dates: dict[tuple[str, str], list[date]] = {}
        self._quotes: dict[tuple[str, str], list[RateQuote]] = {}
        for pair, items in grouped.items():
            ordered = sorted(items, key=lambda item: item.rate_date)
            self._quotes[pair] = ordered
            self._dates[pair] = [item.rate_date for item in ordered]

    def resolve(self, from_currency: str, to_currency: str, on_date: date) -> ResolvedRate | None:
        """Return the rate effective on on_date: direct pair first, then reciprocal."""

        if from_currency == to_currency:
            return ResolvedRate(
                from_currency=from_currency,
                to_currency=to_currency,
                rate_date=on_date,
                rate_micros=RATE_SCALE,
                reciprocal=False,
            )
        direct = self._latest((from_currency, to_currency), on_date)
        if direct is not None:
            return ResolvedRate(
                from_currency=from_currency,
                to_currency=to_currency,
                rate_date=direct.rate_date,
                rate_micros=direct.rate_micros,
                reciprocal=False,
            )
        reverse = self._latest((to_currency, from_currency), on_date)
        if reverse is not None:
            return ResolvedRate(
                from_currency=to_currency,
                to_currency=from_currency,
                rate_date=reverse.rate_date,
                rate_micros=reverse.rate_micros,
                reciprocal=True,
            )
        return None

    def convert(
        self, amount_minor: int, from_currency: str, to_currency: str, on_date: date
    ) -> tuple[int, ResolvedRate] | None:
        """Convert an amount and return the applied rate, or None when unavailable."""

        resolved = self.resolve(from_currency, to_currency, on_date)
        if resolved is None:
            return None
        converted = convert_minor(
            amount_minor, resolved.rate_micros, reciprocal=resolved.reciprocal
        )
        return converted, resolved

    def _latest(self, pair: tuple[str, str], on_date: date) -> RateQuote | None:
        dates = self._dates.get(pair)
        if not dates:
            return None
        index = bisect_right(dates, on_date)
        if index == 0:
            return None
        return self._quotes[pair][index - 1]


async def load_fx_resolver(session: AsyncSession, user_id: UUID) -> FxResolver:
    """Load every active rate for one user into an in-memory resolver."""

    rows = await session.scalars(
        select(FxRate)
        .where(FxRate.user_id == user_id, FxRate.deleted_at.is_(None))
        .order_by(FxRate.rate_date.asc())
    )
    return FxResolver(
        RateQuote(
            from_currency=row.from_currency,
            to_currency=row.to_currency,
            rate_date=row.rate_date,
            rate_micros=row.rate_micros,
        )
        for row in rows
    )


class ConversionTracker:
    """Accumulate conversion counts and deduplicated applied rates for a response."""

    def __init__(self) -> None:
        self.converted = 0
        self.excluded = 0
        self._rates: dict[tuple[str, str, date, bool], ResolvedRate] = {}

    def record_conversion(self, rate: ResolvedRate) -> None:
        self.converted += 1
        self.record_rate(rate)

    def record_excluded(self) -> None:
        self.excluded += 1

    def record_rate(self, rate: ResolvedRate) -> None:
        key = (rate.from_currency, rate.to_currency, rate.rate_date, rate.reciprocal)
        self._rates.setdefault(key, rate)

    def applied_rates(self) -> list[ResolvedRate]:
        return [self._rates[key] for key in sorted(self._rates)]


def applied_rates_payload(rates: Iterable[ResolvedRate]) -> list[AppliedFxRate]:
    """Serialize resolved rates for API responses."""

    return [
        AppliedFxRate(
            from_currency=rate.from_currency,
            to_currency=rate.to_currency,
            rate_date=rate.rate_date,
            rate_micros=rate.rate_micros,
            reciprocal=rate.reciprocal,
        )
        for rate in rates
    ]
