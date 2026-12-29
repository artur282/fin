package com.artur282.fin.data.local

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Local mirror of apps/fin-api/src/fin_api/services/periods.py. Months are the
 * first day; windows are half-open [start, end).
 */
internal object LocalPeriods {

    /** yyyy-MM: the exact shape of the server's month_label, not a prose label. */
    private val MONTH_LABEL = DateTimeFormatter.ofPattern("yyyy-MM", Locale.ROOT)

    /** Parses YYYY-MM into its first day. Mirrors the server's two error messages. */
    fun parseMonth(value: String): LocalDate {
        val malformed = IllegalArgumentException("month must use YYYY-MM")
        val parts = value.split("-")
        if (parts.size != 2) throw malformed
        val year = parts[0].toIntOrNull() ?: throw malformed
        val month = parts[1].toIntOrNull() ?: throw malformed
        if (year !in 1900..2100 || month !in 1..12) {
            throw IllegalArgumentException("month must use YYYY-MM between 1900-01 and 2100-12")
        }
        return LocalDate.of(year, month, 1)
    }

    fun addMonths(start: LocalDate, months: Int): LocalDate =
        LocalDate.of(start.year, start.monthValue, 1).plusMonths(months.toLong())

    fun monthBounds(month: LocalDate): Pair<LocalDate, LocalDate> = month to addMonths(month, 1)

    fun periodBounds(period: String, month: LocalDate): Pair<LocalDate, LocalDate> = when (period) {
        "week" -> month to month.plusDays(7)
        "month" -> monthBounds(month)
        "quarter" -> {
            val start = LocalDate.of(month.year, ((month.monthValue - 1) / 3) * 3 + 1, 1)
            start to addMonths(start, 3)
        }
        "year" -> {
            val start = LocalDate.of(month.year, 1, 1)
            start to addMonths(start, 12)
        }
        else -> throw IllegalArgumentException("period must be week, month, quarter or year")
    }

    /** Same value the API returns in MonthlyReport.month, e.g. 2026-12. */
    fun monthLabel(month: LocalDate): String = MONTH_LABEL.format(month)
}