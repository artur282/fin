package com.artur282.fin.data.local

import com.artur282.fin.data.api.AISummaryDto
import com.artur282.fin.data.api.AllocationBucketDto
import com.artur282.fin.data.api.AllocationDto
import com.artur282.fin.data.api.AnomalyDto
import com.artur282.fin.data.api.AnomalyListDto
import com.artur282.fin.data.api.AppliedFxRateDto
import com.artur282.fin.data.api.BudgetSuggestionDto
import com.artur282.fin.data.api.ForecastDto
import com.artur282.fin.data.api.ForecastMonthDto
import com.artur282.fin.data.api.MonthlyReportDto
import com.artur282.fin.data.api.PlanVsRealDto
import com.artur282.fin.data.api.PlanVsRealRowDto
import com.artur282.fin.data.api.ProjectionCurrencyDto
import com.artur282.fin.data.api.ProjectionDto
import com.artur282.fin.data.api.ProjectionEventDto
import com.artur282.fin.data.api.RenewalDto
import com.artur282.fin.data.api.RunwayDto
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.BudgetEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.FxRateEntity
import com.artur282.fin.data.db.GoalEntity
import com.artur282.fin.data.db.PlannedEventEntity
import com.artur282.fin.data.db.PlanningSettingsEntity
import com.artur282.fin.data.db.SubscriptionEntity
import com.artur282.fin.data.db.TransactionEntity
import com.artur282.fin.domain.ConversionTracker
import com.artur282.fin.domain.FxConversion
import com.artur282.fin.domain.FxResolver
import com.artur282.fin.domain.RateQuote
import com.artur282.fin.domain.ResolvedRate
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Locale

data class DetectedSubscription(
    val merchant: String,
    val amountMinor: Long,
    val currency: String,
    val cadence: String,
    val nextRenewal: String,
    val confidence: Int,
    val direction: String,
)

data class UpdatedSubscription(val id: String, val candidate: DetectedSubscription)

data class SubscriptionDetectionOutcome(
    val created: List<DetectedSubscription>,
    val updated: List<UpdatedSubscription>,
    val skipped: Int,
)

data class GoalMetrics(
    val monthsLeft: Int,
    val requiredMonthlyMinor: Long,
    val bufferMinor: Long,
)

/**
 * Local mirrors of the server's deterministic financial formulas in
 * apps/fin-api/src/fin_api/services/{reports,budgets,subscription_detection,
 * anomalies,summary,planning,periods,fx}.py and routes/planning.py.
 *
 * Everything is pure JVM over the Room entities and API DTOs: no Android
 * framework dependency. Transfers (transfer_id != null) are excluded from
 * spend, budgets, forecast, anomalies, summary, allocation, runway and funding
 * flows, while still affecting account balances. FX conversions reuse
 * [FxResolver]/[ConversionTracker] with integer micros and half-away rounding.
 */
object LocalFormulas {

    // --- reports / forecast ------------------------------------------------

    fun forecast(
        months: Int,
        currency: String,
        transactions: List<TransactionEntity>,
        subscriptions: List<SubscriptionEntity>,
        fxRates: List<FxRateEntity>,
        today: LocalDate = LocalDate.now(),
    ): ForecastDto {
        if (months !in 3..12) {
            throw IllegalArgumentException("months must be between 3 and 12")
        }
        val target = normalizeCurrency(currency)
        val current = today.withDayOfMonth(1)
        val resolver = buildResolver(fxRates)
        val tracker = ConversionTracker()
        val considered = mutableListOf<Pair<Long, Long>>()

        for (offset in 1..3) {
            val start = LocalPeriods.addMonths(current, -offset)
            val end = LocalPeriods.addMonths(start, 1)
            val totals = windowTotals(transactions, start, end, target, resolver, tracker)
            if (totals.count > 0) {
                considered.add(totals.income to totals.expenses)
            }
        }

        val basedOnMonths = considered.size
        val method: String
        val expectedIncome: Long
        val expectedExpenses: Long
        val expectedNet: Long
        val lower: Long
        val upper: Long
        val renewalBuckets: Map<String, List<RenewalDto>>
        if (considered.isEmpty()) {
            method = "insufficient_history"
            expectedIncome = 0
            expectedExpenses = 0
            expectedNet = 0
            lower = 0
            upper = 0
            renewalBuckets = emptyMap()
        } else {
            method = "average_of_last_3_months"
            val totalIncome = considered.sumOf { it.first }
            val totalExpenses = considered.sumOf { it.second }
            expectedIncome = pythonRoundDiv(totalIncome, basedOnMonths.toLong())
            expectedExpenses = pythonRoundDiv(totalExpenses, basedOnMonths.toLong())
            expectedNet = expectedIncome - expectedExpenses
            val nets = considered.map { it.first - it.second }
            lower = nets.min()
            upper = nets.max()
            renewalBuckets = renewalBuckets(
                subscriptions = subscriptions,
                currency = target,
                windowStart = current,
                windowEnd = LocalPeriods.addMonths(current, months),
                resolver = resolver,
                tracker = tracker,
            )
        }

        val forecastMonths = (0 until months).map { offset ->
            val month = LocalPeriods.addMonths(current, offset)
            val label = LocalPeriods.monthLabel(month)
            ForecastMonthDto(
                month = label,
                expectedIncomeMinor = expectedIncome,
                expectedExpensesMinor = expectedExpenses,
                expectedNetMinor = expectedNet,
                lowerMinor = lower,
                upperMinor = upper,
                renewals = renewalBuckets[label].orEmpty(),
            )
        }
        val appliedRates = tracker.appliedRates().map { it.toAppliedDto() }
        return ForecastDto(
            currency = target,
            method = method,
            basedOnMonths = basedOnMonths,
            months = forecastMonths,
            convertedTransactions = tracker.converted,
            excludedTransactions = tracker.excluded,
            appliedRates = appliedRates,
            note = conversionNote(target, tracker, appliedRates),
        )
    }

    // --- budgets -----------------------------------------------------------

