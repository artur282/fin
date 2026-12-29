package com.artur282.fin.ui.reports

import com.artur282.fin.data.api.CategoryTotalDto
import com.artur282.fin.data.api.ForecastMonthDto
import com.artur282.fin.data.api.MonthlyReportDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportsChartsTest {

    private fun assertNear(expected: Float, actual: Float, delta: Float = 0.0001f) {
        assertEquals(expected.toDouble(), actual.toDouble(), delta.toDouble())
    }

    @Test
    fun monthlyCashflowBarsMapIncomeExpensesAndNet() {
        val report = MonthlyReportDto(
            month = "2026-12",
            currency = "EUR",
            incomeMinor = 500_000,
            expensesMinor = 320_000,
            netMinor = 180_000,
        )
        val bars = monthlyCashflowBars(report)
        assertEquals(listOf("Income", "Expenses", "Net"), bars.map { it.label })
        assertEquals(listOf(500_000L, -320_000L, 180_000L), bars.map { it.value })
    }

    @Test
    fun monthlyCashflowBarsHandleNegativeNet() {
        val report = MonthlyReportDto(
            month = "2026-12",
            currency = "EUR",
            incomeMinor = 100_000,
            expensesMinor = 150_000,
            netMinor = -50_000,
        )
        assertEquals(-50_000L, monthlyCashflowBars(report).last().value)
    }

    @Test
    fun categoryShareFractionsScaleToLargestAmount() {
        val categories = listOf(
            CategoryTotalDto(categoryId = "a", name = "Food", amountMinor = 40_000),
            CategoryTotalDto(categoryId = "b", name = "Rent", amountMinor = 100_000),
            CategoryTotalDto(categoryId = "c", name = "Fun", amountMinor = 0),
        )
        val fractions = categoryShareFractions(categories)
        assertEquals(3, fractions.size)
        assertNear(0.4f, fractions[0])
        assertNear(1f, fractions[1])
        assertNear(0f, fractions[2])
    }

    @Test
    fun categoryShareFractionsHandleEmptyList() {
        assertTrue(categoryShareFractions(emptyList()).isEmpty())
    }

    @Test
    fun forecastNetBarsUseExpectedNetAndCompactMonthLabels() {
        val months = listOf(
            ForecastMonthDto(
                month = "2026-01",
                expectedIncomeMinor = 300_000,
                expectedExpensesMinor = 200_000,
                expectedNetMinor = 100_000,
            ),
            ForecastMonthDto(
                month = "2026-02",
                expectedIncomeMinor = 200_000,
                expectedExpensesMinor = 250_000,
                expectedNetMinor = -50_000,
            ),
        )
        val bars = forecastNetBars(months)
        assertEquals(listOf("Jan", "Feb"), bars.map { it.label })
        assertEquals(listOf(100_000L, -50_000L), bars.map { it.value })
    }

    @Test
    fun compactMonthLabelFallsBackForUnexpectedShapes() {
        assertEquals("Dec", compactMonthLabel("2026-12"))
        assertEquals("2026-13", compactMonthLabel("2026-13"))
        assertEquals("not-a-month", compactMonthLabel("not-a-month"))
        assertEquals("2026-xx", compactMonthLabel("2026-xx"))
    }
}
