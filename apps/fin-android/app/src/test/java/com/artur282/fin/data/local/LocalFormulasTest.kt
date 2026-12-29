package com.artur282.fin.data.local

import com.artur282.fin.data.api.BudgetStatusDto
import com.artur282.fin.data.api.CategoryTotalDto
import com.artur282.fin.data.api.MonthlyReportDto
import com.artur282.fin.data.api.SubscriptionSummaryDto
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.BudgetEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.FxRateEntity
import com.artur282.fin.data.db.GoalEntity
import com.artur282.fin.data.db.PlannedEventEntity
import com.artur282.fin.data.db.PlanningSettingsEntity
import com.artur282.fin.data.db.SubscriptionEntity
import com.artur282.fin.data.db.TransactionEntity
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for the local formulas. Expected values and strings mirror
 * apps/fin-api/src/fin_api/services/{reports,budgets,subscription_detection,
 * anomalies,summary,planning}.py and routes/planning.py for the same rows.
 */
class LocalFormulasTest {

    // --- forecast -----------------------------------------------------------

    @Test
    fun forecastAveragesTheLastThreeMonthsAndExpandsRenewals() {
        val today = LocalDate.of(2026, 12, 15)
        val transactions = listOf(
            tx("h1", 300_000, "2026-11-10"),
            tx("h2", -100_000, "2026-11-11"),
            tx("h3", 100_000, "2026-10-10"),
            tx("h4", -100_000, "2026-10-11"),
            tx("h5", 200_000, "2026-09-10"),
            tx("h6", -400_000, "2026-09-11"),
            tx("cur", 999_999, "2026-12-09"),
            tx("tr", -500_000, "2026-11-12", transferId = "transfer-1"),
        )
        val subscriptions = listOf(
            subscription(
                "sub-monthly",
                "Monthly",
                2_500,
                nextRenewal = "2026-12-05",
                status = "confirmed",
            ),
            subscription(
                "sub-weekly",
                "Weekly",
                500,
                cadence = "weekly",
                nextRenewal = "2026-11-28",
                status = "detected",
            ),
            subscription("sub-ignored", "Ignored", 99_999, nextRenewal = "2027-01-01", status = "ignored"),
            subscription(
                "sub-deleted",
                "Deleted",
                88_888,
                nextRenewal = "2027-01-01",
                status = "confirmed",
                deletedAt = "2026-12-01T00:00:00Z",
            ),
        )

        val forecast = LocalFormulas.forecast(3, "EUR", transactions, subscriptions, emptyList(), today)

        assertEquals("EUR", forecast.currency)
        assertEquals("average_of_last_3_months", forecast.method)
        assertEquals(3, forecast.basedOnMonths)
        assertEquals(listOf("2026-12", "2027-01", "2027-02"), forecast.months.map { it.month })
        for (month in forecast.months) {
            assertEquals(200_000L, month.expectedIncomeMinor)
            assertEquals(200_000L, month.expectedExpensesMinor)
            assertEquals(0L, month.expectedNetMinor)
            assertEquals(-200_000L, month.lowerMinor)
            assertEquals(200_000L, month.upperMinor)
        }
        val renewals = forecast.months.flatMap { it.renewals }
        val weekly = renewals.filter { it.merchant == "Weekly" }
        assertEquals(
            listOf(
                "2026-12-05", "2026-12-12", "2026-12-19", "2026-12-26",
                "2027-01-02", "2027-01-09", "2027-01-16", "2027-01-23", "2027-01-30",
                "2027-02-06", "2027-02-13", "2027-02-20", "2027-02-27",
            ),
            weekly.map { it.expectedDate },
        )
        assertTrue(weekly.all { it.amountMinor == 500L && it.subscriptionId == "sub-weekly" })
        val monthly = renewals.filter { it.merchant == "Monthly" }
        assertEquals(
            listOf("2026-12-05", "2027-01-05", "2027-02-05"),
            monthly.map { it.expectedDate },
        )
        assertTrue(monthly.all { it.amountMinor == 2_500L })
        // Same-day renewals order by merchant.
        assertEquals(
            listOf("Monthly", "Weekly", "Weekly", "Weekly", "Weekly"),
            forecast.months.first().renewals.map { it.merchant },
        )
        assertEquals(
            "Only EUR transactions are included; 0 transactions in other currencies are " +
                "excluded because no FX rate applies.",
            forecast.note,
        )
    }

    @Test
    fun forecastConvertsHistoryAndRenewalsAtTheirDatesAndTracksExcluded() {
        val today = LocalDate.of(2026, 12, 15)
        val transactions = listOf(
            tx("usd-inc", 200_000, "2026-11-10", currency = "USD"),
            tx("usd-exp", -100_000, "2026-11-11", currency = "USD"),
            tx("eur-inc", 10_000, "2026-11-12", currency = "EUR"),
            tx("ves-exp", -500, "2026-11-13", currency = "VES"),
            tx("ves-old", -700, "2026-10-10", currency = "VES"),
        )
        val fx = listOf(
            fx("r-old", "EUR", "USD", "2020-01-01", 2_000_000),
            fx("r-new", "EUR", "USD", "2026-12-11", 4_000_000),
        )
        val subscriptions = listOf(
            subscription("sub-usd", "DollarSub", 2_000, currency = "USD", nextRenewal = "2026-12-06", status = "confirmed"),
            subscription("sub-eur", "EuroSub", 1_000, currency = "EUR", nextRenewal = "2026-12-06", status = "confirmed"),
        )

        val forecast = LocalFormulas.forecast(3, "EUR", transactions, subscriptions, fx, today)

        assertEquals("average_of_last_3_months", forecast.method)
        assertEquals(1, forecast.basedOnMonths)
        val first = forecast.months.first()
        assertEquals(110_000L, first.expectedIncomeMinor)
        assertEquals(50_000L, first.expectedExpensesMinor)
        assertEquals(60_000L, first.expectedNetMinor)
        assertEquals(60_000L, first.lowerMinor)
        assertEquals(60_000L, first.upperMinor)
        assertEquals(2, forecast.convertedTransactions)
        assertEquals(2, forecast.excludedTransactions)
        assertEquals(
            listOf(
                "EUR" to "USD" to "2020-01-01" to 2_000_000L to true,
                "EUR" to "USD" to "2026-12-11" to 4_000_000L to true,
            ),
            forecast.appliedRates.map {
                it.fromCurrency to it.toCurrency to it.rateDate to it.rateMicros to it.reciprocal
            },
        )
        assertEquals(
            "Converted 2 transactions to EUR using FX rates; 2 transactions in other " +
                "currencies are excluded because no FX rate applies.",
            forecast.note,
        )
        val renewals = forecast.months.flatMap { it.renewals }
        val dollar = renewals.filter { it.merchant == "DollarSub" }
        assertEquals(listOf("2026-12-06", "2027-01-06", "2027-02-06"), dollar.map { it.expectedDate })
        assertEquals(listOf(1_000L, 500L, 500L), dollar.map { it.amountMinor })
        val euro = renewals.filter { it.merchant == "EuroSub" }
        assertEquals(listOf(1_000L, 1_000L, 1_000L), euro.map { it.amountMinor })
        // Renewal conversions record rates, not converted-transaction counts.
        assertEquals(2, forecast.convertedTransactions)
    }