    fun budgetSuggestions(
        months: Int,
        currency: String,
        transactions: List<TransactionEntity>,
        categories: List<CategoryEntity>,
        budgets: List<BudgetEntity>,
        today: LocalDate = LocalDate.now(),
    ): List<BudgetSuggestionDto> {
        if (months !in 1..12) {
            throw IllegalArgumentException("months must be between 1 and 12")
        }
        val target = normalizeCurrency(currency)
        val currentMonth = today.withDayOfMonth(1)
        val start = LocalPeriods.addMonths(currentMonth, -(months - 1))
        val end = LocalPeriods.addMonths(currentMonth, 1)

        val categoryNames = categories
            .filter { it.deletedAt == null }
            .associate { it.id to it.name }

        val existing = mutableMapOf<BudgetKey, String>()
        budgets
            .filter { it.deletedAt == null && it.categoryId != null }
            .sortedWith(
                compareBy<BudgetEntity> { it.createdAt ?: "" }.thenBy { it.id },
            )
            .forEach { budget ->
                val categoryId = budget.categoryId ?: return@forEach
                existing[BudgetKey(categoryId, budget.currency, budget.period)] = budget.id
            }

        data class Totals(var total: Long, val months: MutableSet<String>)

        val totalsByCategory = LinkedHashMap<String, Totals>()
        val startText = start.toString()
        val endText = end.toString()
        for (row in transactions) {
            if (row.deletedAt != null || row.transferId != null) continue
            if (row.amountMinor >= 0) continue
            if (row.currency != target) continue
            val categoryId = row.categoryId ?: continue
            if (categoryId !in categoryNames) continue
            if (row.date < startText || row.date >= endText) continue
            val entry = totalsByCategory.getOrPut(categoryId) { Totals(0, mutableSetOf()) }
            entry.months.add(row.date.substring(0, 7))
            entry.total += -row.amountMinor
        }

        val suggestions = mutableListOf<BudgetSuggestionDto>()
        for ((categoryId, entry) in totalsByCategory) {
            if (entry.total <= 0) continue
            val name = categoryNames[categoryId] ?: continue
            val average = Math.floorDiv(entry.total + months / 2, months.toLong())
            val suggested = maxOf(1L, ((average + 99) / 100) * 100)
            suggestions.add(
                BudgetSuggestionDto(
                    categoryId = categoryId,
                    categoryName = name,
                    currency = target,
                    monthsConsidered = months,
                    monthsWithSpending = entry.months.size,
                    averageMinor = average,
                    suggestedAmountMinor = suggested,
                    existingBudgetId = existing[BudgetKey(categoryId, target, "month")],
                ),
            )
        }
        suggestions.sortWith(
            compareByDescending<BudgetSuggestionDto> { it.averageMinor }
                .thenBy { it.categoryName },
        )
        return suggestions
    }

    // --- subscriptions -----------------------------------------------------

    fun detectSubscriptions(
        transactions: List<TransactionEntity>,
        categories: List<CategoryEntity>,
        existing: List<SubscriptionEntity>,
        today: LocalDate = LocalDate.now(),
    ): SubscriptionDetectionOutcome {
        val windowStart = addMonthsClamped(today, -36).toString()
        val categoryNames = categories.associate { it.id to it.name.lowercase(Locale.ROOT) }

        val groups = LinkedHashMap<Pair<String, String>, MutableList<TransactionEntity>>()
        for (row in transactions) {
            if (row.deletedAt != null || row.transferId != null) continue
            if (row.amountMinor >= 0) continue
            if (row.date < windowStart) continue
            val counterparty = row.counterparty
            if (counterparty == null || counterparty.trim().isEmpty()) continue
            val categoryId = row.categoryId
            if (categoryId != null) {
                val name = categoryNames[categoryId] ?: ""
                if (ESSENTIAL_CATEGORY_HINTS.any { it in name }) continue
            }
            val key = normalizeMerchant(counterparty) to row.currency
            groups.getOrPut(key) { mutableListOf() }.add(row)
        }

        val created = mutableListOf<DetectedSubscription>()
        val updated = mutableListOf<UpdatedSubscription>()
        var skipped = 0

        for ((key, rows) in groups) {
            val merchantKey = key.first
            val currency = key.second
            if (rows.size < 3) {
                skipped += 1
                continue
            }
            val absAmounts = rows.map { absLong(it.amountMinor) }
            val median2 = medianTwice(absAmounts)
            val lowerBound = median2.multiply(TWO)
            val upperBound = median2.multiply(THREE)
            val kept = rows.filter { row ->
                val scaled = BigInteger.valueOf(absLong(row.amountMinor)).multiply(FIVE)
                scaled >= lowerBound && scaled <= upperBound
            }
            if (kept.size < 3) {
                skipped += 1
                continue
            }
            val ordered = kept.sortedWith(
                compareBy<TransactionEntity> { it.date }.thenBy { it.id },
            )
            val intervals = (0 until ordered.size - 1).map { index ->
                ChronoUnit.DAYS.between(
                    LocalDate.parse(ordered[index].date),
                    LocalDate.parse(ordered[index + 1].date),
                )
            }
            val medianInterval = roundHalfEvenDiv(medianTwice(intervals), TWO).toLong().toInt()
            val cadence = cadenceFor(medianInterval)
            if (cadence == null) {
                skipped += 1
                continue
            }
            val nextRenewal = LocalDate.parse(ordered.last().date).plusDays(medianInterval.toLong())
            val amountMinor = medianTwice(kept.map { absLong(it.amountMinor) })
                .divide(TWO)
                .toLong()
            val confidence = roundHalfEvenDiv(
                BigInteger.valueOf(kept.size.toLong() * 100L),
                BigInteger.valueOf(rows.size.toLong()),
            ).toInt()
            val merchant = displayMerchant(ordered.first().counterparty ?: merchantKey)

            val candidates = existing
                .filter { it.deletedAt == null && it.currency == currency }
                .sortedWith(
                    compareBy<SubscriptionEntity> { it.createdAt ?: "" }.thenBy { it.id },
                )
            val match = candidates.firstOrNull {
                normalizeMerchant(it.merchant) == merchantKey
            }
            val candidate = DetectedSubscription(
                merchant = merchant,
                amountMinor = amountMinor,
                currency = currency,
                cadence = cadence,
                nextRenewal = nextRenewal.toString(),
                confidence = confidence,
                // The server update payload leaves the existing direction intact.
                direction = match?.direction ?: "expense",
            )
            if (match != null) {
                if (match.status in PROTECTED_SUBSCRIPTION_STATUSES) {
                    skipped += 1
                    continue
                }
                updated.add(UpdatedSubscription(id = match.id, candidate = candidate))
                continue
            }
            created.add(candidate)
        }
        return SubscriptionDetectionOutcome(
            created = created,
            updated = updated,
            skipped = skipped,
        )
    }

