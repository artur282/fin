"""Money as integer minor units plus an ISO-4217 currency. Never use floats."""

from __future__ import annotations

from decimal import ROUND_HALF_UP, Decimal, InvalidOperation
from typing import Self

from pydantic import BaseModel, ConfigDict, Field, field_validator


class Money(BaseModel):
    """An immutable amount in minor units, always tied to a currency."""

    model_config = ConfigDict(frozen=True)

    amount_minor: int
    currency: str = Field(min_length=3, max_length=3)

    @field_validator("currency")
    @classmethod
    def _normalize_currency(cls, value: str) -> str:
        normalized = value.strip().upper()
        if len(normalized) != 3 or not normalized.isalpha():
            raise ValueError("currency must be a three-letter ISO-4217 code")
        return normalized

    @classmethod
    def from_decimal(cls, amount: Decimal | str | int, currency: str) -> Self:
        try:
            dec = Decimal(str(amount))
        except (InvalidOperation, ValueError) as exc:
            raise ValueError(f"invalid decimal amount: {amount!r}") from exc
        minor = int((dec * 100).quantize(Decimal("1"), rounding=ROUND_HALF_UP))
        return cls(amount_minor=minor, currency=currency)

    def to_decimal(self) -> Decimal:
        return (Decimal(self.amount_minor) / Decimal(100)).quantize(Decimal("0.01"))

    def add(self, other: Self) -> Self:
        self._require_same_currency(other)
        return type(self)(
            amount_minor=self.amount_minor + other.amount_minor, currency=self.currency
        )

    def subtract(self, other: Self) -> Self:
        self._require_same_currency(other)
        return type(self)(
            amount_minor=self.amount_minor - other.amount_minor, currency=self.currency
        )

    def _require_same_currency(self, other: Self) -> None:
        if self.currency != other.currency:
            raise ValueError(f"cannot combine {self.currency} with {other.currency}")

    def __str__(self) -> str:
        return f"{self.to_decimal()} {self.currency}"