    @Test
    fun forecastWithoutHistoryReturnsInsufficientHistoryAndValidatesInputs() {
        val today = LocalDate.of(2026, 12, 15)
        val transactions = listOf(tx("cur", 100_000, "2026-12-03"))
        val subscriptions = listOf(subscription("s1", "Netflix", 1_500))

        val forecast = LocalFormulas.forecast(6, "EUR", transactions, subscriptions, emptyList(), today)

        assertEquals("insufficient_history", forecast.method)
        assertEquals(0, forecast.basedOnMonths)
        assertEquals(6, forecast.months.size)
        assertEquals(
            listOf("2026-12", "2027-01", "2027-02", "2027-03", "2027-04", "2027-05"),
            forecast.months.map { it.month },
        )
        for (month in forecast.months) {
            assertEquals(0L, month.expectedIncomeMinor)
            assertEquals(0L, month.expectedExpensesMinor)
            assertEquals(0L, month.expectedNetMinor)
            assertEquals(0L, month.lowerMinor)
            assertEquals(0L, month.upperMinor)
            assertTrue(month.renewals.isEmpty())
        }

        for (months in listOf(2, 13)) {
            val failure = runCatching {
                LocalFormulas.forecast(months, "EUR", emptyList(), emptyList(), emptyList(), today)
            }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
            assertEquals("months must be between 3 and 12", failure?.message)
        }
        val badCurrency = runCatching {
            LocalFormulas.forecast(3, "eu", emptyList(), emptyList(), emptyList(), today)
        }.exceptionOrNull()
        assertTrue(badCurrency is IllegalArgumentException)
        assertEquals("currency must be a 3-10 character uppercase code", badCurrency?.message)
        assertEquals(
            "USD",
            LocalFormulas.forecast(3, " usd ", emptyList(), emptyList(), emptyList(), today).currency,
        )
    }

    // --- budget suggestions -------------------------------------------------

    @Test
    fun budgetSuggestionsAverageRecentBaseCurrencySpendingAndRoundUpToHundreds() {
        val today = LocalDate.of(2026, 12, 15)
        val categories = listOf(
            category("food", "Food"),
            category("transport", "Transport"),
            category("deleted", "Deleted", deletedAt = "2026-01-01T00:00:00Z"),
        )
        val budgets = listOf(
            budget("b1", "food", "month", "EUR", createdAt = "2026-01-01T00:00:00Z"),
            budget("b2", "food", "month", "USD"),
            budget("b3", "food", "year", "EUR"),
        )
        val transactions = listOf(
            tx("t1", -10_000, "2026-12-01", category = "food"),
            tx("t2", -5_000, "2026-11-01", category = "food"),
            tx("t3", -100_000, "2026-12-01", currency = "USD", category = "food"),
            tx("t4", -7_000, "2026-12-02", category = "food", transferId = "tr"),
            tx("t5", -3_000, "2026-12-03", category = "food", deletedAt = "2026-12-04T00:00:00Z"),
            tx("t6", -9_999, "2026-08-15", category = "food"),
            tx("t7", -1_000, "2026-11-05", category = "transport"),
            tx("t8", -2_000, "2026-12-05", category = "missing"),
            tx("t9", -2_000, "2026-12-05", category = "deleted"),
            tx("t10", 50_000, "2026-12-01", category = "food"),
        )

        val suggestions = LocalFormulas.budgetSuggestions(3, "EUR", transactions, categories, budgets, today)

        assertEquals(2, suggestions.size)
        val food = suggestions[0]
        assertEquals("food", food.categoryId)
        assertEquals("Food", food.categoryName)
        assertEquals("EUR", food.currency)
        assertEquals(3, food.monthsConsidered)
        assertEquals(2, food.monthsWithSpending)
        assertEquals(5_000L, food.averageMinor)
        assertEquals(5_000L, food.suggestedAmountMinor)
        assertEquals("b1", food.existingBudgetId)

        val transport = suggestions[1]
        assertEquals("transport", transport.categoryId)
        // (1000 + 1) // 3 = 333, rounded up to the next 100 minor units.
        assertEquals(1, transport.monthsWithSpending)
        assertEquals(333L, transport.averageMinor)
        assertEquals(400L, transport.suggestedAmountMinor)
        assertNull(transport.existingBudgetId)

        val oneMonth = LocalFormulas.budgetSuggestions(1, "EUR", transactions, categories, budgets, today)
        assertEquals(1, oneMonth.size)
        assertEquals(10_000L, oneMonth[0].averageMinor)
        assertEquals(10_000L, oneMonth[0].suggestedAmountMinor)
        assertEquals(1, oneMonth[0].monthsWithSpending)

        val badMonths = runCatching {
            LocalFormulas.budgetSuggestions(0, "EUR", emptyList(), emptyList(), emptyList(), today)
        }.exceptionOrNull()
        assertEquals("months must be between 1 and 12", badMonths?.message)
    }