    // --- anomalies ---------------------------------------------------------

    fun detectAnomalies(
        transactions: List<TransactionEntity>,
        categories: List<CategoryEntity>,
        subscriptions: List<SubscriptionEntity>,
        fxRates: List<FxRateEntity>,
        baseCurrency: String,
        today: LocalDate = LocalDate.now(),
    ): AnomalyListDto {
        // Anomaly detection is native-currency only on the server: fxRates and
        // baseCurrency stay in the signature for API symmetry.
        val anomalies = mutableListOf<AnomalyDto>()
        anomalies.addAll(detectDuplicateAnomalies(transactions, today))
        anomalies.addAll(detectUnusualAmountAnomalies(transactions, categories, today))
        anomalies.addAll(detectSubscriptionPriceChangeAnomalies(transactions, subscriptions))
        val sorted = anomalies.sortedWith(
            compareByDescending<AnomalyDto> { it.severity == "warning" }
                .thenByDescending { it.date ?: "" },
        ).take(ANOMALY_LIMIT)
        return AnomalyListDto(
            anomalies = sorted,
            summary = deterministicAnomalySummary(sorted),
            aiSummary = null,
            generatedAt = today.atStartOfDay(ZoneOffset.UTC).toInstant().toString(),
        )
    }

    // --- summary -----------------------------------------------------------

    fun deterministicSummary(
        month: String,
        currency: String,
        report: MonthlyReportDto,
        previousReport: MonthlyReportDto,
    ): AISummaryDto {
        val keyPoints = mutableListOf<String>()
        keyPoints.add(
            "Income was ${formatMoney(report.incomeMinor, report.currency)}, expenses were " +
                "${formatMoney(report.expensesMinor, report.currency)} and net was " +
                "${formatMoney(report.netMinor, report.currency)}.",
        )
        if (report.topCategories.isNotEmpty()) {
            val top = report.topCategories.first()
            keyPoints.add(
                "Largest expense category: ${top.name} at " +
                    "${formatMoney(top.amountMinor, report.currency)}.",
            )
        }
        val change = percentChange(report.expensesMinor, previousReport.expensesMinor)
        if (change != null) {
            keyPoints.add(
                "Expenses are $change versus the previous month " +
                    "(${formatMoney(previousReport.expensesMinor, report.currency)}).",
            )
        }
        if (report.budgetVariance.isNotEmpty()) {
            val over = report.budgetVariance.filter { it.alert == "over" }
            val warning = report.budgetVariance.filter { it.alert == "warning" }
            if (over.isNotEmpty() || warning.isNotEmpty()) {
                val parts = mutableListOf<String>()
                if (over.isNotEmpty()) {
                    parts.add(
                        "over budget: " + over.joinToString(", ") {
                            it.categoryName ?: "all expenses"
                        },
                    )
                }
                if (warning.isNotEmpty()) {
                    parts.add(
                        "near limit: " + warning.joinToString(", ") {
                            it.categoryName ?: "all expenses"
                        },
                    )
                }
                keyPoints.add("Budgets need attention (${parts.joinToString("; ")}).")
            } else {
                keyPoints.add("All covering budgets are on track.")
            }
        }
        if (report.subscriptions.count > 0) {
            keyPoints.add(
                "${report.subscriptions.count} active subscriptions cost " +
                    "${formatMoney(report.subscriptions.monthlyMinor, report.currency)} per month.",
            )
        }
        if (report.excludedTransactions > 0) {
            keyPoints.add(
                "${report.excludedTransactions} transactions were excluded because no FX rate " +
                    "was available.",
            )
        }
        val narrative = if (keyPoints.isNotEmpty()) {
            keyPoints.joinToString(" ")
        } else {
            "No activity recorded this month."
        }
        return AISummaryDto(
            month = month,
            currency = currency,
            narrative = narrative,
            keyPoints = keyPoints,
            generatedBy = "deterministic",
        )
    }

    // --- planning helpers --------------------------------------------------

    fun goalMetrics(
        targetMinor: Long,
        progressMinor: Long,
        targetDate: LocalDate,
        today: LocalDate,
    ): GoalMetrics {
        val monthsLeft = maxOf(
            (targetDate.year - today.year) * 12 + (targetDate.monthValue - today.monthValue),
            0,
        )
        val remaining = maxOf(targetMinor - progressMinor, 0)
        val divisor = maxOf(monthsLeft, 1).toLong()
        val required = if (remaining > 0) (remaining + divisor - 1) / divisor else 0
        val buffer = maxOf(progressMinor - targetMinor, 0)
        return GoalMetrics(
            monthsLeft = monthsLeft,
            requiredMonthlyMinor = required,
            bufferMinor = buffer,
        )
    }

    fun addInterval(start: LocalDate, cadence: String): LocalDate {
        if (cadence == "weekly") return start.plusDays(7)
        val months = when (cadence) {
            "monthly" -> 1
            "quarterly" -> 3
            "yearly" -> 12
            else -> return start
        }
        return addMonthsClamped(start, months)
    }

    fun expandOccurrences(
        start: LocalDate,
        recurrence: String,
        until: LocalDate,
    ): List<LocalDate> {
        if (start > until) return emptyList()
        if (recurrence == "none") return listOf(start)
        val dates = mutableListOf<LocalDate>()
        var current = start
        while (current <= until && dates.size < MAX_OCCURRENCES) {
            dates.add(current)
            val next = addInterval(current, recurrence)
            if (!next.isAfter(current)) break
            current = next
        }
        return dates
    }

    // --- allocation --------------------------------------------------------

