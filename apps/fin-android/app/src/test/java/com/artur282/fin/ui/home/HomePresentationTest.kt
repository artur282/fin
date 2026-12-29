package com.artur282.fin.ui.home

import com.artur282.fin.data.api.AccountBalanceDto
import com.artur282.fin.data.api.MonthlyReportDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomePresentationTest {

    @Test
    fun homeFailedWithoutDataOnlyWithErrorAndNoData() {
        val report = MonthlyReportDto(
            month = "2026-12",
            currency = "EUR",
            incomeMinor = 0,
            expensesMinor = 0,
            netMinor = 0,
        )

        assertTrue(homeFailedWithoutData("boom", emptyList(), null))
        assertFalse(homeFailedWithoutData(null, emptyList(), null))
        assertFalse(homeFailedWithoutData("boom", listOf(balance("a1", "EUR", 100)), null))
        assertFalse(homeFailedWithoutData("boom", emptyList(), report))
    }

    private fun balance(id: String, currency: String, minor: Long) =
        AccountBalanceDto(accountId = id, name = "Account $id", currency = currency, balanceMinor = minor)

    @Test
    fun balanceTotalsIsEmptyForNoBalances() {
        assertEquals(emptyMap<String, Long>(), balanceTotals(emptyList()))
    }

    @Test
    fun balanceTotalsKeepsSingleCurrency() {
        val totals = balanceTotals(listOf(balance("a1", "EUR", 12345)))

        assertEquals(mapOf("EUR" to 12345L), totals)
    }

    @Test
    fun balanceTotalsSumsBalancesOfTheSameCurrency() {
        val totals = balanceTotals(
            listOf(
                balance("a1", "EUR", 10000),
                balance("a2", "EUR", 2550),
                balance("a3", "EUR", -500),
            ),
        )

        assertEquals(mapOf("EUR" to 12050L), totals)
    }

    @Test
    fun balanceTotalsGroupsAndSortsMixedCurrenciesCaseInsensitively() {
        val totals = balanceTotals(
            listOf(
                balance("a1", "usd", 100),
                balance("a2", "EUR", 200),
                balance("a3", "Usd", 50),
                balance("a4", "gbp", 300),
            ),
        )

        assertEquals(listOf("EUR", "GBP", "USD"), totals.keys.toList())
        assertEquals(150L, totals["USD"])
        assertEquals(200L, totals["EUR"])
        assertEquals(300L, totals["GBP"])
        assertTrue(totals.keys.all { it == it.uppercase() })
    }

    @Test
    fun balanceTotalsPreservesNegativeValues() {
        val totals = balanceTotals(
            listOf(
                balance("a1", "USD", -10000),
                balance("a2", "USD", 2500),
                balance("a3", "EUR", -75),
            ),
        )

        assertEquals(-7500L, totals["USD"])
        assertEquals(-75L, totals["EUR"])
    }

    @Test
    fun monthStatsFormatsSignedValuesAndTones() {
        val report = MonthlyReportDto(
            month = "2026-12",
            currency = "EUR",
            incomeMinor = 250000,
            expensesMinor = 120050,
            netMinor = 129950,
        )

        val stats = monthStats(report)

        assertEquals(listOf("Income", "Expenses", "Net"), stats.map { it.label })
        assertEquals(listOf("+€2,500.00", "-€1,200.50", "+€1,299.50"), stats.map { it.value })
        assertEquals(
            listOf(MonthStatTone.Positive, MonthStatTone.Signal, MonthStatTone.Positive),
            stats.map { it.tone },
        )
    }

    @Test
    fun accountMonogramUsesFirstLetterOrDot() {
        assertEquals("E", accountMonogram("Efectivo"))
        assertEquals("C", accountMonogram("  cash"))
        assertEquals("•", accountMonogram(""))
        assertEquals("•", accountMonogram("   "))
    }

    @Test
    fun monthStatsUsesSignalToneForNegativeNet() {
        val report = MonthlyReportDto(
            month = "2026-12",
            currency = "USD",
            incomeMinor = 10000,
            expensesMinor = 25000,
            netMinor = -15000,
        )

        val net = monthStats(report).last()

        assertEquals("-$150.00", net.value)
        assertEquals(MonthStatTone.Signal, net.tone)
    }
}
