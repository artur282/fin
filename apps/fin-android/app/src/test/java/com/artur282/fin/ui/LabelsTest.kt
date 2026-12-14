package com.artur282.fin.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LabelsTest {

    @Test
    fun excludedCountNamesTheCurrencyFilterInsteadOfTransfers() {
        assertEquals("3 transactions in other currencies excluded", excludedTransactionsLabel(3))
        assertEquals("1 transactions in other currencies excluded", excludedTransactionsLabel(1))
    }
}