    fun allocation(
        month: LocalDate,
        currency: String,
        settings: PlanningSettingsEntity,
        transactions: List<TransactionEntity>,
        categories: List<CategoryEntity>,
        accounts: List<AccountEntity>,
        goals: List<GoalEntity>,
        fxRates: List<FxRateEntity>,
        today: LocalDate = LocalDate.now(),
    ): AllocationDto {
        val target = normalizeCurrency(currency)
        val monthStart = month.withDayOfMonth(1)
        val monthEnd = LocalPeriods.addMonths(monthStart, 1)
        val resolver = buildResolver(fxRates)
        val categoryById = categories.associateBy { it.id }
        val startText = monthStart.toString()
        val endText = monthEnd.toString()

        var income = 0L
        val bucketSpent = mutableMapOf("needs" to 0L, "wants" to 0L, "savings" to 0L)
        var uncategorized = 0L

        for (row in transactions) {
            if (row.deletedAt != null || row.transferId != null) continue
            if (row.date < startText || row.date >= endText) continue
            val amount = convertAmount(
                row.amountMinor,
                row.currency,
                target,
                LocalDate.parse(row.date),
                resolver,
            ) ?: continue
            if (amount > 0) {
                income += amount
                continue
            }
            val spent = -amount
            val category = row.categoryId?.let { categoryById[it] }
            val bucket = category?.bucket
            if (bucket != null && bucket in bucketSpent) {
                bucketSpent[bucket] = bucketSpent.getValue(bucket) + spent
            } else if (row.categoryId == null || category == null || bucket == null) {
                uncategorized += spent
            }
        }

        val goalsRequired = goalsRequiredMonthly(
            goals = goals,
            accounts = accounts,
            transactions = transactions,
            targetCurrency = target,
            resolver = resolver,
            today = today,
        )
        val needsTarget = Math.floorDiv(income * settings.needsPct.toLong(), 100L)
        val wantsTarget = Math.floorDiv(income * settings.wantsPct.toLong(), 100L)
        val savingsTarget = maxOf(
            Math.floorDiv(income * settings.savingsPct.toLong(), 100L),
            goalsRequired,
        )
        val pocket = income - bucketSpent.getValue("needs") -
            bucketSpent.getValue("wants") - savingsTarget

        fun bucket(name: String, pct: Int, targetAmount: Long, spent: Long) = AllocationBucketDto(
            bucket = name,
            pct = pct,
            targetMinor = targetAmount,
            spentMinor = spent,
            remainingMinor = targetAmount - spent,
        )

        return AllocationDto(
            month = LocalPeriods.monthLabel(monthStart),
            currency = target,
            incomeMinor = income,
            needs = bucket("needs", settings.needsPct, needsTarget, bucketSpent.getValue("needs")),
            wants = bucket("wants", settings.wantsPct, wantsTarget, bucketSpent.getValue("wants")),
            savings = bucket(
                "savings",
                settings.savingsPct,
                savingsTarget,
                bucketSpent.getValue("savings"),
            ),
            goalsRequiredMonthlyMinor = goalsRequired,
            pocketMinor = pocket,
            uncategorizedSpentMinor = uncategorized,
        )
    }

    // --- runway ------------------------------------------------------------

    fun runway(
        currency: String,
        accounts: List<AccountEntity>,
        transactions: List<TransactionEntity>,
        categories: List<CategoryEntity>,
        fxRates: List<FxRateEntity>,
        today: LocalDate = LocalDate.now(),
    ): RunwayDto {
        val target = normalizeCurrency(currency)
        val resolver = buildResolver(fxRates)
        val totals = accountTotalsByCurrency(accounts, transactions)
        var totalAssets = 0L
        for ((accountCurrency, balance) in totals) {
            val converted = convertAmount(balance, accountCurrency, target, today, resolver)
                ?: continue
            totalAssets += converted
        }

        val currentMonth = today.withDayOfMonth(1)
        val windowStart = LocalPeriods.addMonths(currentMonth, -2)
        val windowEnd = LocalPeriods.addMonths(currentMonth, 1)
        val startText = windowStart.toString()
        val endText = windowEnd.toString()
        val categoryById = categories.associateBy { it.id }

        var essential = 0L
        for (row in transactions) {
            if (row.deletedAt != null || row.transferId != null) continue
            if (row.amountMinor >= 0) continue
            if (row.date < startText || row.date >= endText) continue
            val category = row.categoryId?.let { categoryById[it] }
            if (category == null || category.bucket != "needs") continue
            val converted = convertAmount(
                row.amountMinor,
                row.currency,
                target,
                LocalDate.parse(row.date),
                resolver,
            ) ?: continue
            essential += -converted
        }
        val monthlyEssential = Math.floorDiv(essential, 3L)
        val monthsCovered = if (monthlyEssential > 0) {
            roundToDecimals(totalAssets, monthlyEssential, 2)
        } else {
            null
        }
        return RunwayDto(
            currency = target,
            totalAssetsMinor = totalAssets,
            monthlyEssentialMinor = monthlyEssential,
            monthsCovered = monthsCovered,
            target3MonthsMinor = monthlyEssential * 3,
            target6MonthsMinor = monthlyEssential * 6,
        )
    }

    // --- projection --------------------------------------------------------

    fun projection(
        to: LocalDate,
        scenario: String,
        accounts: List<AccountEntity>,
        transactions: List<TransactionEntity>,
        events: List<PlannedEventEntity>,
        fxRates: List<FxRateEntity>,
        today: LocalDate = LocalDate.now(),
    ): ProjectionDto {
        if (to < today) {
            throw IllegalArgumentException("to must not be in the past")
        }
        data class Bucket(
            val starting: Long,
            var income: Long = 0,
            var expenses: Long = 0,
            val events: MutableList<ProjectionEventDto> = mutableListOf(),
        )

        val buckets = LinkedHashMap<String, Bucket>()
        for ((currency, amount) in accountTotalsByCurrency(accounts, transactions)) {
            buckets[currency] = Bucket(starting = amount)
        }

        val includedEvents = events.filter {
            it.scenario == scenario &&
                it.status in PROJECTION_EVENT_STATUSES &&
                it.includeInProjection
        }
        for (event in includedEvents) {
            val occurrences = expandOccurrences(
                LocalDate.parse(event.date),
                event.recurrence,
                to,
            )
            for (occurrence in occurrences) {
                if (occurrence < today) continue
                val bucket = buckets.getOrPut(event.currency) { Bucket(starting = 0) }
                if (event.direction == "income") {
                    bucket.income += event.amountMinor
                } else {
                    bucket.expenses += event.amountMinor
                }
                bucket.events.add(
                    ProjectionEventDto(
                        id = event.id,
                        name = event.name,
                        date = occurrence.toString(),
                        direction = event.direction,
                        amountMinor = event.amountMinor,
                        currency = event.currency,
                        recurrence = event.recurrence,
                    ),
                )
            }
        }

        val currencies = buckets.entries
            .sortedBy { it.key }
            .map { (currency, bucket) ->
                ProjectionCurrencyDto(
                    currency = currency,
                    startingMinor = bucket.starting,
                    plannedIncomeMinor = bucket.income,
                    plannedExpensesMinor = bucket.expenses,
                    projectedMinor = bucket.starting + bucket.income - bucket.expenses,
                    events = bucket.events.sortedWith(
                        compareBy<ProjectionEventDto> { it.date }.thenBy { it.id },
                    ),
                )
            }
        return ProjectionDto(
            to = to.toString(),
            scenario = scenario,
            currencies = currencies,
        )
    }

