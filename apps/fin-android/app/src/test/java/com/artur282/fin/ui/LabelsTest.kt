package com.artur282.fin.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LabelsTest {

    @Test
    fun excludedCountNamesTheCurrencyFilterInsteadOfTransfers() {
        assertEquals("3 transactions in other currencies excluded", excludedTransactionsLabel(3))
        assertEquals("1 transactions in other currencies excluded", excludedTransactionsLabel(1))
    }

    @Test
    fun minorUnitPreviewShowsTheFormattedAmount() {
        assertEquals("= -€12.50", minorUnitPreview("-1250", "EUR"))
        assertEquals("= +€12.50", minorUnitPreview(" 1250 ", "eur"))
        assertEquals("= $1,000.00", minorUnitPreview("100000", "USD", signed = false))
        assertEquals("= -$15.63", minorUnitPreview("-1563", "USD"))
    }

    @Test
    fun minorUnitPreviewIgnoresInvalidInput() {
        assertEquals(null, minorUnitPreview("", "EUR"))
        assertEquals(null, minorUnitPreview("12.50", "EUR"))
        assertEquals(null, minorUnitPreview("abc", "EUR"))
        assertEquals(null, minorUnitPreview("1250", "TOOLONGCODE1"))
    }
}
