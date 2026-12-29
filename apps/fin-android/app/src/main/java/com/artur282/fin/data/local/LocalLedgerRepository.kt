package com.artur282.fin.data.local

import com.artur282.fin.data.LedgerReader
import com.artur282.fin.data.api.AccountBalanceDto
import com.artur282.fin.data.api.AppliedFxRateDto
import com.artur282.fin.data.api.BudgetStatusDto
import com.artur282.fin.data.api.CategoryTotalDto
import com.artur282.fin.data.api.CounterpartyTotalDto
import com.artur282.fin.data.api.MonthlyReportDto
import com.artur282.fin.data.api.SubscriptionSummaryDto
import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.TransactionEntity
import com.artur282.fin.domain.ConversionTracker
import com.artur282.fin.domain.FxResolver
import com.artur282.fin.domain.RateQuote
import com.artur282.fin.domain.ResolvedRate
import java.time.LocalDate
import java.util.Locale

/**
 * Room-backed reads for local mode (S4, S5, S6, S4 FX parity).
 *
 * The formulas, currency resolution, labels and error messages mirror
 * apps/fin-api/src/fin_api/services/reports.py, budgets.py, periods.py and
 * fx.py. Foreign-currency rows convert with the latest rate on or before each
 * transaction date (direct pair then reciprocal), integer-only; rows with no
 * resolvable rate stay excluded exactly like the server.
 */