    // --- plan vs real ------------------------------------------------------

    fun planVsReal(
        fromMonth: String,
        toMonth: String,
        currency: String,
        transactions: List<TransactionEntity>,
        events: List<PlannedEventEntity>,
        fxRates: List<FxRateEntity>,
    ): PlanVsRealDto {
        val target = normalizeCurrency(currency)
        val startMonth = LocalPeriods.parseMonth(fromMonth)
        val endMonth = LocalPeriods.parseMonth(toMonth)
        if (endMonth < startMonth) {
            throw IllegalArgumentException("from must be before or equal to to")
        }
        val monthCount = (endMonth.year - startMonth.year) * 12 +
            (endMonth.monthValue - startMonth.monthValue) + 1
        if (monthCount > 36) {
            throw IllegalArgumentException("range must span at most 36 months")
        }
        val resolver = buildResolver(fxRates)
        val plannedEvents = events.filter { it.scenario == "base" && it.status != "cancelled" }
        val rows = mutableListOf<PlanVsRealRowDto>()

        for (offset in 0 until monthCount) {
            val monthStart = LocalPeriods.addMonths(startMonth, offset)
            val monthEnd = LocalPeriods.addMonths(monthStart, 1)
            val startText = monthStart.toString()
            val endText = monthEnd.toString()

            var actualIncome = 0L
            var actualExpenses = 0L
            for (row in transactions) {
                if (row.deletedAt != null || row.transferId != null) continue
                if (row.date < startText || row.date >= endText) continue
                val amount = convertAmount(
                    row.amountMinor,
                    row.currency,
                    target,
                    LocalDate.parse(row.date),
                    resolver,
                ) ?: continue
                if (amount > 0) {
                    actualIncome += amount
                } else if (amount < 0) {
                    actualExpenses += -amount
                }
            }

            var plannedIncome = 0L
            var plannedExpenses = 0L
            for (event in plannedEvents) {
                val occurrences = expandOccurrences(
                    LocalDate.parse(event.date),
                    event.recurrence,
                    monthEnd,
                )
                for (occurrence in occurrences) {
                    if (occurrence < monthStart) continue
                    if (occurrence >= monthEnd) break
                    val converted = convertAmount(
                        event.amountMinor,
                        event.currency,
                        target,
                        occurrence,
                        resolver,
                    ) ?: continue
                    if (event.direction == "income") {
                        plannedIncome += converted
                    } else {
                        plannedExpenses += converted
                    }
                }
            }
            val actualNet = actualIncome - actualExpenses
            val plannedNet = plannedIncome - plannedExpenses
            rows.add(
                PlanVsRealRowDto(
                    month = LocalPeriods.monthLabel(monthStart),
                    currency = target,
                    actualIncomeMinor = actualIncome,
                    actualExpensesMinor = actualExpenses,
                    actualNetMinor = actualNet,
                    plannedIncomeMinor = plannedIncome,
                    plannedExpensesMinor = plannedExpenses,
                    plannedNetMinor = plannedNet,
                    differenceMinor = actualNet - plannedNet,
                ),
            )
        }
        return PlanVsRealDto(currency = target, rows = rows)
    }
}

// --- internals --------------------------------------------------------------

private const val MAX_OCCURRENCES = 5_000
private const val ANOMALY_LIMIT = 50
private const val FORECAST_MAX_RENEWAL_STEPS = 5_000

private val ACTIVE_SUBSCRIPTION_STATUSES = setOf("detected", "confirmed")
private val PROTECTED_SUBSCRIPTION_STATUSES = setOf("confirmed", "ignored", "cancelled")
private val PROJECTION_EVENT_STATUSES = setOf("planned", "pending")

private val TWO: BigInteger = BigInteger.valueOf(2)
private val THREE: BigInteger = BigInteger.valueOf(3)
private val FIVE: BigInteger = BigInteger.valueOf(5)

private val CADENCE_BANDS: List<Triple<Int, Int, String>> = listOf(
    Triple(6, 8, "weekly"),
    Triple(27, 32, "monthly"),
    Triple(85, 95, "quarterly"),
    Triple(360, 370, "yearly"),
)

private val ESSENTIAL_CATEGORY_HINTS = listOf(
    "rent",
    "housing",
    "mortgage",
    "grocer",
    "supermarket",
    "food",
    "transport",
    "transit",
    "utilit",
    "bill",
    "insurance",
    "health",
    "aliment",
    "comida",
    "comestible",
    "supermercado",
    "mercado",
    "alquiler",
    "renta",
    "vivienda",
    "hipoteca",
    "transporte",
    "utilidad",
    "servicio",
    "factura",
    "recibo",
    "seguro",
    "salud",
    "farmacia",
    "colegio",
    "educaci",
    "internet",
    "electricidad",
    "agua",
    "gas",
)

private val WHITESPACE = Regex("\\s+")

private val PAYMENT_PREFIXES = listOf(
    "mercado pago",
    "card payment",
    "transferencia",
    "merpago",
    "paypal",
    "purchase",
    "payment to",
    "transfer",
    "mastercard",
    "compra",
    "payment",
    "visa",
    "debit",
    "sepa",
    "pos",
    "dd",
)

private const val EDGE_PUNCTUATION = " -*.,;:_#"

private data class BudgetKey(
    val categoryId: String,
    val currency: String,
    val period: String,
)

private data class WindowTotals(
    val income: Long,
    val expenses: Long,
    val count: Int,
)

private fun normalizeCurrency(value: String): String {
    val normalized = value.trim().uppercase(Locale.ROOT)
    if (normalized.length !in 3..10 || !normalized.all { it in 'A'..'Z' || it in '0'..'9' }) {
        throw IllegalArgumentException("currency must be a 3-10 character uppercase code")
    }
    return normalized
}

private fun buildResolver(fxRates: List<FxRateEntity>): FxResolver = FxResolver(
    fxRates.filter { it.deletedAt == null }.map { row ->
        RateQuote(
            fromCurrency = row.fromCurrency,
            toCurrency = row.toCurrency,
            rateDate = LocalDate.parse(row.rateDate),
            rateMicros = row.rateMicros,
        )
    },
)

