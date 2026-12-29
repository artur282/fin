package com.artur282.fin.ui.reports

import com.artur282.fin.data.api.CategoryTotalDto
import com.artur282.fin.data.api.ForecastMonthDto
import com.artur282.fin.data.api.MonthlyReportDto
import com.artur282.fin.ui.components.SenalBarSpec
import com.artur282.fin.ui.components.senalMeterFraction
import kotlin.math.abs

// Pure chart-data helpers shared by Reports and Forecast. They build Señal
// chart specs from the existing DTOs without touching ViewModel contracts.

private val COMPACT_MONTHS = listOf(
    "Jan", "Feb", "Mar", "Apr", "May", "Jun",
    "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
)

/** Three signed cashflow bars for a monthly report: income, expenses, net. */
fun monthlyCashflowBars(report: MonthlyReportDto): List<SenalBarSpec> = listOf(
    SenalBarSpec(label = "Income", value = report.incomeMinor),
    SenalBarSpec(label = "Expenses", value = -report.expensesMinor),
    SenalBarSpec(label = "Net", value = report.netMinor),
)

/** Each category's share of the largest category amount, clamped to 0..1. */
fun categoryShareFractions(categories: List<CategoryTotalDto>): List<Float> {
    val maxAmount = categories.maxOfOrNull { abs(it.amountMinor) } ?: 0L
    return categories.map { senalMeterFraction(it.amountMinor, maxAmount) }
}

/** Projected net bars for the forecast months, labelled with compact month names. */
fun forecastNetBars(months: List<ForecastMonthDto>): List<SenalBarSpec> =
    months.map { month ->
        SenalBarSpec(label = compactMonthLabel(month.month), value = month.expectedNetMinor)
    }

/** Converts "YYYY-MM" into a three-letter month label; other shapes pass through. */
fun compactMonthLabel(month: String): String {
    val parts = month.trim().split("-")
    if (parts.size != 2) return month
    val monthNumber = parts[1].toIntOrNull() ?: return month
    if (monthNumber !in 1..12) return month
    return COMPACT_MONTHS[monthNumber - 1]
}