class LocalLedgerRepository(
    private val store: LocalStore,
    private val baseCurrency: () -> String = { LocalProfile.DEFAULT_BASE_CURRENCY },
    private val today: () -> LocalDate = { LocalDate.now() },
) : LedgerReader {

    override suspend fun accountBalances(): List<AccountBalanceDto> = balances()

    /** Local GET /v1/accounts/balances: created_at, id order; archived off by default. */
    suspend fun balances(includeArchived: Boolean = false): List<AccountBalanceDto> {
        val byAccount = store.allTransactions().groupBy { it.accountId }
        return store.allAccounts()
            .filter { includeArchived || it.archivedAt == null }
            .map { account ->
                val total = byAccount[account.id].orEmpty().sumOf { it.amountMinor }
                AccountBalanceDto(
                    accountId = account.id,
                    name = account.name,
                    currency = account.currency,
                    balanceMinor = account.openingBalanceMinor + total,
                )
            }
    }

    override suspend fun monthlyReport(month: String?, currency: String?): MonthlyReportDto =
        report(month, currency)

    /**
     * Local GET /v1/reports/monthly. [month] is YYYY-MM; null means this month.
     * [currency] null means the profile base currency.
     */
    suspend fun report(month: String? = null, currency: String? = null): MonthlyReportDto {
        val monthStart = resolveMonth(month)
        val target = resolveCurrency(currency)
        val start = monthStart.toString()
        val end = LocalPeriods.addMonths(monthStart, 1).toString()

        val categories = store.allCategories().associate { it.id to it.name }
        val resolver = resolver()
        val tracker = ConversionTracker()
        val inMonth = store.allTransactions().filter {
            it.date >= start && it.date < end && it.transferId == null
        }
        val nativeRows = inMonth.filter { it.currency == target }
        val nativeExpenses = nativeRows.filter { it.amountMinor < 0 }

        var income = nativeRows.filter { it.amountMinor > 0 }.sumOf { it.amountMinor }
        var expenses = nativeExpenses.sumOf { -it.amountMinor }

        val categoryTotals = LinkedHashMap<CategoryKey, Long>()
        nativeExpenses.forEach { row ->
            val name = row.categoryId?.let { categories[it] } ?: UNCATEGORIZED
            val key = CategoryKey(row.categoryId, name)
            categoryTotals[key] = (categoryTotals[key] ?: 0L) + (-row.amountMinor)
        }
        val counterpartyTotals = LinkedHashMap<String, Long>()
        nativeExpenses.forEach { row ->
            val label = row.counterparty?.takeIf { it.isNotEmpty() } ?: UNKNOWN
            counterpartyTotals[label] = (counterpartyTotals[label] ?: 0L) + (-row.amountMinor)
        }

        val foreignRows = inMonth.filter { it.currency != target }
        for (row in foreignRows) {
            val converted = resolver.convert(
                row.amountMinor,
                row.currency,
                target,
                LocalDate.parse(row.date),
            )
            if (converted == null) {
                tracker.recordExcluded()
                continue
            }
            val (amount, rate) = converted
            tracker.recordConversion(rate)
            if (amount > 0) {
                income += amount
                continue
            }
            if (amount < 0) {
                expenses += -amount
                val name = row.categoryId?.let { categories[it] } ?: UNCATEGORIZED
                val key = CategoryKey(row.categoryId, name)
                categoryTotals[key] = (categoryTotals[key] ?: 0L) + (-amount)
                val label = row.counterparty?.takeIf { it.isNotEmpty() } ?: UNKNOWN
                counterpartyTotals[label] = (counterpartyTotals[label] ?: 0L) + (-amount)
            }
        }

        val topCategories = categoryTotals.entries
            .map { (key, amount) ->
                CategoryTotalDto(
                    categoryId = key.categoryId,
                    name = key.name,
                    amountMinor = amount,
                )
            }
            .sortedWith(
                compareByDescending<CategoryTotalDto> { it.amountMinor }.thenBy { it.name },
            )
            .take(TOP_LIMIT)

        val topCounterparties = counterpartyTotals.entries
            .map { (label, amount) ->
                CounterpartyTotalDto(counterparty = label, amountMinor = amount)
            }
            .sortedWith(
                compareByDescending<CounterpartyTotalDto> { it.amountMinor }
                    .thenBy { it.counterparty },
            )
            .take(TOP_LIMIT)

        val activeSubscriptions = store.allSubscriptions().filter {
            it.status in ACTIVE_SUBSCRIPTION_STATUSES
        }
        var subscriptionCount = 0
        var subscriptionMonthly = 0L
        for (subscription in activeSubscriptions) {
            var amount = subscription.amountMinor
            if (subscription.currency != target) {
                val converted = resolver.convert(
                    subscription.amountMinor,
                    subscription.currency,
                    target,
                    monthStart,
                )
                if (converted == null) continue
                amount = converted.first
                // A subscription conversion contributes its rate, not a
                // converted transaction count, like reports.py.
                tracker.recordRate(converted.second)
            }
            subscriptionCount += 1
            subscriptionMonthly += normalizedMonthlyMinor(amount, subscription.cadence)
        }

        val appliedRates = tracker.appliedRates().map { it.toDto() }
        val note = if (tracker.converted > 0 || appliedRates.isNotEmpty()) {
            "Converted ${tracker.converted} transactions to $target using FX rates; " +
                "${tracker.excluded} transactions in other currencies are excluded because " +
                "no FX rate applies."
        } else {
            "Only $target transactions are included; ${tracker.excluded} transactions in " +
                "other currencies are excluded because v1 has no FX conversion."
        }

        return MonthlyReportDto(
            month = LocalPeriods.monthLabel(monthStart),
            currency = target,
            incomeMinor = income,
            expensesMinor = expenses,
            netMinor = income - expenses,
            topCategories = topCategories,
            topCounterparties = topCounterparties,
            subscriptions = SubscriptionSummaryDto(
                count = subscriptionCount,
                monthlyMinor = subscriptionMonthly,
            ),
            budgetVariance = budgetStatusFor(monthStart).filter { it.currency == target },
            excludedTransactions = tracker.excluded,
            note = note,
            convertedTransactions = tracker.converted,
            appliedRates = appliedRates,
        )
    }

    /** Local GET /v1/budgets/status. [period] null returns every budget. */
    suspend fun budgetStatus(month: String? = null, period: String? = null): List<BudgetStatusDto> =
        budgetStatusFor(resolveMonth(month), period)

    private suspend fun budgetStatusFor(
        month: LocalDate,
        period: String? = null,
    ): List<BudgetStatusDto> {
        val categories = store.activeCategories()
        val byId = categories.associateBy { it.id }
        val children = categories.groupBy { it.parentId }
        val expenses = store.allTransactions().filter {
            it.amountMinor < 0 && it.transferId == null
        }
        val resolver = resolver()

        return store.allBudgets()
            .filter { period == null || it.period == period }
            .map { budget ->
                val tracker = ConversionTracker()
                val startsEnds: Pair<String, String>
                val windows: List<Pair<LocalDate, LocalDate>>
                if (budget.period == "week") {
                    val (monthStart, monthEnd) = LocalPeriods.periodBounds("month", month)
                    val list = mutableListOf<Pair<LocalDate, LocalDate>>()
                    var cursor = monthStart
                    while (cursor < monthEnd) {
                        val windowEnd = minOf(cursor.plusDays(7), monthEnd)
                        list.add(cursor to windowEnd)
                        cursor = windowEnd
                    }
                    windows = list
                    startsEnds = monthStart.toString() to monthEnd.toString()
                } else {
                    val bounds = LocalPeriods.periodBounds(budget.period, month)
                    windows = listOf(bounds)
                    startsEnds = bounds.first.toString() to bounds.second.toString()
                }
                val subtree = budget.categoryId?.let { collectSubtree(it, children) }
                var spent = 0L
                for ((startDate, endDate) in windows) {
                    val windowStart = startDate.toString()
                    val windowEnd = endDate.toString()
                    val inWindow = expenses.asSequence()
                        .filter { it.date >= windowStart && it.date < windowEnd }
                        .filter { row ->
                            val categoryId = row.categoryId
                            subtree == null || (categoryId != null && subtree.contains(categoryId))
                        }
                        .toList()
                    spent += inWindow
                        .filter { it.currency == budget.currency }
                        .sumOf { -it.amountMinor }
                    for (row in inWindow) {
                        if (row.currency == budget.currency) continue
                        val converted = resolver.convert(
                            row.amountMinor,
                            row.currency,
                            budget.currency,
                            LocalDate.parse(row.date),
                        )
                        if (converted == null) {
                            tracker.recordExcluded()
                            continue
                        }
                        val (amount, rate) = converted
                        tracker.recordConversion(rate)
                        spent += -amount
                    }
                }
                val (windowStart, windowEnd) = startsEnds
                val remaining = budget.amountMinor - spent
                val percent = if (budget.amountMinor != 0L) {
                    Math.floorDiv(spent * 100, budget.amountMinor).toInt()
                } else {
                    0
                }
                BudgetStatusDto(
                    budgetId = budget.id,
                    categoryId = budget.categoryId,
                    categoryName = budget.categoryId?.let { byId[it]?.name },
                    currency = budget.currency,
                    period = budget.period,
                    windowStart = windowStart,
                    windowEnd = windowEnd,
                    amountMinor = budget.amountMinor,
                    spentMinor = spent,
                    remainingMinor = remaining,
                    percent = percent,
                    alert = when {
                        spent > budget.amountMinor -> ALERT_OVER
                        percent >= WARNING_PERCENT -> ALERT_WARNING
                        else -> ALERT_OK
                    },
                    convertedTransactions = tracker.converted,
                    excludedTransactions = tracker.excluded,
                    appliedRates = tracker.appliedRates().map { it.toDto() },
                )
            }
    }

    /** The budget category plus every active descendant, like category_subtree. */
    private fun collectSubtree(
        root: String,
        children: Map<String?, List<CategoryEntity>>,
    ): Set<String> {
        val result = mutableSetOf(root)
        val stack = mutableListOf(root)
        while (stack.isNotEmpty()) {
            val current = stack.removeAt(stack.lastIndex)
            children[current].orEmpty().forEach { child ->
                if (result.add(child.id)) stack.add(child.id)
            }
        }
        return result
    }

    private fun resolveMonth(month: String?): LocalDate =
        if (month.isNullOrBlank()) today().withDayOfMonth(1) else LocalPeriods.parseMonth(month)

    private fun resolveCurrency(currency: String?): String {
        val raw = currency ?: baseCurrency()
        val normalized = raw.trim().uppercase(Locale.ROOT)
        if (normalized.length !in 3..10 || !normalized.all { it in 'A'..'Z' || it in '0'..'9' }) {
            throw IllegalArgumentException(INVALID_CURRENCY)
        }
        return normalized
    }

    private suspend fun resolver(): FxResolver = FxResolver(
        store.allFxRates().map { row ->
            RateQuote(
                fromCurrency = row.fromCurrency,
                toCurrency = row.toCurrency,
                rateDate = LocalDate.parse(row.rateDate),
                rateMicros = row.rateMicros,
            )
        },
    )

    private data class CategoryKey(val categoryId: String?, val name: String)

    private companion object {
        const val TOP_LIMIT = 5
        const val WARNING_PERCENT = 80
        const val UNCATEGORIZED = "Uncategorized"
        const val UNKNOWN = "Unknown"
        const val ALERT_OVER = "over"
        const val ALERT_WARNING = "warning"
        const val ALERT_OK = "ok"
        const val INVALID_CURRENCY = "currency must be a 3-10 character uppercase code"
        val ACTIVE_SUBSCRIPTION_STATUSES = setOf("detected", "confirmed")
    }
}

private fun ResolvedRate.toDto() = AppliedFxRateDto(
    fromCurrency = fromCurrency,
    toCurrency = toCurrency,
    rateDate = rateDate.toString(),
    rateMicros = rateMicros,
    reciprocal = reciprocal,
)

/**
 * Monthly normalization copied from reports.py: weekly *52//12, quarterly //3,
 * yearly //12, anything else (monthly) as-is. floorDiv keeps Python's floor
 * division for negative amounts.
 */
internal fun normalizedMonthlyMinor(amountMinor: Long, cadence: String): Long = when (cadence) {
    "weekly" -> Math.floorDiv(amountMinor * 52, 12L)
    "quarterly" -> Math.floorDiv(amountMinor, 3L)
    "yearly" -> Math.floorDiv(amountMinor, 12L)
    else -> amountMinor
}