private fun ResolvedRate.toAppliedDto(): AppliedFxRateDto = AppliedFxRateDto(
    fromCurrency = fromCurrency,
    toCurrency = toCurrency,
    rateDate = rateDate.toString(),
    rateMicros = rateMicros,
    reciprocal = reciprocal,
)

private fun conversionNote(
    currency: String,
    tracker: ConversionTracker,
    rates: List<AppliedFxRateDto>,
): String = if (tracker.converted > 0 || rates.isNotEmpty()) {
    "Converted ${tracker.converted} transactions to $currency using FX rates; " +
        "${tracker.excluded} transactions in other currencies are excluded because " +
        "no FX rate applies."
} else {
    "Only $currency transactions are included; ${tracker.excluded} transactions in " +
        "other currencies are excluded because no FX rate applies."
}

private fun windowTotals(
    transactions: List<TransactionEntity>,
    start: LocalDate,
    end: LocalDate,
    currency: String,
    resolver: FxResolver,
    tracker: ConversionTracker,
): WindowTotals {
    var income = 0L
    var expenses = 0L
    var count = 0
    val startText = start.toString()
    val endText = end.toString()
    for (row in transactions) {
        if (row.deletedAt != null || row.transferId != null) continue
        if (row.date < startText || row.date >= endText) continue
        if (row.currency == currency) {
            count += 1
            if (row.amountMinor > 0) {
                income += row.amountMinor
            } else if (row.amountMinor < 0) {
                expenses += -row.amountMinor
            }
            continue
        }
        val converted = resolver.convert(
            row.amountMinor,
            row.currency,
            currency,
            LocalDate.parse(row.date),
        )
        if (converted == null) {
            tracker.recordExcluded()
            continue
        }
        val (amount, rate) = converted
        tracker.recordConversion(rate)
        count += 1
        if (amount > 0) {
            income += amount
        } else if (amount < 0) {
            expenses += -amount
        }
    }
    return WindowTotals(income = income, expenses = expenses, count = count)
}

private fun renewalBuckets(
    subscriptions: List<SubscriptionEntity>,
    currency: String,
    windowStart: LocalDate,
    windowEnd: LocalDate,
    resolver: FxResolver,
    tracker: ConversionTracker,
): Map<String, List<RenewalDto>> {
    val active = subscriptions
        .filter { it.deletedAt == null && it.status in ACTIVE_SUBSCRIPTION_STATUSES }
        .sortedWith(
            compareBy<SubscriptionEntity> { it.merchant }.thenBy { it.id },
        )
    val buckets = mutableMapOf<String, MutableList<RenewalDto>>()
    for (subscription in active) {
        var occurrence = LocalDate.parse(subscription.nextRenewal)
        var steps = 0
        while (occurrence < windowStart && steps < FORECAST_MAX_RENEWAL_STEPS) {
            occurrence = advanceRenewal(occurrence, subscription.cadence)
            steps += 1
        }
        while (occurrence < windowEnd && steps < FORECAST_MAX_RENEWAL_STEPS) {
            if (occurrence >= windowStart) {
                val amount: Long? = if (subscription.currency == currency) {
                    subscription.amountMinor
                } else {
                    val converted = resolver.convert(
                        subscription.amountMinor,
                        subscription.currency,
                        currency,
                        occurrence,
                    )
                    if (converted == null) {
                        null
                    } else {
                        tracker.recordRate(converted.second)
                        converted.first
                    }
                }
                if (amount != null) {
                    val label = LocalPeriods.monthLabel(occurrence)
                    buckets.getOrPut(label) { mutableListOf() }.add(
                        RenewalDto(
                            subscriptionId = subscription.id,
                            merchant = subscription.merchant,
                            amountMinor = amount,
                            expectedDate = occurrence.toString(),
                        ),
                    )
                }
            }
            occurrence = advanceRenewal(occurrence, subscription.cadence)
            steps += 1
        }
    }
    return buckets.mapValues { (_, items) ->
        items.sortedWith(
            compareBy<RenewalDto> { it.expectedDate }
                .thenBy { it.merchant }
                .thenBy { it.subscriptionId },
        )
    }
}

private fun advanceRenewal(value: LocalDate, cadence: String): LocalDate = when (cadence) {
    "weekly" -> value.plusDays(7)
    "quarterly" -> addMonthsClamped(value, 3)
    "yearly" -> addMonthsClamped(value, 12)
    else -> addMonthsClamped(value, 1)
}

private fun addMonthsClamped(value: LocalDate, months: Int): LocalDate {
    val total = value.year * 12 + (value.monthValue - 1) + months
    val year = Math.floorDiv(total, 12)
    val month = Math.floorMod(total, 12) + 1
    val day = minOf(value.dayOfMonth, LocalDate.of(year, month, 1).lengthOfMonth())
    return LocalDate.of(year, month, day)
}

private fun convertAmount(
    amountMinor: Long,
    fromCurrency: String,
    toCurrency: String,
    onDate: LocalDate,
    resolver: FxResolver,
): Long? {
    if (fromCurrency == toCurrency) return amountMinor
    val resolved = resolver.resolve(fromCurrency, toCurrency, onDate) ?: return null
    return FxConversion.convertMinor(
        amountMinor,
        resolved.rateMicros,
        reciprocal = resolved.reciprocal,
    )
}

private fun accountTotalsByCurrency(
    accounts: List<AccountEntity>,
    transactions: List<TransactionEntity>,
): Map<String, Long> {
    val sumsByAccount = mutableMapOf<String, Long>()
    for (row in transactions) {
        if (row.deletedAt != null) continue
        sumsByAccount[row.accountId] = (sumsByAccount[row.accountId] ?: 0L) + row.amountMinor
    }
    val totals = LinkedHashMap<String, Long>()
    for (account in accounts) {
        if (account.deletedAt != null || account.archivedAt != null) continue
        val balance = account.openingBalanceMinor + (sumsByAccount[account.id] ?: 0L)
        totals[account.currency] = (totals[account.currency] ?: 0L) + balance
    }
    return totals
}

