package com.artur282.fin.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.AccountsRepository
import com.artur282.fin.data.FxRatesRepository
import com.artur282.fin.data.MovesRepository
import com.artur282.fin.data.api.AISummaryRequest
import com.artur282.fin.data.api.BudgetCreateRequest
import com.artur282.fin.data.api.CategoryCreateRequest
import com.artur282.fin.data.api.FrameworkAccountDto
import com.artur282.fin.data.api.FrameworkApplyRequestDto
import com.artur282.fin.data.api.FrameworkCategoryDto
import com.artur282.fin.data.api.FrameworkConversionDto
import com.artur282.fin.data.api.FrameworkDraftDto
import com.artur282.fin.data.api.FrameworkEventDto
import com.artur282.fin.data.api.FrameworkGoalDto
import com.artur282.fin.data.api.FrameworkInvestmentDto
import com.artur282.fin.data.api.FrameworkMilestoneDto
import com.artur282.fin.data.api.FrameworkReminderDto
import com.artur282.fin.data.api.GoalCreateRequest
import com.artur282.fin.data.api.ImportMappingDto
import com.artur282.fin.data.api.ImportPreviewRequest
import com.artur282.fin.data.api.InvestmentCreateRequestDto
import com.artur282.fin.data.api.PlannedEventCreateRequestDto
import com.artur282.fin.data.api.PlanningSettingsUpdateDto
import com.artur282.fin.data.api.ReminderCreateRequestDto
import com.artur282.fin.data.api.SubscriptionCreateRequest
import com.artur282.fin.data.api.SubscriptionUpdateRequest
import com.artur282.fin.data.api.TransactionCreateRequest
import com.artur282.fin.data.api.TransferCreateRequest
import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.data.auth.ProfileStore
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.FrameworkDocumentEntity
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.sync.SyncGate
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class FakeProfileStore(initial: LocalProfile) : ProfileStore {
    private var profile: LocalProfile? = initial
    override fun hasSession(): Boolean = false
    override fun localProfile(): LocalProfile? = profile
    override fun saveLocalProfile(profile: LocalProfile) {
        this.profile = profile
    }
    override fun clearLocalProfile() {
        profile = null
    }
    override fun baseCurrency(): String = profile?.baseCurrency ?: "EUR"
    override fun preferredLanguage(): String = profile?.preferredLanguage ?: "en"
    override fun onboardingCompleted(): Boolean = profile?.onboardingCompleted ?: false
    override fun saveLogin(
        baseUrl: String,
        email: String,
        accessToken: String,
        refreshToken: String,
        baseCurrency: String,
    ) = Unit
    override fun clear() = Unit
}