    @Test
    fun budgetSuggestionsRequireTheSameCurrencyPeriodAndCategoryScope() {
        val today = LocalDate.of(2026, 12, 15)
        val categories = listOf(category("food", "Food"))
        val budgets = listOf(
            budget("usd-month", "food", "month", "USD"),
            budget("eur-year", "food", "year", "EUR"),
        )
        val transactions = listOf(tx("t1", -10_000, "2026-12-01", category = "food"))

        val suggestion = LocalFormulas
            .budgetSuggestions(3, "EUR", transactions, categories, budgets, today)
            .single()

        assertNull(suggestion.existingBudgetId)
    }

    // --- subscription detection ---------------------------------------------

    @Test
    fun detectsMonthlySubscriptionCreatesAndUpdatesAndSkipsProtected() {
        val today = LocalDate.of(2026, 12, 15)
        val names = listOf("  Netflix  ", "netflix", "NETFLIX", "Netflix", "netflix", "NETFLIX")
        val transactions = names.mapIndexed { index, name ->
            tx(
                "t$index",
                -1_299,
                today.minusDays((3 + 30 * (5 - index)).toLong()).toString(),
                counterparty = name,
            )
        }
        val expectedRenewal = today.minusDays(3).plusDays(30).toString()

        val created = LocalFormulas.detectSubscriptions(transactions, emptyList(), emptyList(), today)
        assertEquals(
            listOf(
                DetectedSubscription(
                    merchant = "Netflix",
                    amountMinor = 1_299,
                    currency = "EUR",
                    cadence = "monthly",
                    nextRenewal = expectedRenewal,
                    confidence = 100,
                    direction = "expense",
                ),
            ),
            created.created,
        )
        assertTrue(created.updated.isEmpty())
        assertEquals(0, created.skipped)

        val existingDetected = listOf(
            subscription(
                "sub1",
                "Netflix",
                999,
                nextRenewal = "2026-01-01",
                status = "detected",
                createdAt = "2026-01-01T00:00:00Z",
            ),
        )
        val updated = LocalFormulas.detectSubscriptions(
            transactions,
            emptyList(),
            existingDetected,
            today,
        )
        assertTrue(updated.created.isEmpty())
        assertEquals(1, updated.updated.size)
        assertEquals("sub1", updated.updated.single().id)
        assertEquals(created.created.single(), updated.updated.single().candidate)
        assertEquals(0, updated.skipped)

        val existingConfirmed = listOf(
            subscription("sub2", "Netflix", 1_299, status = "confirmed"),
        )
        val protectedOutcome = LocalFormulas.detectSubscriptions(
            transactions,
            emptyList(),
            existingConfirmed,
            today,
        )
        assertTrue(protectedOutcome.created.isEmpty())
        assertTrue(protectedOutcome.updated.isEmpty())
        assertEquals(1, protectedOutcome.skipped)

        val spacedExisting = listOf(
            subscription(
                "sub3",
                "  Spaced   Merchant ",
                999,
                status = "detected",
                createdAt = "2026-01-01T00:00:00Z",
            ),
        )
        val spacedTransactions = listOf(
            tx("s1", -999, today.minusDays(63).toString(), counterparty = "Spaced Merchant"),
            tx("s2", -999, today.minusDays(33).toString(), counterparty = "Spaced Merchant"),
            tx("s3", -999, today.minusDays(3).toString(), counterparty = "Spaced Merchant"),
        )
        val spaced = LocalFormulas.detectSubscriptions(
            spacedTransactions,
            emptyList(),
            spacedExisting,
            today,
        )
        assertEquals(1, spaced.updated.size)
        assertEquals("sub3", spaced.updated.single().id)
        assertEquals("Spaced Merchant", spaced.updated.single().candidate.merchant)
    }

    @Test
    fun detectionSkipsShortIrregularEssentialAndOutlierWeightedGroups() {
        val today = LocalDate.of(2026, 12, 15)
        val housing = category("housing", "Housing")
        val transactions = mutableListOf(
            tx("c1", -500, today.minusDays(10).toString(), counterparty = "Corner Shop"),
            tx("c2", -700, today.minusDays(200).toString(), counterparty = "Corner Shop"),
            tx("r1", -300, today.minusDays(5).toString(), counterparty = "Random"),
            tx("r2", -300, today.minusDays(15).toString(), counterparty = "Random"),
            tx("r3", -300, today.minusDays(25).toString(), counterparty = "Random"),
            tx("income", 1_500, today.minusDays(5).toString(), counterparty = "Employer"),
            tx("nocp", -800, today.minusDays(5).toString(), counterparty = null),
            tx("blank", -800, today.minusDays(6).toString(), counterparty = "   "),
            tx("tr", -999, today.minusDays(5).toString(), counterparty = "Transfer", transferId = "tr"),
        )
        for (index in 0 until 4) {
            transactions.add(
                tx(
                    "rent$index",
                    -95_000,
                    today.minusDays((3 + 30 * index).toLong()).toString(),
                    category = "housing",
                    counterparty = "Landlord",
                ),
            )
        }
        for (index in 0 until 4) {
            transactions.add(
                tx(
                    "laundry$index",
                    -499,
                    today.minusDays((2 + 7 * index).toLong()).toString(),
                    counterparty = "Laundry",
                ),
            )
        }

        val outcome = LocalFormulas.detectSubscriptions(
            transactions,
            listOf(housing),
            emptyList(),
            today,
        )

        assertEquals(listOf("Laundry"), outcome.created.map { it.merchant })
        assertEquals("weekly", outcome.created.single().cadence)
        assertEquals(today.minusDays(2).plusDays(7).toString(), outcome.created.single().nextRenewal)
        assertEquals(2, outcome.skipped)

        val gymTransactions = mutableListOf<TransactionEntity>()
        for (offset in listOf(123L, 93L, 63L, 33L, 3L)) {
            gymTransactions.add(
                tx("g$offset", -1_000, today.minusDays(offset).toString(), counterparty = "Gym"),
            )
        }
        gymTransactions.add(
            tx("g-outlier", -5_000, today.minusDays(60).toString(), counterparty = "Gym"),
        )
        val gym = LocalFormulas.detectSubscriptions(
            gymTransactions,
            emptyList(),
            emptyList(),
            today,
        )
        assertEquals(1, gym.created.size)
        assertEquals(1_000L, gym.created.single().amountMinor)
        assertEquals(83, gym.created.single().confidence)
        assertEquals("monthly", gym.created.single().cadence)
    }

