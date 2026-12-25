"""Human-readable major-unit money formatting shared by AI prompts and facts."""

from __future__ import annotations

from decimal import Decimal

_ZERO_DECIMAL = frozenset(
    {
        "BIF",
        "CLP",
        "DJF",
        "GNF",
        "ISK",
        "JPY",
        "KMF",
        "KRW",
        "PYG",
        "RWF",
        "UGX",
        "UYI",
        "VND",
        "VUV",
        "XAF",
        "XOF",
        "XPF",
    }
)
_THREE_DECIMAL = frozenset({"BHD", "IQD", "JOD", "KWD", "LYD", "OMR", "TND"})


def minor_unit_digits(currency: str) -> int:
    code = currency.strip().upper()
    if code in _ZERO_DECIMAL:
        return 0
    if code in _THREE_DECIMAL:
        return 3
    return 2


def format_minor(amount_minor: int, currency: str) -> str:
    """Format integer minor units as a simple major-unit string with sign."""

    code = currency.strip().upper()
    digits = minor_unit_digits(code)
    value = Decimal(abs(amount_minor)) / (Decimal(10) ** digits)
    sign = "-" if amount_minor < 0 else ""
    return f"{sign}{value:,.{digits}f} {code}"
