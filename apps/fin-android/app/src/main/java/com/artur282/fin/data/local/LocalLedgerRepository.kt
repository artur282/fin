package com.artur282.fin.data.local

import com.artur282.fin.data.LedgerReader
import com.artur282.fin.data.api.AccountBalanceDto
import com.artur282.fin.data.api.BudgetStatusDto
import com.artur282.fin.data.api.CategoryTotalDto
import com.artur282.fin.data.api.CounterpartyTotalDto
import com.artur282.fin.data.api.MonthlyReportDto
import com.artur282.fin.data.api.SubscriptionSummaryDto
import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.LocalStore
import java.time.LocalDate
import java.util.Locale

/**
 * Room-backed reads for local mode (S4, S5, S6).
 *
 * The formulas, currency filter, labels and error messages are copies of
 * apps/fin-api/src/fin_api/services/reports.py, budgets.py and periods.py. No
 * FX conversion: only the base currency counts and the rest is reported as
 * excluded, exactly like v1 on the server.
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

    override suspend fun monthlyReport(month: String?): MonthlyReportDto = report(month)

    /** Local GET /v1/reports/monthly. [month] is YYYY-MM; null means this month. */
    suspend fun report(month: String? = null): MonthlyReportDto {
        val monthStart = resolveMonth(month)
        val currency = baseCurrency().trim().uppercase(Locale.ROOT)
        val start = monthStart.toString()
        val end = LocalPeriods.addMonths(monthStart, 1).toString()

        val categories = store.allCategories().associate { it.id to it.name }
        val inMonth = store.allTransactions().filter { it.date >= start && it.date < end }
        val inCurrency = inMonth.filter { it.currency == currency }
        val expenses = inCurrency.filter { it.amountMinor < 0 }

        val income = inCurrency.filter { it.amountMinor > 0 }.sumOf { it.amountMinor }
        val spent = expenses.sumOf { -it.amountMinor }
        val excluded = inMonth.count { it.currency != currency }
        val subscriptions = store.allSubscriptions().filter {
            it.currency == currency && it.status in ACTIVE_SUBSCRIPTION_STATUSES
        }

        return MonthlyReportDto(
            month = LocalPeriods.monthLabel(monthStart),
            currency = currency,
            incomeMinor = income,
            expensesMinor = spent,
            netMinor = income - spent,
            topCategories = topCategories(expenses, categories),
            topCounterparties = topCounterparties(expenses),
            subscriptions = SubscriptionSummaryDto(
                count = subscriptions.size,
                monthlyMinor = subscriptions.sumOf {
                    normalizedMonthlyMinor(it.amountMinor, it.cadence)
                },
            ),
            budgetVariance = budgetStatusFor(monthStart).filter { it.currency == currency },
            excludedTransactions = excluded,
            note = "Only $currency transactions are included; $excluded transactions in other " +
                "currencies are excluded because v1 has no FX conversion.",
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
        val expenses = store.allTransactions().filter { it.amountMinor < 0 }

        return store.allBudgets()
            .filter { period == null || it.period == period }
            .map { budget ->
                val (start, end) = LocalPeriods.periodBounds(budget.period, month)
                val windowStart = start.toString()
                val windowEnd = end.toString()
                val subtree = budget.categoryId?.let { collectSubtree(it, children) }
                val spent = expenses.asSequence()
                    .filter { it.currency == budget.currency }
                    .filter { it.date >= windowStart && it.date < windowEnd }
                    .filter { row ->
                        val categoryId = row.categoryId
                        subtree == null || (categoryId != null && subtree.contains(categoryId))
                    }
                    .sumOf { -it.amountMinor }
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
                )
            }
    }

    private fun topCategories(
        expenses: List<com.artur282.fin.data.db.TransactionEntity>,
        categories: Map<String, String>,
    ): List<CategoryTotalDto> = expenses
        .groupBy { it.categoryId }
        .map { (categoryId, rows) ->
            CategoryTotalDto(
                categoryId = categoryId,
                name = categoryId?.let { categories[it] } ?: UNCATEGORIZED,
                amountMinor = rows.sumOf { -it.amountMinor },
            )
        }
        .sortedWith(
            compareByDescending<CategoryTotalDto> { it.amountMinor }.thenBy { it.name },
        )
        .take(TOP_LIMIT)

    private fun topCounterparties(
        expenses: List<com.artur282.fin.data.db.TransactionEntity>,
    ): List<CounterpartyTotalDto> = expenses
        .groupBy { it.counterparty?.takeIf { name -> name.isNotEmpty() } ?: UNKNOWN }
        .map { (counterparty, rows) ->
            CounterpartyTotalDto(
                counterparty = counterparty,
                amountMinor = rows.sumOf { -it.amountMinor },
            )
        }
        .sortedWith(
            compareByDescending<CounterpartyTotalDto> { it.amountMinor }
                .thenBy { it.counterparty },
        )
        .take(TOP_LIMIT)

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

    private companion object {
        const val TOP_LIMIT = 5
        const val WARNING_PERCENT = 80
        const val UNCATEGORIZED = "Uncategorized"
        const val UNKNOWN = "Unknown"
        const val ALERT_OVER = "over"
        const val ALERT_WARNING = "warning"
        const val ALERT_OK = "ok"
        val ACTIVE_SUBSCRIPTION_STATUSES = setOf("detected", "confirmed")
    }
}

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