    // --- anomalies ----------------------------------------------------------

    @Test
    fun anomaliesReturnEmptyShapeWithoutAi() {
        val result = LocalFormulas.detectAnomalies(
            emptyList(),
            emptyList(),
            emptyList(),
            emptyList(),
            "EUR",
            LocalDate.of(2026, 12, 29),
        )

        assertTrue(result.anomalies.isEmpty())
        assertEquals("No anomalies detected.", result.summary)
        assertNull(result.aiSummary)
        assertEquals("2026-12-29T00:00:00Z", result.generatedAt)
    }

    @Test
    fun detectsDuplicatesUnusualAmountsAndPriceChangesWithServerText() {
        val today = LocalDate.of(2026, 12, 29)
        val categories = listOf(category("food", "Food"))
        val transactions = mutableListOf(
            tx(
                "t1",
                -1_250,
                "2026-12-25",
                counterparty = "Cafe Central",
                createdAt = "2026-12-25T10:00:00Z",
            ),
            tx(
                "t2",
                -1_250,
                "2026-12-25",
                counterparty = "CAFE CENTRAL",
                createdAt = "2026-12-25T11:00:00Z",
            ),
        )
        val offsets = listOf(100L, 90L, 80L, 70L, 60L)
        offsets.forEachIndexed { index, offset ->
            transactions.add(
                tx(
                    "h$index",
                    -1_000,
                    today.minusDays(offset).toString(),
                    category = "food",
                    counterparty = "Market",
                ),
            )
        }
        transactions.add(
            tx(
                "cand",
                -15_000,
                today.minusDays(2).toString(),
                category = "food",
                counterparty = "Market",
            ),
        )
        transactions.add(
            tx("p1", -1_800, today.minusDays(1).toString(), counterparty = "NETFLIX*PREMIUM"),
        )
        val subscriptions = listOf(
            subscription("sub1", "Netflix", 1_500, nextRenewal = "2027-01-01", status = "detected"),
        )

        val result = LocalFormulas.detectAnomalies(
            transactions,
            categories,
            subscriptions,
            emptyList(),
            "EUR",
            today,
        )

        assertEquals(
            "3 anomalies detected: 1 possible duplicate group, 1 unusual expense, " +
                "1 subscription price change.",
            result.summary,
        )
        assertNull(result.aiSummary)
        assertEquals("2026-12-29T00:00:00Z", result.generatedAt)
        assertEquals(3, result.anomalies.size)
        // Sorted by severity and date descending: price change, unusual, duplicate.
        assertEquals(
            listOf("subscription_price_change", "unusual_amount", "duplicate"),
            result.anomalies.map { it.type },
        )

        val price = result.anomalies[0]
        assertEquals("subscription_price_change:sub1:p1", price.id)
        assertEquals("warning", price.severity)
        assertEquals("Subscription price changed", price.title)
        assertEquals(
            "Netflix was 15.00 EUR and the latest charge on 2026-12-28 is 18.00 EUR.",
            price.detail,
        )
        assertEquals(listOf("p1"), price.transactionIds)
        assertEquals("sub1", price.subscriptionId)
        assertEquals(-1_800L, price.amountMinor)
        assertEquals("EUR", price.currency)
        assertEquals("2026-12-28", price.date)

        val unusual = result.anomalies[1]
        assertEquals("unusual_amount:cand", unusual.id)
        assertEquals("Unusual spending amount", unusual.title)
        assertEquals(
            "Spend of 150.00 EUR at Market is 15.0x the recent median of 10.00 EUR for Food.",
            unusual.detail,
        )
        assertEquals(listOf("cand"), unusual.transactionIds)
        assertEquals(-15_000L, unusual.amountMinor)
        assertEquals("2026-12-27", unusual.date)

        val duplicate = result.anomalies[2]
        assertEquals("duplicate:2026-12-25:-1250:EUR:cafe central", duplicate.id)
        assertEquals("Possible duplicate transactions", duplicate.title)
        assertEquals(
            "2 transactions on 2026-12-25 for 12.50 EUR at Cafe Central.",
            duplicate.detail,
        )
        assertEquals(listOf("t1", "t2"), duplicate.transactionIds)
        assertEquals(-1_250L, duplicate.amountMinor)
        assertEquals("EUR", duplicate.currency)
        assertEquals("2026-12-25", duplicate.date)
    }

    // --- deterministic summary ---------------------------------------------

    @Test
    fun deterministicSummaryJoinsServerKeyPointsInOrder() {
        val report = MonthlyReportDto(
            month = "2026-12",
            currency = "EUR",
            incomeMinor = 300_000,
            expensesMinor = 12_000,
            netMinor = 288_000,
            topCategories = listOf(CategoryTotalDto(categoryId = "food", name = "Food", amountMinor = 12_000)),
            subscriptions = SubscriptionSummaryDto(count = 2, monthlyMinor = 2_500),
            budgetVariance = listOf(
                BudgetStatusDto(
                    budgetId = "b1",
                    categoryId = "food",
                    categoryName = "Food",
                    currency = "EUR",
                    period = "month",
                    windowStart = "2026-12-01",
                    windowEnd = "2027-01-01",
                    amountMinor = 10_000,
                    spentMinor = 12_000,
                    remainingMinor = -2_000,
                    percent = 120,
                    alert = "over",
                ),
                BudgetStatusDto(
                    budgetId = "b2",
                    categoryId = null,
                    categoryName = null,
                    currency = "EUR",
                    period = "month",
                    windowStart = "2026-12-01",
                    windowEnd = "2027-01-01",
                    amountMinor = 10_000,
                    spentMinor = 8_500,
                    remainingMinor = 1_500,
                    percent = 85,
                    alert = "warning",
                ),
            ),
            excludedTransactions = 1,
        )
        val previous = MonthlyReportDto(
            month = "2026-11",
            currency = "EUR",
            incomeMinor = 100_000,
            expensesMinor = 10_000,
            netMinor = 90_000,
        )
        val expectedPoints = listOf(
            "Income was 3000.00 EUR, expenses were 120.00 EUR and net was 2880.00 EUR.",
            "Largest expense category: Food at 120.00 EUR.",
            "Expenses are up 20.0% versus the previous month (100.00 EUR).",
            "Budgets need attention (over budget: Food; near limit: all expenses).",
            "2 active subscriptions cost 25.00 EUR per month.",
            "1 transactions were excluded because no FX rate was available.",
        )

        val summary = LocalFormulas.deterministicSummary("2026-12", "EUR", report, previous)

        assertEquals("2026-12", summary.month)
        assertEquals("EUR", summary.currency)
        assertEquals(expectedPoints, summary.keyPoints)
        assertEquals(expectedPoints.joinToString(" "), summary.narrative)
        assertEquals("deterministic", summary.generatedBy)
        assertNull(summary.provider)
        assertNull(summary.model)
        assertNull(summary.usage)
    }

