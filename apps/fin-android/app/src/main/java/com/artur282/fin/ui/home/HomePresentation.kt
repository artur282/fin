package com.artur282.fin.ui.home

import com.artur282.fin.data.api.AccountBalanceDto
import com.artur282.fin.data.api.MonthlyReportDto
import com.artur282.fin.domain.Money
import java.util.Locale

/**
 * Pure Home presentation helpers. Kept free of Compose so they can be covered
 * by plain JVM unit tests.
 */

/** Sums account balances per uppercase currency, sorted by currency code. */
internal fun balanceTotals(balances: List<AccountBalanceDto>): Map<String, Long> =
    balances
        .groupBy { it.currency.uppercase(Locale.ROOT) }
        .mapValues { (_, rows) -> rows.sumOf { it.balanceMinor } }
        .toSortedMap()

internal enum class MonthStatTone { Positive, Signal }

internal data class MonthStat(
    val label: String,
    val value: String,
    val tone: MonthStatTone,
)

/**
 * True when a load error arrived and there is no ledger data to show: the
 * Home screen then renders the error card only, never empty-state cards that
 * read as "no accounts / no report".
 */
internal fun homeFailedWithoutData(
    error: String?,
    balances: List<AccountBalanceDto>,
    report: MonthlyReportDto?,
): Boolean = error != null && balances.isEmpty() && report == null

/** First letter of a visible account name, for the row monogram plate. */
internal fun accountMonogram(name: String): String =
    name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "•"

/** Builds the three flat stat rows shown in the monthly overview card. */
internal fun monthStats(report: MonthlyReportDto): List<MonthStat> {
    val currency = report.currency
    return listOf(
        MonthStat(
            label = "Income",
            value = "+${Money.format(report.incomeMinor, currency)}",
            tone = MonthStatTone.Positive,
        ),
        MonthStat(
            label = "Expenses",
            value = "-${Money.format(report.expensesMinor, currency)}",
            tone = MonthStatTone.Signal,
        ),
        MonthStat(
            label = "Net",
            value = Money.signed(report.netMinor, currency),
            tone = if (report.netMinor >= 0) MonthStatTone.Positive else MonthStatTone.Signal,
        ),
    )
}