private class FakeLocalAiKeyStore : LocalAiKeyStore {
    private val values = mutableMapOf<String, String>()
    override fun save(providerId: String, apiKey: String) {
        values[providerId] = apiKey
    }
    override fun get(providerId: String): String? = values[providerId]
    override fun delete(providerId: String) {
        values.remove(providerId)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class LocalFeatureApiTest {

    private val today = LocalDate.of(2026, 12, 29)
    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore
    private lateinit var api: LocalFeatureApi
    private lateinit var profileStore: FakeProfileStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = LocalStore(db)
        val gate = SyncGate()
        profileStore = FakeProfileStore(LocalProfile("local-1", "EUR", "en", onboardingCompleted = true))
        val localProfiles = LocalProfileRepository(profileStore, LocalSeedRepository(store))
        val http = HttpClient(
            MockEngine {
                respond(
                    """{"error":{"message":"offline"}}""",
                    HttpStatusCode.ServiceUnavailable,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
            },
        ) {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true; explicitNulls = false })
            }
        }
        val ai = LocalAiRepository(
            store = store,
            keys = FakeLocalAiKeyStore(),
            http = http,
            baseCurrency = { "EUR" },
            today = { today },
        )
        api = LocalFeatureApi(
            store = store,
            gate = gate,
            writer = LocalEntityWriter(store, gate, today = { today }, now = { "2026-12-29T12:00:00Z" }),
            moves = MovesRepository(store, gate, now = { "2026-12-29T12:00:00Z" }),
            accountsRepository = AccountsRepository(store, gate, now = { "2026-12-29T12:00:00Z" }),
            fxRatesRepository = FxRatesRepository(store, gate, now = { "2026-12-29T12:00:00Z" }),
            ledger = LocalLedgerRepository(store, baseCurrency = { profileStore.baseCurrency() }, today = { today }),
            ai = ai,
            localProfiles = localProfiles,
            profiles = profileStore,
            baseCurrency = { profileStore.baseCurrency() },
            today = { today },
            now = { "2026-12-29T12:00:00Z" },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun seedLedger() {
        store.putAccount(
            AccountEntity(
                id = "acc-1",
                name = "Cash",
                type = "cash",
                currency = "EUR",
                openingBalanceMinor = 100_000,
            ),
        )
    }

    @Test
    fun categoriesBudgetsGoalsAndForecastWorkWithoutServer() = runTest {
        seedLedger()
        val food = api.createCategory(CategoryCreateRequest(name = "Food", kind = "expense", bucket = "needs"))
        val salary = api.createCategory(CategoryCreateRequest(name = "Salary", kind = "income"))
        assertEquals(listOf("Food", "Salary"), api.categories().map { it.name })

        api.createTransaction(
            TransactionCreateRequest(
                accountId = "acc-1",
                date = "2026-12-05",
                amountMinor = 200_000,
                currency = "EUR",
                categoryId = salary.id,
                counterparty = "Employer",
            ),
        )
        api.createTransaction(
            TransactionCreateRequest(
                accountId = "acc-1",
                date = "2026-12-06",
                amountMinor = -50_000,
                currency = "EUR",
                categoryId = food.id,
                counterparty = "Market",
            ),
        )

        val budget = api.createBudget(BudgetCreateRequest(food.id, "week", 5_000, "EUR", false))
        val status = api.budgetStatus("2026-12", "week").single { it.budgetId == budget.id }
        assertEquals(50_000L, status.spentMinor)
        assertEquals(-45_000L, status.remainingMinor)
        assertEquals("2026-12-01", status.windowStart)
        assertEquals("2027-01-01", status.windowEnd)

        val goal = api.createGoal(
            GoalCreateRequest(
                name = "Trip",
                targetMinor = 600_000,
                currency = "EUR",
                targetDate = "2027-12-29",
                accountId = "acc-1",
                priority = 10,
            ),
        )
        assertEquals(250_000L, goal.progressMinor)
        assertEquals(12, goal.monthsLeft)
        assertEquals(29_167L, goal.requiredMonthlyMinor)
        assertEquals(0L, goal.bufferMinor)
        assertEquals(10, goal.priority)

        val forecast = api.forecast(3, null)
        assertEquals("insufficient_history", forecast.method)
        assertEquals("EUR", forecast.currency)

        val suggestions = api.budgetSuggestions(3)
        assertNotNull(suggestions)

        val summary = api.aiSummary(AISummaryRequest(month = "2026-12", currency = null))
        assertEquals("2026-12", summary.month)
        assertEquals("deterministic", summary.generatedBy)
        assertTrue(summary.keyPoints.isNotEmpty())
        assertTrue(summary.narrative.contains("Income"))
    }

    @Test
    fun allocationRunwayProjectionAndPlanVsRealUseLocalFormulas() = runTest {
        seedLedger()
        val food = api.createCategory(CategoryCreateRequest(name = "Food", kind = "expense", bucket = "needs"))
        api.createTransaction(
            TransactionCreateRequest("acc-1", "2026-12-05", 200_000, "EUR", categoryId = null),
        )
        api.createTransaction(
            TransactionCreateRequest("acc-1", "2026-12-06", -50_000, "EUR", categoryId = food.id),
        )
        api.createGoal(
            GoalCreateRequest("Trip", 600_000, "EUR", "2027-12-29", "acc-1"),
        )

        val allocation = api.allocation("2026-12", "EUR")
        assertEquals(200_000L, allocation.incomeMinor)
        assertEquals(100_000L, allocation.needs.targetMinor)
        assertEquals(50_000L, allocation.needs.spentMinor)
        assertEquals(110_000L, allocation.pocketMinor)
        assertEquals(29_167L, allocation.goalsRequiredMonthlyMinor)

        val runway = api.runway("EUR")
        assertEquals(250_000L, runway.totalAssetsMinor)
        assertTrue(runway.monthlyEssentialMinor > 0)

        api.createPlannedEvent(
            PlannedEventCreateRequestDto(
                name = "Bonus",
                date = "2027-01-15",
                direction = "income",
                amountMinor = 10_000,
                currency = "EUR",
                recurrence = "none",
                accountId = "acc-1",
            ),
        )
        val projection = api.planningProjection("2027-01-29", "base")
        val eur = projection.currencies.single()
        assertEquals(250_000L, eur.startingMinor)
        assertEquals(10_000L, eur.plannedIncomeMinor)
        assertEquals(260_000L, eur.projectedMinor)
        assertEquals(1, eur.events.size)

        val plan = api.planVsReal("2026-12", "2026-12", "EUR")!!
        val row = plan.rows.single()
        assertEquals("2026-12", row.month)
        assertEquals(200_000L, row.actualIncomeMinor)
        assertEquals(50_000L, row.actualExpensesMinor)
        assertEquals(150_000L, row.actualNetMinor)
    }

    @Test
    fun transactionCreateValidatesAccountCurrencyAndCategorySign() = runTest {
        seedLedger()
        val incomeCategory = api.createCategory(CategoryCreateRequest(name = "Salary", kind = "income"))
        val expenseCategory = api.createCategory(CategoryCreateRequest(name = "Food", kind = "expense"))

        assertEquals(
            "account not found",
            runCatching {
                api.createTransaction(
                    TransactionCreateRequest("missing", "2026-12-01", -100, "EUR"),
                )
            }.exceptionOrNull()?.message,
        )
        assertEquals(
            "transaction currency must match the account currency",
            runCatching {
                api.createTransaction(
                    TransactionCreateRequest("acc-1", "2026-12-01", -100, "USD"),
                )
            }.exceptionOrNull()?.message,
        )
        assertEquals(
            "income categories require a positive amount",
            runCatching {
                api.createTransaction(
                    TransactionCreateRequest(
                        "acc-1", "2026-12-01", -100, "EUR", categoryId = incomeCategory.id,
                    ),
                )
            }.exceptionOrNull()?.message,
        )
        assertEquals(
            "expense categories require a negative amount",
            runCatching {
                api.createTransaction(
                    TransactionCreateRequest(
                        "acc-1", "2026-12-01", 100, "EUR", categoryId = expenseCategory.id,
                    ),
                )
            }.exceptionOrNull()?.message,
        )
        val tx = api.createTransaction(
            TransactionCreateRequest(
                "acc-1",
                "2026-12-01",
                -100,
                "EUR",
                categoryId = expenseCategory.id,
                externalId = "ext-1",
            ),
        )
        assertEquals(-100L, tx.amountMinor)
        assertEquals("ext-1", tx.externalId)
        assertEquals("android", tx.source)
        assertNotNull(store.transaction(tx.id))
    }

    @Test
    fun subscriptionCrudCarriesDirection() = runTest {
        val created = api.createSubscription(
            SubscriptionCreateRequest(
                merchant = "Salary",
                amountMinor = 500_000,
                currency = "EUR",
                cadence = "monthly",
                nextRenewal = "2027-01-01",
                status = "confirmed",
                confidence = 100,
                direction = "income",
            ),
        )
        assertEquals("income", created.direction)
        assertEquals(1, api.subscriptions().size)

        val updated = api.updateSubscription(
            created.id,
            SubscriptionUpdateRequest(status = "ignored", amountMinor = 520_000),
        )
        assertEquals("ignored", updated.status)
        assertEquals(520_000L, updated.amountMinor)
        assertEquals("income", updated.direction)

        api.deleteSubscription(created.id)
        assertTrue(api.subscriptions().isEmpty())
    }

    @Test
    fun importPreviewAndCommitCreateThenSkipDuplicates() = runTest {
        seedLedger()
        val content = "date,amount,description\n2026-12-02,-12.50,Coffee\n2026-12-03,-8.00,Tea\n"
        val infer = api.inferImportMapping(
            com.artur282.fin.data.api.ImportMappingInferRequest("moves.csv", content),
        )
        assertEquals("rules", infer.source)
        assertEquals(",", infer.mapping.delimiter)
        assertEquals("date", infer.mapping.dateColumn)
        assertEquals("amount", infer.mapping.amountColumn)

        val mapping = ImportMappingDto(
            delimiter = ",",
            dateColumn = "date",
            amountColumn = "amount",
            descriptionColumn = "description",
        )
        val preview = api.previewImport(
            ImportPreviewRequest("acc-1", "moves.csv", content, mapping),
        )
        assertEquals(2, preview.rowsOk)
        assertEquals(0, preview.rowsError)
        assertEquals(0, preview.duplicates)

        val commit = api.commitImport(preview.importId)
        assertEquals(2, commit.created)
        assertEquals(0, commit.skipped)
        assertEquals(0, commit.errors)
        assertEquals("committed", commit.status)
        val ledger = store.allTransactions()
        assertEquals(2, ledger.size)
        assertEquals("import", ledger.first().source)
        assertNotNull(ledger.first().externalId)

        val repeatPreview = api.previewImport(
            ImportPreviewRequest("acc-1", "moves.csv", content, mapping),
        )
        assertEquals(2, repeatPreview.duplicates)
        val repeatCommit = api.commitImport(repeatPreview.importId)
        assertEquals(0, repeatCommit.created)
        assertEquals(2, repeatCommit.skipped)
        assertEquals(0, repeatCommit.errors)
        assertEquals(2, store.allTransactions().size)

        val again = api.commitImport(preview.importId)
        assertEquals(0, again.created)
        assertEquals(2, again.skipped)
    }

    @Test
    fun frameworkParseAndApplyCreateLocalRowsOnce() = runTest {
        seedLedger()
        val parsed = api.parseFramework(
            "marco.md",
            "# Marco\n\n## Números base\n\n| Concepto | Valor |\n|---|---|\n| Saldo actual | 1.558 USDC |\n",
        )
        assertEquals("parsed", parsed.status)
        assertEquals("marco.md", parsed.filename)
        assertNotNull(api.latestFramework())

        val draft = FrameworkDraftDto(
            accounts = listOf(FrameworkAccountDto("Savings USD", "USD", 25_000, "savings")),
            categories = listOf(FrameworkCategoryDto("Gym", "wants")),
            goal = FrameworkGoalDto("Fund", 100_000, "EUR", "2027-06-01"),
            milestones = listOf(FrameworkMilestoneDto("First 500", 50_000, "2027-01-01")),
            plannedEvents = listOf(
                FrameworkEventDto("Bonus", "2027-01-15", "income", 10_000, "USD", "base", true, "monthly"),
            ),
            investments = listOf(FrameworkInvestmentDto("World ETF", "etf", 10_000, 12_000, "EUR", "IWDA")),
            reminders = listOf(FrameworkReminderDto("Pay rent", "2027-01-01", "monthly")),
            conversion = FrameworkConversionDto("USD", "EUR", 900_000),
        )
        val json = Json { encodeDefaults = true }
        store.putFrameworkDocument(
            FrameworkDocumentEntity(
                id = "doc-1",
                filename = "marco.md",
                status = "parsed",
                draftJson = json.encodeToString(FrameworkDraftDto.serializer(), draft),
                warningsJson = "[]",
                createdAt = "2026-12-29T13:00:00Z",
                updatedAt = "2026-12-29T13:00:00Z",
            ),
        )

        val applied = api.applyFramework("doc-1", FrameworkApplyRequestDto())
        assertEquals("applied", applied.status)
        assertEquals(1, applied.createdAccounts)
        assertEquals(1, applied.createdCategories)
        assertNotNull(applied.createdGoalId)
        assertEquals(1, applied.createdMilestones)
        assertEquals(1, applied.createdPlannedEvents)
        assertEquals(1, applied.createdInvestments)
        assertEquals(1, applied.createdReminders)
        assertNotNull(applied.createdFxRateId)
        assertEquals("framework", store.allFxRates().first { it.id == applied.createdFxRateId }.source)
        assertEquals(2, store.allAccounts().size)
        assertEquals(listOf("wants"), api.categories().map { it.bucket })
        assertEquals(1, store.allGoals().size)
        assertEquals(1, store.allMilestones().size)
        val event = store.allPlannedEvents().single()
        assertEquals(store.allAccounts().first { it.currency == "USD" }.id, event.accountId)
        assertEquals("applied", api.latestFramework()?.status)

        val failure = runCatching { api.applyFramework("doc-1", FrameworkApplyRequestDto()) }
        assertEquals(
            "framework document was already applied",
            failure.exceptionOrNull()?.message,
        )
    }

    @Test
    fun plannedEventsRemindersInvestmentsAndSettingsWorkLocally() = runTest {
        seedLedger()
        val event = api.createPlannedEvent(
            PlannedEventCreateRequestDto(
                name = "Rent",
                date = "2027-01-01",
                direction = "expense",
                amountMinor = 50_000,
                currency = "EUR",
                recurrence = "monthly",
                accountId = "acc-1",
            ),
        )!!
        assertEquals(1, api.plannedEvents().size)
        api.settlePlannedEvent(event.id)
        val settled = api.plannedEvents().single()
        assertEquals("settled", settled.status)
        assertEquals(-50_000L, store.allTransactions().single().amountMinor)
        assertTrue(runCatching { api.settlePlannedEvent(event.id) }.isFailure)

        val recurring = api.createPlannedEvent(
            PlannedEventCreateRequestDto(
                name = "Gym",
                date = "2027-01-10",
                direction = "expense",
                amountMinor = 2_500,
                currency = "EUR",
                recurrence = "monthly",
                accountId = "acc-1",
            ),
        )!!
        api.postPlannedEvent(recurring.id)
        assertEquals("2027-02-10", api.plannedEvents().first { it.id == recurring.id }.date)

        val reminder = api.createReminder(
            ReminderCreateRequestDto("Pay rent", "2027-01-01", "monthly"),
        )!!
        api.completeReminder(reminder.id)
        assertEquals("2027-02-01", api.reminders().single().dueDate)
        api.deleteReminder(reminder.id)
        assertTrue(api.reminders().isEmpty())

        val investment = api.createInvestment(
            InvestmentCreateRequestDto("ETF", "IWDA", "etf", 10_000, 12_000, "EUR"),
        )!!
        val list = api.investments()!!
        assertEquals(1, list.items.size)
        assertEquals(2_000L, list.totals.single().gainMinor)
        api.deleteInvestment(investment.id)
        assertNull(api.investments()!!.items.firstOrNull())

        assertEquals(50, api.planningSettings()?.needsPct)
        val updated = api.updatePlanningSettings(PlanningSettingsUpdateDto(60, 20, 20, 300_000))!!
        assertEquals(60, updated.needsPct)
        assertEquals(300_000L, updated.expectedMonthlyIncomeMinor)
        assertEquals(
            "needs_pct + wants_pct + savings_pct must equal 100",
            runCatching { api.updatePlanningSettings(PlanningSettingsUpdateDto(60, 30, 20)) }
                .exceptionOrNull()?.message,
        )
    }

    @Test
    fun goalMilestonesComputeReachedFromLinkedAccountProgress() = runTest {
        seedLedger()
        val goal = api.createGoal(
            GoalCreateRequest("Trip", 150_000, "EUR", "2027-12-29", "acc-1"),
        )
        val first = api.createGoalMilestone(
            goal.id,
            com.artur282.fin.data.api.GoalMilestoneCreateRequest("First", 100_000, "2027-06-30"),
        )
        val second = api.createGoalMilestone(
            goal.id,
            com.artur282.fin.data.api.GoalMilestoneCreateRequest("Second", 200_000, null),
        )
        assertTrue(first.reached)
        assertFalse(second.reached)
        val listed = api.goalMilestones(goal.id)
        assertEquals(listOf("First", "Second"), listed.map { it.name })
        assertEquals(listOf(true, false), listed.map { it.reached })

        api.deleteGoalMilestone(goal.id, second.id)
        assertEquals(listOf(first.id), api.goalMilestones(goal.id).map { it.id })
        assertEquals(
            "milestone not found",
            runCatching { api.deleteGoalMilestone(goal.id, second.id) }.exceptionOrNull()?.message,
        )
    }

    @Test
    fun categorizationRulesBulkAndAiCategorizeWorkLocally() = runTest {
        seedLedger()
        val groceries = api.createCategory(CategoryCreateRequest("Groceries", "expense"))
        val other = api.createCategory(CategoryCreateRequest("Other", "expense"))
        val tx = api.createTransaction(
            TransactionCreateRequest(
                "acc-1",
                "2026-12-01",
                -1_500,
                "EUR",
                counterparty = "MERPAGO*TIENDA",
                description = "Purchase",
            ),
        )
        val bulk = api.bulkCategorize(listOf(tx.id, "missing"), groceries.id)
        assertEquals(1, bulk.updated)
        assertEquals(listOf("missing"), bulk.skipped)
        assertEquals(groceries.id, store.transaction(tx.id)?.categoryId)

        val rules = api.categorizationRules()
        assertEquals(1, rules.size)
        assertEquals("tienda", rules.single().matchPattern)
        assertEquals(groceries.id, rules.single().categoryId)

        val second = api.createTransaction(
            TransactionCreateRequest(
                "acc-1",
                "2026-12-02",
                -2_500,
                "EUR",
                counterparty = "MERPAGO*TIENDA",
                description = "Purchase",
            ),
        )
        val suggested = api.categorizeTransaction(second.id, apply = false)
        assertEquals(groceries.id, suggested.categoryId)
        assertEquals("rule", suggested.source)
        assertEquals(95, suggested.confidence)
        assertFalse(suggested.applied)
        assertNull(store.transaction(second.id)?.categoryId)

        val bulkAi = api.categorizeBulk(apply = true, limit = 20)
        assertEquals(1, bulkAi.items.size)
        assertEquals(1, bulkAi.applied)
        assertEquals(0, bulkAi.remainingUncategorized)
        assertEquals(groceries.id, store.transaction(second.id)?.categoryId)

        api.deleteCategorizationRule(rules.single().id)
        assertTrue(api.categorizationRules().isEmpty())
        assertEquals(
            "categorization rule not found",
            runCatching { api.deleteCategorizationRule(rules.single().id) }
                .exceptionOrNull()?.message,
        )
        // Invariant: bulk updated one; second variable above is used here.
        assertTrue(other.id.isNotBlank())
    }

    @Test
    fun localTransfersCreateLinkedLegsAndDeleteBoth() = runTest {
        seedLedger()
        store.putAccount(
            AccountEntity(id = "acc-2", name = "Savings", type = "savings", currency = "EUR"),
        )
        val transfer = api.createTransfer(
            TransferCreateRequest(
                fromAccountId = "acc-1",
                toAccountId = "acc-2",
                date = "2026-12-10",
                amountMinor = 25_000,
                description = "Move to savings",
            ),
        )
        assertEquals("EUR", transfer.fromCurrency)
        assertEquals("EUR", transfer.toCurrency)
        assertEquals(25_000L, transfer.toAmountMinor)
        assertEquals(1_000_000L, transfer.rateMicros)
        val legs = store.allTransactions().filter { it.transferId == transfer.id }
        assertEquals(2, legs.size)
        assertEquals(-25_000L, legs.single { it.amountMinor < 0 }.amountMinor)
        assertEquals(25_000L, legs.single { it.amountMinor > 0 }.amountMinor)
        assertTrue(legs.all { it.source == "transfer" && it.categoryId == null })
        assertTrue(store.outboxForEntity(legs.first().id).isEmpty())

        api.deleteTransfer(transfer.id)
        assertTrue(store.allTransactions().none { it.transferId == transfer.id })
    }

    @Test
    fun updateMePersistsLocalProfilePreferences() = runTest {
        val updated = api.updateMe(preferredLanguage = "es", baseCurrency = "USD", onboardingCompleted = true)
        assertEquals("USD", updated.baseCurrency)
        assertEquals("es", updated.preferredLanguage)
        assertEquals("es", profileStore.localProfile()!!.preferredLanguage)
        assertEquals("USD", profileStore.baseCurrency())
        assertTrue(profileStore.localProfile()!!.onboardingCompleted)
    }
}