    @Test
    fun deterministicSummaryHandlesDownwardChangeNegativeNetAndOnTrackBudgets() {
        val report = MonthlyReportDto(
            month = "2026-12",
            currency = "EUR",
            incomeMinor = 1_000,
            expensesMinor = 2_500,
            netMinor = -1_500,
            budgetVariance = listOf(
                BudgetStatusDto(
                    budgetId = "b1",
                    categoryId = null,
                    categoryName = null,
                    currency = "EUR",
                    period = "month",
                    windowStart = "2026-12-01",
                    windowEnd = "2027-01-01",
                    amountMinor = 10_000,
                    spentMinor = 2_500,
                    remainingMinor = 7_500,
                    percent = 25,
                    alert = "ok",
                ),
            ),
        )
        val previous = MonthlyReportDto(
            month = "2026-11",
            currency = "EUR",
            incomeMinor = 10_000,
            expensesMinor = 10_000,
            netMinor = 0,
        )

        val summary = LocalFormulas.deterministicSummary("2026-12", "EUR", report, previous)

        assertEquals(
            listOf(
                "Income was 10.00 EUR, expenses were 25.00 EUR and net was -15.00 EUR.",
                "Expenses are down 75.0% versus the previous month (100.00 EUR).",
                "All covering budgets are on track.",
            ),
            summary.keyPoints,
        )
        assertEquals(summary.keyPoints.joinToString(" "), summary.narrative)
        assertEquals("deterministic", summary.generatedBy)
    }

    @Test
    fun deterministicSummarySkipsPercentChangeWithoutPreviousExpenses() {
        val report = MonthlyReportDto(
            month = "2027-01",
            currency = "USD",
            incomeMinor = 5_000,
            expensesMinor = 0,
            netMinor = 5_000,
        )
        val previous = MonthlyReportDto(
            month = "2026-12",
            currency = "USD",
            incomeMinor = 0,
            expensesMinor = 0,
            netMinor = 0,
        )

        val summary = LocalFormulas.deterministicSummary("2027-01", "USD", report, previous)

        assertEquals(
            listOf("Income was 50.00 USD, expenses were 0.00 USD and net was 50.00 USD."),
            summary.keyPoints,
        )
    }

    // --- goal metrics / recurrences ----------------------------------------

    @Test
    fun goalMetricsComputeMonthsLeftRequiredAndBuffer() {
        val today = LocalDate.of(2026, 12, 15)

        assertEquals(
            GoalMetrics(monthsLeft = 3, requiredMonthlyMinor = 50_000, bufferMinor = 0),
            LocalFormulas.goalMetrics(200_000, 50_000, LocalDate.of(2027, 3, 15), today),
        )
        // Ceiling division: 100000 / 3 = 33333.33 -> 33334.
        assertEquals(
            GoalMetrics(monthsLeft = 3, requiredMonthlyMinor = 33_334, bufferMinor = 0),
            LocalFormulas.goalMetrics(100_000, 0, LocalDate.of(2027, 3, 15), today),
        )
        // Past target date clamps months to zero and uses a divisor of one.
        assertEquals(
            GoalMetrics(monthsLeft = 0, requiredMonthlyMinor = 60_000, bufferMinor = 0),
            LocalFormulas.goalMetrics(100_000, 40_000, LocalDate.of(2026, 12, 1), today),
        )
        // Reached or exceeded target yields no required amount and reports the buffer.
        assertEquals(
            GoalMetrics(monthsLeft = 5, requiredMonthlyMinor = 0, bufferMinor = 20_000),
            LocalFormulas.goalMetrics(100_000, 120_000, LocalDate.of(2027, 5, 15), today),
        )
    }

    @Test
    fun addIntervalClampsMonthEndAndExpandOccurrencesIsBounded() {
        assertEquals(
            LocalDate.of(2026, 2, 28),
            LocalFormulas.addInterval(LocalDate.of(2026, 1, 31), "monthly"),
        )
        assertEquals(
            LocalDate.of(2027, 2, 28),
            LocalFormulas.addInterval(LocalDate.of(2026, 11, 30), "quarterly"),
        )
        assertEquals(
            LocalDate.of(2025, 2, 28),
            LocalFormulas.addInterval(LocalDate.of(2024, 2, 29), "yearly"),
        )
        assertEquals(
            LocalDate.of(2027, 1, 6),
            LocalFormulas.addInterval(LocalDate.of(2026, 12, 30), "weekly"),
        )
        assertEquals(
            LocalDate.of(2026, 12, 15),
            LocalFormulas.addInterval(LocalDate.of(2026, 12, 15), "bogus"),
        )

        // Each step clamps from the previous clamped day, like the server.
        assertEquals(
            listOf(
                LocalDate.of(2026, 1, 31),
                LocalDate.of(2026, 2, 28),
                LocalDate.of(2026, 3, 28),
                LocalDate.of(2026, 4, 28),
            ),
            LocalFormulas.expandOccurrences(
                LocalDate.of(2026, 1, 31),
                "monthly",
                LocalDate.of(2026, 4, 30),
            ),
        )
        assertEquals(
            listOf(LocalDate.of(2026, 12, 1)),
            LocalFormulas.expandOccurrences(
                LocalDate.of(2026, 12, 1),
                "none",
                LocalDate.of(2026, 12, 31),
            ),
        )
        assertTrue(
            LocalFormulas.expandOccurrences(
                LocalDate.of(2026, 12, 2),
                "weekly",
                LocalDate.of(2026, 12, 1),
            ).isEmpty(),
        )
        assertEquals(
            listOf(
                LocalDate.of(2026, 12, 1),
                LocalDate.of(2026, 12, 8),
                LocalDate.of(2026, 12, 15),
            ),
            LocalFormulas.expandOccurrences(
                LocalDate.of(2026, 12, 1),
                "weekly",
                LocalDate.of(2026, 12, 15),
            ),
        )
        assertEquals(
            listOf(LocalDate.of(2026, 12, 15)),
            LocalFormulas.expandOccurrences(
                LocalDate.of(2026, 12, 15),
                "bogus",
                LocalDate.of(2027, 1, 1),
            ),
        )
        val bounded = LocalFormulas.expandOccurrences(
            LocalDate.of(2000, 1, 1),
            "weekly",
            LocalDate.of(2100, 1, 1),
        )
        assertEquals(5_000, bounded.size)
        assertEquals(LocalDate.of(2000, 1, 1).plusWeeks(4_999), bounded.last())
    }

