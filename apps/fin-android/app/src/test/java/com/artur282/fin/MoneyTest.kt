package com.artur282.fin

import com.artur282.fin.domain.Money
import org.junit.Assert.assertEquals
import org.junit.Test

class MoneyTest {

    @Test
    fun formatsZero() {
        assertEquals("$0.00", Money.format(0, "USD"))
    }

    @Test
    fun groupsThousandsAndCents() {
        assertEquals("$1,234.56", Money.format(123_456, "USD"))
    }

    @Test
    fun keepsTheSignBeforeTheSymbol() {
        assertEquals("-$1,234.56", Money.format(-123_456, "USD"))
    }

    @Test
    fun padsCents() {
        assertEquals("$0.01", Money.format(1, "ARS"))
        assertEquals("€0.99", Money.format(99, "eur"))
    }

    @Test
    fun groupsLargeAmounts() {
        assertEquals("$1,000,000,000.00", Money.format(100_000_000_000, "USD"))
        assertEquals("1,234,567", Money.grouped(1_234_567))
        assertEquals("999", Money.grouped(999))
    }

    @Test
    fun fallsBackToTheCurrencyCode() {
        assertEquals("XYZ 123.45", Money.format(12_345, "XYZ"))
    }

    @Test
    fun formatsSignedDeltas() {
        assertEquals("+$2.50", Money.signed(250, "USD"))
        assertEquals("-$2.50", Money.signed(-250, "USD"))
        assertEquals("+$0.00", Money.signed(0, "USD"))
    }
}