private fun goalsRequiredMonthly(
    goals: List<GoalEntity>,
    accounts: List<AccountEntity>,
    transactions: List<TransactionEntity>,
    targetCurrency: String,
    resolver: FxResolver,
    today: LocalDate,
): Long {
    val balanceByAccount = mutableMapOf<String, Long>()
    for (row in transactions) {
        if (row.deletedAt != null) continue
        balanceByAccount[row.accountId] = (balanceByAccount[row.accountId] ?: 0L) + row.amountMinor
    }
    var total = 0L
    for (goal in goals) {
        if (goal.deletedAt != null) continue
        val progress = if (goal.accountId == null) {
            0L
        } else {
            val account = accounts.firstOrNull {
                it.id == goal.accountId && it.deletedAt == null
            }
            if (account == null) {
                0L
            } else {
                account.openingBalanceMinor + (balanceByAccount[account.id] ?: 0L)
            }
        }
        val metrics = LocalFormulas.goalMetrics(
            targetMinor = goal.targetMinor,
            progressMinor = progress,
            targetDate = LocalDate.parse(goal.targetDate),
            today = today,
        )
        val required = metrics.requiredMonthlyMinor
        if (required <= 0) continue
        if (goal.currency == targetCurrency) {
            total += required
            continue
        }
        val resolved = resolver.resolve(goal.currency, targetCurrency, today) ?: continue
        total += FxConversion.convertMinor(
            required,
            resolved.rateMicros,
            reciprocal = resolved.reciprocal,
        )
    }
    return total
}

private fun detectDuplicateAnomalies(
    transactions: List<TransactionEntity>,
    today: LocalDate,
): List<AnomalyDto> {
    val windowStart = today.minusDays(180).toString()
    data class DuplicateKey(
        val date: String,
        val amountMinor: Long,
        val currency: String,
        val merchant: String,
    )

    val groups = LinkedHashMap<DuplicateKey, MutableList<TransactionEntity>>()
    for (row in transactions) {
        if (row.deletedAt != null || row.transferId != null) continue
        if (row.date < windowStart) continue
        var merchantKey = normalizeCounterparty(row.counterparty)
        if (merchantKey.isEmpty()) {
            merchantKey = row.description.orEmpty().lowercase(Locale.ROOT).trim()
        }
        if (merchantKey.isEmpty()) continue
        val key = DuplicateKey(row.date, row.amountMinor, row.currency, merchantKey)
        groups.getOrPut(key) { mutableListOf() }.add(row)
    }

    val anomalies = mutableListOf<AnomalyDto>()
    for ((key, group) in groups) {
        if (group.size < 2) continue
        val ordered = group.sortedWith(
            compareBy<TransactionEntity> { it.createdAt ?: "" }.thenBy { it.id },
        )
        val first = ordered.first()
        anomalies.add(
            AnomalyDto(
                id = "duplicate:${key.date}:${key.amountMinor}:${key.currency}:${key.merchant}",
                type = "duplicate",
                severity = "warning",
                title = "Possible duplicate transactions",
                detail = "${ordered.size} transactions on ${key.date} for " +
                    "${formatMinorAmount(key.amountMinor, key.currency)} at " +
                    "${first.counterparty?.takeIf { it.isNotEmpty() } ?: "unknown"}.",
                transactionIds = ordered.map { it.id },
                amountMinor = key.amountMinor,
                currency = key.currency,
                date = key.date,
            ),
        )
    }
    return anomalies
}

private fun detectUnusualAmountAnomalies(
    transactions: List<TransactionEntity>,
    categories: List<CategoryEntity>,
    today: LocalDate,
): List<AnomalyDto> {
    val historyStart = today.minusDays(180).toString()
    val candidateStart = today.minusDays(30).toString()
    val endText = today.toString()
    val categoryNames = categories.associate { it.id to it.name }
    val rows = transactions.filter { row ->
        row.deletedAt == null &&
            row.transferId == null &&
            row.amountMinor < 0 &&
            row.date >= historyStart &&
            row.date <= endText
    }
    val anomalies = mutableListOf<AnomalyDto>()
    for (candidate in rows) {
        if (candidate.date < candidateStart) continue
        val history = rows.filter { row ->
            row.id != candidate.id &&
                row.categoryId == candidate.categoryId &&
                row.currency == candidate.currency &&
                row.date < candidate.date
        }.map { absLong(it.amountMinor) }
        if (history.size < 5) continue
        val median2 = medianTwice(history)
        if (median2.signum() <= 0) continue
        val amount = absLong(candidate.amountMinor)
        val twiceAmount = BigInteger.valueOf(amount).multiply(TWO)
        if (twiceAmount <= median2.multiply(THREE)) continue
        if (twiceAmount.subtract(median2) < BigInteger.valueOf(4000)) continue
        val categoryName = candidate.categoryId?.let { categoryNames[it] }
        val ratio = BigDecimal(twiceAmount)
            .divide(BigDecimal(median2), 1, RoundingMode.HALF_EVEN)
            .toPlainString()
        val medianInt = median2.divide(TWO).toLong()
        anomalies.add(
            AnomalyDto(
                id = "unusual_amount:${candidate.id}",
                type = "unusual_amount",
                severity = "warning",
                title = "Unusual spending amount",
                detail = "Spend of ${formatMinorAmount(amount, candidate.currency)} at " +
                    "${candidate.counterparty?.takeIf { it.isNotEmpty() } ?: "unknown"} is " +
                    "${ratio}x the recent median of " +
                    "${formatMinorAmount(medianInt, candidate.currency)} for " +
                    "${categoryName ?: "this category"}.",
                transactionIds = listOf(candidate.id),
                amountMinor = candidate.amountMinor,
                currency = candidate.currency,
                date = candidate.date,
            ),
        )
    }
    return anomalies
}