    // --- allocation / runway / projection / plan vs real --------------------

    @Test
    fun allocationSplitsIncomeIntoBucketsReservesGoalFundingAndTracksPocket() {
        val today = LocalDate.of(2026, 12, 15)
        val settings = PlanningSettingsEntity()
        val accounts = listOf(
            account("a1", "EUR", opening = 0),
            account("a2", "EUR", opening = 50_000),
        )
        val categories = listOf(
            category("needs", "Needs", bucket = "needs"),
            category("wants", "Wants", bucket = "wants"),
            category("savings", "Savings", bucket = "savings"),
            category("misc", "Misc", bucket = null),
            category("other", "Other", bucket = "other"),
        )
        val goals = listOf(
            GoalEntity(
                id = "g1",
                name = "Vacation",
                targetMinor = 120_000,
                currency = "EUR",
                targetDate = "2027-03-15",
                accountId = "a2",
                priority = 100,
            ),
        )
        val transactions = listOf(
            tx("inc", 100_000, "2026-12-01", account = "a1"),
            tx("needs", -20_000, "2026-12-05", account = "a1", category = "needs"),
            tx("wants", -5_000, "2026-12-06", account = "a1", category = "wants"),
            tx("savings", -3_000, "2026-12-07", account = "a1", category = "savings"),
            tx("uncat-null", -1_000, "2026-12-08", account = "a1", category = null),
            tx("uncat-misc", -500, "2026-12-09", account = "a1", category = "misc"),
            tx("other", -700, "2026-12-10", account = "a1", category = "other"),
            tx(
                "deleted",
                -999,
                "2026-12-11",
                account = "a1",
                category = "needs",
                deletedAt = "2026-12-12T00:00:00Z",
            ),
            tx("transfer", -4_000, "2026-12-12", account = "a1", category = "needs", transferId = "tr"),
            tx("november", -8_000, "2026-11-20", account = "a1", category = "needs"),
            tx("goal-funding", -10_000, "2026-11-25", account = "a2"),
        )

        val result = LocalFormulas.allocation(
            month = LocalDate.of(2026, 12, 1),
            currency = "EUR",
            settings = settings,
            transactions = transactions,
            categories = categories,
            accounts = accounts,
            goals = goals,
            fxRates = emptyList(),
            today = today,
        )

        assertEquals("2026-12", result.month)
        assertEquals("EUR", result.currency)
        assertEquals(100_000L, result.incomeMinor)
        assertEquals("needs", result.needs.bucket)
        assertEquals(50, result.needs.pct)
        assertEquals(50_000L, result.needs.targetMinor)
        assertEquals(20_000L, result.needs.spentMinor)
        assertEquals(30_000L, result.needs.remainingMinor)
        assertEquals("wants", result.wants.bucket)
        assertEquals(30, result.wants.pct)
        assertEquals(30_000L, result.wants.targetMinor)
        assertEquals(5_000L, result.wants.spentMinor)
        assertEquals(25_000L, result.wants.remainingMinor)
        assertEquals("savings", result.savings.bucket)
        assertEquals(20, result.savings.pct)
        // Goal progress is 50000 - 10000 = 40000; remaining 80000 / 3 months = 26667.
        assertEquals(26_667L, result.goalsRequiredMonthlyMinor)
        assertEquals(26_667L, result.savings.targetMinor)
        assertEquals(3_000L, result.savings.spentMinor)
        assertEquals(23_667L, result.savings.remainingMinor)
        assertEquals(48_333L, result.pocketMinor)
        assertEquals(1_500L, result.uncategorizedSpentMinor)
    }

    @Test
    fun runwayConvertsAssetsIncludesTransfersInBalancesAndUsesThreeMonthEssentials() {
        val today = LocalDate.of(2026, 12, 15)
        val accounts = listOf(
            account("a1", "EUR", opening = 300_000),
            account("a2", "USD", opening = 10_000),
            account("a3", "EUR", opening = 500_000, archivedAt = "2026-01-01T00:00:00Z"),
        )
        val categories = listOf(
            category("casa", "Casa", bucket = "needs"),
            category("fun", "Fun", bucket = "wants"),
        )
        val transactions = listOf(
            tx("e1", -30_000, "2026-10-05", account = "a1", category = "casa"),
            tx("e2", -30_000, "2026-11-05", account = "a1", category = "casa"),
            tx("e3", -30_000, "2026-12-05", account = "a1", category = "casa"),
            tx("fun", -5_000, "2026-12-06", account = "a1", category = "fun"),
            tx("transfer", -9_999, "2026-12-07", account = "a1", category = "casa", transferId = "tr"),
            tx(
                "deleted",
                -9_999,
                "2026-12-08",
                account = "a1",
                category = "casa",
                deletedAt = "2026-12-09T00:00:00Z",
            ),
            tx("outside", -30_000, "2026-09-30", account = "a1", category = "casa"),
        )
        val fx = listOf(fx("r1", "USD", "EUR", "2026-12-01", 800_000))

        val result = LocalFormulas.runway(
            "EUR",
            accounts,
            transactions,
            categories,
            fx,
            today,
        )

        // EUR balance = 300000 - 90000 - 5000 - 9999 transfer - 30000 outside;
        // USD balance 10000 * 0.8 = 8000; archived account ignored.
        assertEquals(173_001L, result.totalAssetsMinor)
        assertEquals(30_000L, result.monthlyEssentialMinor)
        assertEquals(5.77, result.monthsCovered!!, 0.0001)
        assertEquals(90_000L, result.target3MonthsMinor)
        assertEquals(180_000L, result.target6MonthsMinor)
        assertEquals("EUR", result.currency)
    }

