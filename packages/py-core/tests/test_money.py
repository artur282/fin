from decimal import Decimal

import pytest

from py_core.money import Money


def test_money_uses_minor_units() -> None:
    value = Money.from_decimal("12.34", "eur")
    assert value.amount_minor == 1234
    assert value.currency == "EUR"
    assert value.to_decimal() == Decimal("12.34")


def test_money_adds_and_subtracts_same_currency() -> None:
    a = Money.from_decimal("10.00", "EUR")
    b = Money.from_decimal("2.50", "EUR")
    assert a.add(b).amount_minor == 1250
    assert a.subtract(b).amount_minor == 750


def test_money_rejects_mixed_currencies() -> None:
    with pytest.raises(ValueError, match="cannot combine"):
        Money(amount_minor=100, currency="EUR").add(Money(amount_minor=100, currency="USD"))


def test_money_rejects_invalid_currency() -> None:
    with pytest.raises(ValueError):
        Money(amount_minor=100, currency="EURO")


def test_money_rounds_half_up() -> None:
    assert Money.from_decimal("1.005", "USD").amount_minor == 101