private fun detectSubscriptionPriceChangeAnomalies(
    transactions: List<TransactionEntity>,
    subscriptions: List<SubscriptionEntity>,
): List<AnomalyDto> {
    val anomalies = mutableListOf<AnomalyDto>()
    for (subscription in subscriptions) {
        if (subscription.deletedAt != null) continue
        if (subscription.status !in ACTIVE_SUBSCRIPTION_STATUSES) continue
        val pattern = normalizeCounterparty(subscription.merchant)
        if (pattern.isEmpty()) continue
        val recent = transactions
            .filter { row ->
                row.deletedAt == null &&
                    row.transferId == null &&
                    row.currency == subscription.currency &&
                    row.amountMinor < 0
            }
            .sortedWith(
                compareByDescending<TransactionEntity> { it.date }.thenByDescending { it.id },
            )
            .take(100)
        val matching = recent.filter { row ->
            pattern in normalizeCounterparty(row.counterparty) ||
                pattern in normalizeCounterparty(row.description)
        }
        if (matching.isEmpty()) continue
        val latest = matching.first()
        val charged = absLong(latest.amountMinor)
        val difference = absLong(charged - subscription.amountMinor)
        val tolerance = maxOf(
            1L,
            roundHalfEvenDiv(BigInteger.valueOf(subscription.amountMinor), BigInteger.valueOf(100))
                .toLong(),
        )
        if (difference < tolerance) continue
        anomalies.add(
            AnomalyDto(
                id = "subscription_price_change:${subscription.id}:${latest.id}",
                type = "subscription_price_change",
                severity = "warning",
                title = "Subscription price changed",
                detail = "${subscription.merchant} was " +
                    "${formatMinorAmount(subscription.amountMinor, subscription.currency)} and " +
                    "the latest charge on ${latest.date} is " +
                    "${formatMinorAmount(charged, subscription.currency)}.",
                transactionIds = listOf(latest.id),
                subscriptionId = subscription.id,
                amountMinor = latest.amountMinor,
                currency = latest.currency,
                date = latest.date,
            ),
        )
    }
    return anomalies
}

private fun deterministicAnomalySummary(anomalies: List<AnomalyDto>): String {
    if (anomalies.isEmpty()) return "No anomalies detected."
    val counts = anomalies.groupingBy { it.type }.eachCount()
    fun plural(count: Int, singular: String, pluralForm: String): String =
        "$count ${if (count == 1) singular else pluralForm}"

    val parts = mutableListOf<String>()
    counts["duplicate"]?.let { count ->
        if (count > 0) {
            parts.add(plural(count, "possible duplicate group", "possible duplicate groups"))
        }
    }
    counts["unusual_amount"]?.let { count ->
        if (count > 0) parts.add(plural(count, "unusual expense", "unusual expenses"))
    }
    counts["subscription_price_change"]?.let { count ->
        if (count > 0) {
            parts.add(
                plural(count, "subscription price change", "subscription price changes"),
            )
        }
    }
    return "${plural(anomalies.size, "anomaly", "anomalies")} detected: " +
        "${parts.joinToString(", ")}."
}

private fun formatMoney(amountMinor: Long, currency: String): String {
    val sign = if (amountMinor < 0) "-" else ""
    val abs = absLong(amountMinor)
    val units = abs / 100
    val cents = abs % 100
    return "$sign$units.${cents.toString().padStart(2, '0')} $currency"
}

private fun formatMinorAmount(amountMinor: Long, currency: String): String {
    val abs = absLong(amountMinor)
    val units = abs / 100
    val cents = abs % 100
    return "$units.${cents.toString().padStart(2, '0')} $currency"
}

private fun percentChange(current: Long, previous: Long): String? {
    if (previous <= 0) return null
    val numerator = BigInteger.valueOf(current - previous).multiply(BigInteger.valueOf(100))
    val denominator = BigInteger.valueOf(previous)
    val change = BigDecimal(numerator).divide(
        BigDecimal(denominator),
        1,
        RoundingMode.HALF_EVEN,
    )
    val direction = if (numerator.signum() >= 0) "up" else "down"
    return "$direction ${change.abs().toPlainString()}%"
}

private fun roundToDecimals(amount: Long, divisor: Long, scale: Int): Double =
    BigDecimal.valueOf(amount)
        .divide(BigDecimal.valueOf(divisor), scale, RoundingMode.HALF_EVEN)
        .toDouble()

private fun absLong(value: Long): Long = if (value < 0) -value else value

/** Python round(numerator / denominator) with half-to-even, without floats. */
private fun pythonRoundDiv(numerator: Long, denominator: Long): Long =
    roundHalfEvenDiv(BigInteger.valueOf(numerator), BigInteger.valueOf(denominator)).toLong()

private fun roundHalfEvenDiv(numerator: BigInteger, denominator: BigInteger): BigInteger {
    var quotient = numerator.abs().divideAndRemainder(denominator)
    var q = quotient[0]
    val remainder = quotient[1]
    val twiceRemainder = remainder.multiply(TWO)
    val comparison = twiceRemainder.compareTo(denominator)
    if (comparison > 0 || (comparison == 0 && q.testBit(0))) {
        q = q.add(BigInteger.ONE)
    }
    return if (numerator.signum() < 0) q.negate() else q
}

/** Twice the median, kept integral (Python statistics.median semantics). */
private fun medianTwice(values: List<Long>): BigInteger {
    val sorted = values.sorted()
    val size = sorted.size
    return if (size % 2 == 1) {
        BigInteger.valueOf(sorted[size / 2]).multiply(TWO)
    } else {
        BigInteger.valueOf(sorted[size / 2 - 1])
            .add(BigInteger.valueOf(sorted[size / 2]))
    }
}

private fun cadenceFor(interval: Int): String? =
    CADENCE_BANDS.firstOrNull { interval in it.first..it.second }?.third

private fun collapseWhitespace(value: String): String =
    value.trim().replace(WHITESPACE, " ")

private fun normalizeMerchant(value: String): String =
    collapseWhitespace(value).lowercase(Locale.ROOT)

private fun displayMerchant(value: String): String = collapseWhitespace(value)

private fun normalizeCounterparty(value: String?): String {
    if (value == null) return ""
    val collapsed = collapseWhitespace(value)
    val stripped = stripPaymentPrefixes(collapsed)
    return collapseWhitespace(stripped.lowercase(Locale.ROOT))
}

private fun stripPaymentPrefixes(input: String): String {
    var current = input
    var changed = true
    while (changed) {
        changed = false
        val lowered = current.lowercase(Locale.ROOT)
        for (prefix in PAYMENT_PREFIXES) {
            if (!lowered.startsWith(prefix)) continue
            val rest = current.substring(prefix.length)
            val first = rest.firstOrNull()
            if (first == null || (first != '*' && first != ' ' && first != '-' && first != ':')) {
                continue
            }
            val candidate = rest
                .trimStart { it == ' ' || it == '*' || it == '-' || it == ':' }
                .trim()
            if (candidate.isEmpty() || candidate.lowercase(Locale.ROOT) == lowered) continue
            current = candidate
            changed = true
            break
        }
    }
    return current.trim { it in EDGE_PUNCTUATION }
}