    @Test
    fun projectionAddsBalancesAndExpandedScenarioEvents() {
        val today = LocalDate.of(2026, 12, 15)
        val to = LocalDate.of(2027, 2, 23)
        val accounts = listOf(
            account("a1", "EUR", opening = 100_000),
            account("a2", "USD", opening = 5_000),
            account("a3", "EUR", opening = 999_999, archivedAt = "2026-01-01T00:00:00Z"),
        )
        val transactions = listOf(
            tx("t1", -10_000, "2026-12-01", account = "a1"),
            tx("t2", -5_000, "2026-12-02", account = "a1", transferId = "tr"),
            tx("t3", -7_000, "2026-12-03", account = "a1", deletedAt = "2026-12-04T00:00:00Z"),
        )
        val events = listOf(
            event(
                "e-salary",
                "Sueldo",
                "2026-12-16",
                "income",
                50_000,
                recurrence = "monthly",
            ),
            event("e-food", "Comida", "2027-01-10", "expense", 8_000),
            event("e-cancel", "Cancelled", "2027-01-12", "expense", 9_999, status = "cancelled"),
            event("e-settled", "Settled", "2027-01-13", "expense", 1_000, status = "settled"),
            event("e-hidden", "Hidden", "2027-01-14", "income", 7_777, include = false),
            event("e-past", "Past", "2026-12-10", "income", 1_234),
            event("e-moto", "Moto", "2027-01-15", "income", 65_000, scenario = "moto"),
            event("e-other", "Other", "2027-01-16", "income", 1_111, scenario = "other"),
            event("e-usd", "Dollar", "2027-01-20", "expense", 2_000, currency = "USD"),
        )

        val base = LocalFormulas.projection(
            to,
            "base",
            accounts,
            transactions,
            events,
            emptyList(),
            today,
        )

        assertEquals("2027-02-23", base.to)
        assertEquals("base", base.scenario)
        assertEquals(listOf("EUR", "USD"), base.currencies.map { it.currency })
        val eur = base.currencies[0]
        // 100000 - 10000 - 5000 transfer (transfer still moves money).
        assertEquals(85_000L, eur.startingMinor)
        assertEquals(150_000L, eur.plannedIncomeMinor)
        assertEquals(8_000L, eur.plannedExpensesMinor)
        assertEquals(227_000L, eur.projectedMinor)
        assertEquals(
            listOf(
                "2026-12-16" to "e-salary",
                "2027-01-10" to "e-food",
                "2027-01-16" to "e-salary",
                "2027-02-16" to "e-salary",
            ),
            eur.events.map { it.date to it.id },
        )
        val usd = base.currencies[1]
        assertEquals(5_000L, usd.startingMinor)
        assertEquals(0L, usd.plannedIncomeMinor)
        assertEquals(2_000L, usd.plannedExpensesMinor)
        assertEquals(3_000L, usd.projectedMinor)
        assertEquals(listOf("2027-01-20" to "e-usd"), usd.events.map { it.date to it.id })

        val moto = LocalFormulas.projection(
            to,
            "moto",
            accounts,
            transactions,
            events,
            emptyList(),
            today,
        )
        assertEquals(listOf("EUR", "USD"), moto.currencies.map { it.currency })
        val motoEur = moto.currencies[0]
        assertEquals(85_000L, motoEur.startingMinor)
        assertEquals(65_000L, motoEur.plannedIncomeMinor)
        assertEquals(0L, motoEur.plannedExpensesMinor)
        assertEquals(150_000L, motoEur.projectedMinor)
        assertEquals(listOf("2027-01-15" to "e-moto"), motoEur.events.map { it.date to it.id })
        val motoUsd = moto.currencies[1]
        assertEquals(5_000L, motoUsd.startingMinor)
        assertEquals(5_000L, motoUsd.projectedMinor)
        assertTrue(motoUsd.events.isEmpty())

        val past = runCatching {
            LocalFormulas.projection(
                today.minusDays(1),
                "base",
                accounts,
                transactions,
                events,
                emptyList(),
                today,
            )
        }.exceptionOrNull()
        assertTrue(past is IllegalArgumentException)
        assertEquals("to must not be in the past", past?.message)
    }

