package com.artur282.fin.data.local

import org.junit.Assert.assertEquals
import org.junit.Test

class BackupSummaryTest {

    @Test
    fun pluralisesCategoriesAndKeepsTheRestReadable() {
        val summary = BackupCounts(
            accounts = 2,
            categories = 7,
            transactions = 1,
            fxRates = 2,
        ).summary()
        assertEquals(
            "2 accounts, 7 categories, 1 transaction, 0 subscriptions, 0 budgets, " +
                "0 goals, 2 fx rates",
            summary,
        )
    }

    @Test
    fun singularFormsAreUsedForOne() {
        val summary = BackupCounts(accounts = 1, categories = 1, fxRates = 1).summary()
        assertEquals(
            "1 account, 1 category, 0 transactions, 0 subscriptions, 0 budgets, " +
                "0 goals, 1 fx rate",
            summary,
        )
    }
}