    @Test
    fun planVsRealComparesMonthlyActualsWithBaseScenarioEvents() {
        val transactions = listOf(
            tx("d1", 100_000, "2026-12-10", currency = "EUR"),
            tx("d2", -20_000, "2026-12-11", currency = "EUR"),
            tx("d3", -50_000, "2026-12-12", currency = "EUR", transferId = "tr"),
            tx("d4", -5_000, "2026-12-13", currency = "EUR", deletedAt = "2026-12-14T00:00:00Z"),
            tx("j1", 10_000, "2027-01-10", currency = "USD"),
            tx("f1", -500, "2027-02-05", currency = "VES"),
        )
        val events = listOf(
            event("e1", "Sueldo", "2026-11-15", "income", 50_000, recurrence = "monthly"),
            event("e2", "Comida", "2026-12-20", "expense", 8_000),
            event("e3", "Settled", "2027-01-05", "expense", 1_000, status = "settled"),
            event("e4", "Cancelled", "2027-01-06", "expense", 9_999, status = "cancelled"),
            event("e5", "Hidden", "2027-01-07", "income", 9_999, include = false),
            event("e6", "Dollar", "2027-02-10", "income", 10_000, currency = "USD"),
            event("e7", "Other", "2027-01-08", "income", 5_000, scenario = "other"),
        )
        val fx = listOf(fx("r1", "USD", "EUR", "2026-12-01", 800_000))

        val result = LocalFormulas.planVsReal(
            "2026-12",
            "2027-02",
            "EUR",
            transactions,
            events,
            fx,
        )

        assertEquals("EUR", result.currency)
        assertEquals(listOf("2026-12", "2027-01", "2027-02"), result.rows.map { it.month })
        val dec = result.rows[0]
        assertEquals(100_000L, dec.actualIncomeMinor)
        assertEquals(20_000L, dec.actualExpensesMinor)
        assertEquals(80_000L, dec.actualNetMinor)
        assertEquals(50_000L, dec.plannedIncomeMinor)
        assertEquals(8_000L, dec.plannedExpensesMinor)
        assertEquals(42_000L, dec.plannedNetMinor)
        assertEquals(38_000L, dec.differenceMinor)

        val jan = result.rows[1]
        assertEquals(8_000L, jan.actualIncomeMinor)
        assertEquals(0L, jan.actualExpensesMinor)
        assertEquals(8_000L, jan.actualNetMinor)
        // Settled events and events outside the projection still count as planned.
        assertEquals(59_999L, jan.plannedIncomeMinor)
        assertEquals(1_000L, jan.plannedExpensesMinor)
        assertEquals(58_999L, jan.plannedNetMinor)
        assertEquals(-50_999L, jan.differenceMinor)

        val feb = result.rows[2]
        assertEquals(0L, feb.actualIncomeMinor)
        assertEquals(0L, feb.actualExpensesMinor)
        assertEquals(0L, feb.actualNetMinor)
        assertEquals(58_000L, feb.plannedIncomeMinor)
        assertEquals(0L, feb.plannedExpensesMinor)
        assertEquals(58_000L, feb.plannedNetMinor)
        assertEquals(-58_000L, feb.differenceMinor)
    }

    @Test
    fun planVsRealValidatesCurrencyMonthsAndRange() {
        fun failure(from: String, to: String, currency: String = "EUR"): Throwable? =
            runCatching {
                LocalFormulas.planVsReal(from, to, currency, emptyList(), emptyList(), emptyList())
            }.exceptionOrNull()

        val malformed = failure("December", "2026-12")
        assertEquals("month must use YYYY-MM", malformed?.message)
        val outOfRange = failure("2026-13", "2026-13")
        assertEquals(
            "month must use YYYY-MM between 1900-01 and 2100-12",
            outOfRange?.message,
        )
        val backwards = failure("2027-02", "2027-01")
        assertEquals("from must be before or equal to to", backwards?.message)
        val tooLong = failure("2026-01", "2029-01")
        assertEquals("range must span at most 36 months", tooLong?.message)
        val badCurrency = failure("2026-12", "2026-12", "eu")
        assertEquals("currency must be a 3-10 character uppercase code", badCurrency?.message)
        assertNull(failure("2026-01", "2028-12"))
        assertEquals(
            36,
            LocalFormulas.planVsReal(
                "2026-01",
                "2028-12",
                "EUR",
                emptyList(),
                emptyList(),
                emptyList(),
            ).rows.size,
        )
    }

    // --- fixtures -----------------------------------------------------------

    private fun tx(
        id: String,
        amount: Long,
        date: String,
        account: String = "a1",
        currency: String = "EUR",
        category: String? = null,
        counterparty: String? = null,
        description: String? = null,
        transferId: String? = null,
        deletedAt: String? = null,
        createdAt: String? = null,
    ) = TransactionEntity(
        id = id,
        accountId = account,
        date = date,
        amountMinor = amount,
        currency = currency,
        counterparty = counterparty,
        description = description,
        categoryId = category,
        transferId = transferId,
        version = 1,
        createdAt = createdAt,
        deletedAt = deletedAt,
    )

    private fun category(
        id: String,
        name: String,
        kind: String = "expense",
        bucket: String? = null,
        deletedAt: String? = null,
    ) = CategoryEntity(
        id = id,
        name = name,
        kind = kind,
        bucket = bucket,
        deletedAt = deletedAt,
    )

    private fun account(
        id: String,
        currency: String,
        opening: Long = 0,
        archivedAt: String? = null,
        deletedAt: String? = null,
    ) = AccountEntity(
        id = id,
        name = id,
        type = "checking",
        currency = currency,
        openingBalanceMinor = opening,
        archivedAt = archivedAt,
        deletedAt = deletedAt,
    )

    private fun subscription(
        id: String,
        merchant: String,
        amount: Long,
        currency: String = "EUR",
        cadence: String = "monthly",
        nextRenewal: String = "2027-01-01",
        status: String = "detected",
        confidence: Int = 80,
        deletedAt: String? = null,
        createdAt: String? = "2026-01-01T00:00:00Z",
    ) = SubscriptionEntity(
        id = id,
        merchant = merchant,
        amountMinor = amount,
        currency = currency,
        cadence = cadence,
        nextRenewal = nextRenewal,
        status = status,
        confidence = confidence,
        version = 1,
        createdAt = createdAt,
        deletedAt = deletedAt,
    )

    private fun budget(
        id: String,
        categoryId: String?,
        period: String = "month",
        currency: String = "EUR",
        amount: Long = 10_000,
        createdAt: String? = "2026-01-01T00:00:00Z",
        deletedAt: String? = null,
    ) = BudgetEntity(
        id = id,
        categoryId = categoryId,
        period = period,
        amountMinor = amount,
        currency = currency,
        version = 1,
        createdAt = createdAt,
        deletedAt = deletedAt,
    )

    private fun fx(
        id: String,
        from: String,
        to: String,
        date: String,
        rateMicros: Long,
        deletedAt: String? = null,
    ) = FxRateEntity(
        id = id,
        fromCurrency = from,
        toCurrency = to,
        rateDate = date,
        rateMicros = rateMicros,
        version = 1,
        createdAt = "2026-01-01T00:00:00Z",
        deletedAt = deletedAt,
    )

    private fun event(
        id: String,
        name: String,
        date: String,
        direction: String,
        amount: Long,
        currency: String = "EUR",
        scenario: String = "base",
        status: String = "planned",
        include: Boolean = true,
        recurrence: String = "none",
    ) = PlannedEventEntity(
        id = id,
        name = name,
        date = date,
        direction = direction,
        amountMinor = amount,
        currency = currency,
        scenario = scenario,
        status = status,
        includeInProjection = include,
        recurrence = recurrence,
    )
}
