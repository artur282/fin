package com.artur282.fin.ui.features

import com.artur282.fin.data.LedgerReader
import com.artur282.fin.data.SessionApi
import com.artur282.fin.data.SessionRepository
import com.artur282.fin.data.api.AccountBalanceDto
import com.artur282.fin.data.api.AccountDto
import com.artur282.fin.data.api.AIAnswerDto
import com.artur282.fin.data.api.AIOCRDto
import com.artur282.fin.data.api.AIOCRRequest
import com.artur282.fin.data.api.AIProviderCreateRequest
import com.artur282.fin.data.api.AIProviderDto
import com.artur282.fin.data.api.AIProposedActionDto
import com.artur282.fin.data.api.AIProviderTestDto
import com.artur282.fin.data.api.AIQuestionRequest
import com.artur282.fin.data.api.AIStatusDto
import com.artur282.fin.data.api.AISummaryDto
import com.artur282.fin.data.api.AISummaryRequest
import com.artur282.fin.data.api.AnomalyDto
import com.artur282.fin.data.api.AnomalyListDto
import com.artur282.fin.data.api.BudgetCreateRequest
import com.artur282.fin.data.api.BudgetDto
import com.artur282.fin.data.api.BudgetStatusDto
import com.artur282.fin.data.api.BudgetSuggestionDto
import com.artur282.fin.data.api.BudgetUpdateRequest
import com.artur282.fin.data.api.CategoryDto
import com.artur282.fin.data.api.CategoryCreateRequest
import com.artur282.fin.data.api.FeatureApi
import com.artur282.fin.data.api.ForecastDto
import com.artur282.fin.data.api.GoalCreateRequest
import com.artur282.fin.data.api.GoalDto
import com.artur282.fin.data.api.ImportCommitDto
import com.artur282.fin.data.api.ImportMappingDto
import com.artur282.fin.data.api.ImportMappingInferDto
import com.artur282.fin.data.api.ImportMappingInferRequest
import com.artur282.fin.data.api.ImportPreviewDto
import com.artur282.fin.data.api.ImportPreviewRequest
import com.artur282.fin.data.api.ImportRowDto
import com.artur282.fin.data.api.MonthlyReportDto
import com.artur282.fin.data.api.SubscriptionCreateRequest
import com.artur282.fin.data.api.SubscriptionDetectionDto
import com.artur282.fin.data.api.SubscriptionDto
import com.artur282.fin.data.api.SubscriptionUpdateRequest
import com.artur282.fin.data.api.TransactionCreateRequest
import com.artur282.fin.data.api.TransactionDto
import com.artur282.fin.data.api.UserDto
import com.artur282.fin.data.api.AccountCreateRequest
import com.artur282.fin.data.api.PlannedEventCreateRequestDto
import com.artur282.fin.data.api.PlannedEventDto
import com.artur282.fin.testing.FakeProfileStore
import com.artur282.fin.ui.reports.ReportsViewModel
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class FakeFeatureApi : FeatureApi {
    var budgetList = emptyList<BudgetDto>()
    var budgetStatusList = emptyList<BudgetStatusDto>()
    var suggestionList = emptyList<BudgetSuggestionDto>()
    var categoryList = emptyList<CategoryDto>()
    var accountList = emptyList<AccountDto>()
    var goalList = emptyList<GoalDto>()
    var subscriptionList = emptyList<SubscriptionDto>()
    var providerList = emptyList<AIProviderDto>()
    var createdBudget: BudgetCreateRequest? = null
    var updatedBudget: BudgetUpdateRequest? = null
    var createdGoal: GoalCreateRequest? = null
    var updatedGoal: List<String?>? = null
    var createdSubscription: SubscriptionCreateRequest? = null
    var updatedSubscription: Pair<String, SubscriptionUpdateRequest>? = null
    var detectResult = SubscriptionDetectionDto(detected = 1, updated = 2, skipped = 0)
    var forecastResult = ForecastDto(currency = "EUR", method = "average_of_last_3_months", basedOnMonths = 3)
    var forecastMonths = -1
    var forecastCurrency: String? = "unset"
    var askResult = AIAnswerDto(answer = "answer", provider = "mock", model = "mock-1")
    var askRequest: AIQuestionRequest? = null
    var status = AIStatusDto(available = true, providers = 1, masterKey = true)
    var createdProvider: AIProviderCreateRequest? = null
    var testResult = AIProviderTestDto(provider = "mock", ok = true, message = "ok")
    var ocrResult = AIOCRDto(
        merchant = "Shop",
        date = "2026-12-21",
        amountMinor = 1250,
        currency = "EUR",
        suggestedCategoryId = "cat-g",
        suggestedCategoryName = "Groceries",
        suggestedCategorySource = "rule",
        suggestedCategoryConfidence = 95,
    )
    var createdTransaction: TransactionCreateRequest? = null
    var createdPlannedEvent: PlannedEventCreateRequestDto? = null
    var createdAccount: AccountCreateRequest? = null
    var updatedPreferredLanguage: String? = null
    var updatedBaseCurrency: String? = null
    var updatedOnboarding: Boolean? = null
    var inferResult = ImportMappingInferDto(
        mapping = ImportMappingDto(delimiter = ";", dateColumn = "date", amountColumn = "amount"),
        source = "rules",
        confidence = 88,
    )
    var previewRequest: ImportPreviewRequest? = null
    var previewResult = ImportPreviewDto(
        importId = "imp-1",
        rows = listOf(ImportRowDto(rowIndex = 2, error = "bad date")),
        rowsOk = 2,
        rowsError = 1,
        duplicates = 0,
    )
    var commitResult = ImportCommitDto(importId = "imp-1", created = 2, skipped = 0, errors = 1, status = "committed")
    var summaryResult = AISummaryDto(month = "2026-12", currency = "EUR", narrative = "summary", generatedBy = "ai")
    var anomaliesResult = AnomalyListDto(anomalies = listOf(AnomalyDto(id = "a1", title = "Duplicate", detail = "detail")), summary = "1 anomaly detected")
    val deleted = mutableListOf<String>()
    val updatedStatuses = mutableListOf<Pair<String, String>>()

    override suspend fun categories(): List<CategoryDto> = categoryList
    override suspend fun createCategory(request: CategoryCreateRequest): CategoryDto {
        return CategoryDto(id = "cat-new", name = request.name, kind = request.kind, bucket = request.bucket)
    }
    override suspend fun updateCategory(id: String, name: String, kind: String, bucket: String?): CategoryDto {
        return CategoryDto(id = id, name = name, kind = kind, bucket = bucket)
    }
    override suspend fun deleteCategory(id: String) { deleted += id }
    override suspend fun accounts(): List<AccountDto> = accountList
    override suspend fun createAccount(request: AccountCreateRequest): AccountDto {
        createdAccount = request
        return AccountDto(id = "acc-new", name = request.name, type = request.type, currency = request.currency)
    }
    override suspend fun updateMe(
        preferredLanguage: String?,
        baseCurrency: String?,
        onboardingCompleted: Boolean?,
    ): UserDto {
        updatedPreferredLanguage = preferredLanguage
        updatedBaseCurrency = baseCurrency
        updatedOnboarding = onboardingCompleted
        return UserDto(
            id = "user-1",
            email = "qa@example.com",
            baseCurrency = baseCurrency ?: "EUR",
            createdAt = "2026-12-25T00:00:00Z",
            preferredLanguage = preferredLanguage ?: "en",
            onboardingCompleted = onboardingCompleted ?: true,
        )
    }
    override suspend fun budgets(): List<BudgetDto> = budgetList
    override suspend fun budgetStatus(month: String?, period: String?): List<BudgetStatusDto> = budgetStatusList
    override suspend fun budgetSuggestions(months: Int): List<BudgetSuggestionDto> = suggestionList
    override suspend fun createBudget(request: BudgetCreateRequest): BudgetDto {
        createdBudget = request
        return BudgetDto(id = "b-new", categoryId = request.categoryId, period = request.period, amountMinor = request.amountMinor, currency = request.currency, rollover = request.rollover)
    }
    override suspend fun updateBudget(id: String, request: BudgetUpdateRequest): BudgetDto {
        updatedBudget = request
        return BudgetDto(id = id, amountMinor = request.amountMinor ?: 0, currency = request.currency ?: "EUR")
    }
    override suspend fun deleteBudget(id: String) { deleted += id }
    override suspend fun goals(): List<GoalDto> = goalList
    override suspend fun createGoal(request: GoalCreateRequest): GoalDto {
        createdGoal = request
        return GoalDto(id = "g-new", name = request.name, targetMinor = request.targetMinor, currency = request.currency, targetDate = request.targetDate, accountId = request.accountId)
    }
    override suspend fun updateGoal(id: String, name: String, targetMinor: Long, currency: String, targetDate: String, accountId: String?, priority: Int?): GoalDto {
        updatedGoal = listOf(id, name, targetMinor.toString(), currency, targetDate, accountId)
        return GoalDto(id = id, name = name, targetMinor = targetMinor, currency = currency, targetDate = targetDate, accountId = accountId, priority = priority ?: 100)
    }
    override suspend fun deleteGoal(id: String) { deleted += id }
    override suspend fun subscriptions(): List<SubscriptionDto> = subscriptionList
    override suspend fun createSubscription(request: SubscriptionCreateRequest): SubscriptionDto {
        createdSubscription = request
        return SubscriptionDto(
            id = "sub-new",
            merchant = request.merchant,
            amountMinor = request.amountMinor,
            currency = request.currency,
            cadence = request.cadence,
            nextRenewal = request.nextRenewal,
            status = request.status,
            confidence = request.confidence,
            direction = request.direction,
        )
    }
    override suspend fun updateSubscription(id: String, request: SubscriptionUpdateRequest): SubscriptionDto {
        updatedSubscription = id to request
        val current = subscriptionList.firstOrNull { it.id == id }
        return (current ?: SubscriptionDto(id = id, merchant = "", amountMinor = 1, currency = "EUR", nextRenewal = "2026-12-31"))
            .copy(
                merchant = request.merchant ?: current?.merchant ?: "",
                amountMinor = request.amountMinor ?: current?.amountMinor ?: 1,
                currency = request.currency ?: current?.currency ?: "EUR",
                cadence = request.cadence ?: current?.cadence ?: "monthly",
                nextRenewal = request.nextRenewal ?: current?.nextRenewal ?: "2026-12-31",
                status = request.status ?: current?.status ?: "detected",
                confidence = request.confidence ?: current?.confidence ?: 50,
                direction = request.direction ?: current?.direction ?: "expense",
            )
    }
    override suspend fun detectSubscriptions(): SubscriptionDetectionDto = detectResult
    override suspend fun updateSubscriptionStatus(id: String, status: String): SubscriptionDto {
        updatedStatuses += id to status
        return subscriptionList.first { it.id == id }.copy(status = status)
    }
    override suspend fun deleteSubscription(id: String) { deleted += id }
    override suspend fun forecast(months: Int, currency: String?): ForecastDto {
        forecastMonths = months
        forecastCurrency = currency
        return forecastResult
    }
    override suspend fun aiStatus(): AIStatusDto = status
    override suspend fun aiProviders(): List<AIProviderDto> = providerList
    override suspend fun createAiProvider(request: AIProviderCreateRequest): AIProviderDto {
        createdProvider = request
        return AIProviderDto(id = "p-new", provider = request.provider, model = request.model, enabled = request.enabled)
    }
    override suspend fun testAiProvider(id: String): AIProviderTestDto = testResult
    override suspend fun deleteAiProvider(id: String) { deleted += id }
    override suspend fun aiAsk(request: AIQuestionRequest): AIAnswerDto {
        askRequest = request
        return askResult
    }
    override suspend fun aiSummary(request: AISummaryRequest): AISummaryDto = summaryResult
    override suspend fun anomalies(explain: Boolean): AnomalyListDto =
        if (explain) anomaliesResult.copy(aiSummary = "ai explanation") else anomaliesResult
    override suspend fun aiOcr(request: AIOCRRequest): AIOCRDto = ocrResult
    override suspend fun inferImportMapping(request: ImportMappingInferRequest): ImportMappingInferDto = inferResult
    override suspend fun previewImport(request: ImportPreviewRequest): ImportPreviewDto {
        previewRequest = request
        return previewResult
    }
    override suspend fun commitImport(importId: String): ImportCommitDto = commitResult
    override suspend fun createTransaction(request: TransactionCreateRequest): TransactionDto {
        createdTransaction = request
        return TransactionDto(id = "tx-1", accountId = request.accountId, date = request.date, amountMinor = request.amountMinor, currency = request.currency)
    }
    override suspend fun createPlannedEvent(request: PlannedEventCreateRequestDto): PlannedEventDto {
        createdPlannedEvent = request
        return PlannedEventDto(
            id = "pe-1",
            name = request.name,
            date = request.date,
            direction = request.direction,
            amountMinor = request.amountMinor,
            currency = request.currency,
        )
    }
}

private class FakeLedgerReader : LedgerReader {
    override suspend fun accountBalances(): List<AccountBalanceDto> = emptyList()
    override suspend fun monthlyReport(month: String?, currency: String?): MonthlyReportDto =
        MonthlyReportDto(month = month ?: "2026-12", currency = currency ?: "EUR", incomeMinor = 1000, expensesMinor = 500, netMinor = 500)
}

class FeatureViewModelsTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun budgetsLoadUseSuggestionAndValidate() = runTest(dispatcher) {
        val api = FakeFeatureApi()
        api.budgetStatusList = listOf(
            BudgetStatusDto(
                budgetId = "b1", categoryName = "Groceries", currency = "EUR", period = "month",
                windowStart = "2026-12-01", windowEnd = "2027-01-01", amountMinor = 40000,
                spentMinor = 10000, remainingMinor = 30000, percent = 25, alert = "ok",
            ),
        )
        api.suggestionList = listOf(
            BudgetSuggestionDto(
                categoryId = "cat-1", categoryName = "Transport", currency = "EUR",
                monthsConsidered = 3, monthsWithSpending = 3, averageMinor = 4500,
                suggestedAmountMinor = 4600,
            ),
        )
        api.categoryList = listOf(CategoryDto(id = "cat-1", name = "Transport", kind = "expense"))
        val vm = BudgetsViewModel(api, { "EUR" })
        vm.load()
        advanceUntilIdle()
        val loaded = vm.state.value
        assertEquals(1, loaded.statuses.size)
        assertEquals(1, loaded.suggestions.size)
        assertEquals(1, loaded.categories.size)
        assertFalse(loaded.loading)

        vm.saveBudget(BudgetInput(amountMinor = 0, currency = "EUR"))
        advanceUntilIdle()
        assertEquals("Amount must be greater than zero", vm.state.value.validationError)
        assertNull(api.createdBudget)

        vm.useSuggestion(loaded.suggestions.single())
        advanceUntilIdle()
        val req = api.createdBudget
        assertNotNull(req)
        assertEquals("cat-1", req?.categoryId)
        assertEquals(4600L, req?.amountMinor)
        assertEquals("Budget created", vm.state.value.notice)

        vm.saveBudget(BudgetInput(id = "b1", amountMinor = 50000, currency = "EUR", period = "quarter"))
        advanceUntilIdle()
        assertEquals(50000L, api.updatedBudget?.amountMinor)
        assertEquals("quarter", api.updatedBudget?.period)

        vm.deleteBudget("b1")
        advanceUntilIdle()
        assertTrue(api.deleted.contains("b1"))
        assertEquals("Budget deleted", vm.state.value.notice)
    }

    @Test
    fun goalsValidateAndSave() = runTest(dispatcher) {
        val api = FakeFeatureApi()
        api.accountList = listOf(
            AccountDto(id = "acc-1", name = "Cash", type = "cash", currency = "EUR"),
            AccountDto(id = "acc-2", name = "Old", type = "cash", currency = "EUR", archivedAt = "2026-01-01T00:00:00Z"),
        )
        api.goalList = listOf(
            GoalDto(id = "g1", name = "Emergency fund", targetMinor = 600000, currency = "EUR", targetDate = "2027-12-31", progressMinor = 1500000),
        )
        val vm = GoalsViewModel(api, { "EUR" }, today = { LocalDate.of(2026, 12, 21) })
        vm.load()
        advanceUntilIdle()
        assertEquals(1, vm.state.value.goals.size)
        assertEquals(1, vm.state.value.accounts.size)

        assertEquals("Target date must not be in the past", vm.validate("Goal", "500", "EUR", "2020-01-01"))
        assertEquals(FEATURE_CURRENCY_ERROR, vm.validate("Goal", "500", "EU", "2027-01-01"))
        assertNull(vm.validate("Goal", "500", "EUR", "2027-01-01"))

        vm.saveGoal(null, "Goal", "500", "EUR", "2027-01-01", "acc-1")
        advanceUntilIdle()
        assertEquals(500L, api.createdGoal?.targetMinor)
        assertEquals("acc-1", api.createdGoal?.accountId)
        assertEquals("Goal created", vm.state.value.notice)

        vm.saveGoal("g1", "Emergency fund", "700000", "EUR", "2028-01-01", null)
        advanceUntilIdle()
        assertEquals(listOf("g1", "Emergency fund", "700000", "EUR", "2028-01-01", null), api.updatedGoal)

        vm.deleteGoal("g1")
        advanceUntilIdle()
        assertTrue(api.deleted.contains("g1"))
    }

    @Test
    fun subscriptionsDetectConfirmIgnore() = runTest(dispatcher) {
        val api = FakeFeatureApi()
        api.subscriptionList = listOf(
            SubscriptionDto(id = "s1", merchant = "Netflix", amountMinor = 1299, currency = "EUR", nextRenewal = "2027-01-09", status = "detected"),
        )
        val vm = SubscriptionsViewModel(api)
        vm.load()
        advanceUntilIdle()
        assertEquals(1, vm.state.value.items.size)

        vm.detect()
        advanceUntilIdle()
        assertEquals("Detected 1, updated 2, skipped 0", vm.state.value.notice)

        vm.setStatus("s1", "confirmed")
        advanceUntilIdle()
        assertEquals(listOf("s1" to "confirmed"), api.updatedStatuses)
        assertEquals("Subscription confirmed", vm.state.value.notice)

        vm.delete("s1")
        advanceUntilIdle()
        assertTrue(api.deleted.contains("s1"))
    }

    @Test
    fun forecastValidatesCurrencyAndLoadsHorizon() = runTest(dispatcher) {
        val api = FakeFeatureApi()
        val vm = ForecastViewModel(api)
        vm.onCurrencyChange("XX")
        vm.load()
        advanceUntilIdle()
        assertEquals(FEATURE_CURRENCY_ERROR, vm.state.value.validationError)
        assertEquals("unset", api.forecastCurrency)

        vm.onCurrencyChange("usd")
        vm.load()
        advanceUntilIdle()
        assertEquals(6, api.forecastMonths)
        assertEquals("USD", api.forecastCurrency)
        assertEquals("EUR", vm.state.value.forecast?.currency)

        vm.onHorizonChange(12)
        advanceUntilIdle()
        assertEquals(12, api.forecastMonths)
    }

    @Test
    fun categoriesCreateValidateAndDelete() = runTest(dispatcher) {
        val api = FakeFeatureApi()
        val food = CategoryDto(id = "cat-food", name = "Food", kind = "expense", bucket = "needs")
        api.categoryList = listOf(food)
        val vm = CategoriesViewModel(api)
        vm.load()
        advanceUntilIdle()
        assertEquals(1, vm.state.value.categories.size)

        vm.openCreate()
        vm.save()
        advanceUntilIdle()
        assertEquals("Category name is required", vm.state.value.validationError)

        vm.onNameChange("Snacks")
        vm.onKindChange("expense")
        vm.onBucketChange("wants")
        vm.save()
        advanceUntilIdle()
        assertEquals("Category added", vm.state.value.notice)
        assertNull(vm.state.value.form)

        vm.openEdit(food)
        assertEquals("Food", vm.state.value.form?.name)
        assertEquals("needs", vm.state.value.form?.bucket)
        vm.onNameChange("Groceries")
        vm.onBucketChange("savings")
        vm.save()
        advanceUntilIdle()
        assertEquals("Category updated", vm.state.value.notice)

        vm.requestDelete(food)
        vm.confirmDelete()
        advanceUntilIdle()
        assertTrue(api.deleted.contains("cat-food"))
        assertFalse(vm.state.value.categories.any { it.id == "cat-food" })
    }

    @Test
    fun askRequiresQuestionAndShowsAnswer() = runTest(dispatcher) {
        val api = FakeFeatureApi()
        val vm = AskViewModel(api)
        vm.ask()
        advanceUntilIdle()
        assertEquals("Question is required", vm.state.value.validationError)

        vm.onQuestionChange("How much did I spend?")
        vm.ask()
        advanceUntilIdle()
        assertEquals("How much did I spend?", api.askRequest?.question)
        assertEquals("answer", vm.state.value.turns.single().answer?.answer)
        assertFalse(vm.state.value.asking)
    }

    @Test
    fun askThreadSendsHistoryAndConfirmsTransactionAndPlannedDrafts() = runTest(dispatcher) {
        val api = FakeFeatureApi()
        val vm = AskViewModel(api)
        vm.onQuestionChange("First question")
        vm.ask()
        advanceUntilIdle()
        val first = vm.state.value.turns.single()
        assertNotNull(first.answer)

        api.askResult = AIAnswerDto(
            answer = "Review the draft",
            provider = "opencode",
            model = "deepseek-v4.1-flash",
            proposedActions = listOf(
                AIProposedActionDto(
                    kind = "create_transaction",
                    direction = "expense",
                    amountMinor = -1200,
                    amountFormatted = "-12.00 USD",
                    currency = "usd",
                    accountId = "acc-1",
                    accountName = "Cash",
                    date = "2026-12-25",
                    counterparty = "Bodega",
                    categoryId = "cat-1",
                ),
                AIProposedActionDto(
                    kind = "create_planned_event",
                    direction = "income",
                    amountMinor = 50000,
                    amountFormatted = "500.00 USD",
                    currency = "USD",
                    accountId = "acc-1",
                    date = "2027-01-01",
                    name = "Salary",
                    recurrence = "monthly",
                ),
            ),
        )
        vm.addAttachment("transfer.png", "image/png", "aGVsbG8=")
        vm.addAttachment("bad.txt", "text/plain", "aGVsbG8=")
        assertEquals("Attach an image (PNG, JPEG, WebP) or a PDF.", vm.state.value.validationError)
        vm.addAttachment("receipt.png", "image/png", "aGVsbG8=")
        vm.ask()
        advanceUntilIdle()
        val request = api.askRequest
        assertNotNull(request)
        assertEquals("", request?.question)
        assertEquals(2, request?.attachments?.size)
        assertEquals(2, request?.history?.size)
        val turn = vm.state.value.turns.last()
        assertEquals(2, turn.drafts.size)

        vm.confirmDraft(turn.id, 0)
        advanceUntilIdle()
        assertEquals(-1200L, api.createdTransaction?.amountMinor)
        assertEquals("USD", api.createdTransaction?.currency)
        assertEquals("acc-1", api.createdTransaction?.accountId)
        assertTrue(vm.state.value.turns.last().drafts[0].confirmed)

        vm.confirmDraft(turn.id, 1)
        advanceUntilIdle()
        assertEquals("Salary", api.createdPlannedEvent?.name)
        assertEquals(50000L, api.createdPlannedEvent?.amountMinor)
        assertEquals("income", api.createdPlannedEvent?.direction)
        assertEquals("monthly", api.createdPlannedEvent?.recurrence)
        assertTrue(vm.state.value.turns.last().drafts[1].confirmed)

        vm.newChat()
        assertEquals(0, vm.state.value.turns.size)
    }

    @Test
    fun askDraftCanBeDismissedWithoutWriting() = runTest(dispatcher) {
        val api = FakeFeatureApi()
        api.askResult = AIAnswerDto(
            answer = "Draft",
            proposedActions = listOf(
                AIProposedActionDto(
                    kind = "create_transaction",
                    direction = "expense",
                    amountMinor = -1200,
                    currency = "USD",
                    accountId = "acc-1",
                    date = "2026-12-25",
                ),
            ),
        )
        val vm = AskViewModel(api)
        vm.onQuestionChange("Register lunch")
        vm.ask()
        advanceUntilIdle()
        val turn = vm.state.value.turns.single()
        vm.dismissDraft(turn.id, 0)
        assertTrue(vm.state.value.turns.single().drafts.single().dismissed)
        vm.confirmDraft(turn.id, 0)
        advanceUntilIdle()
        assertNull(api.createdTransaction)
    }

    @Test
    fun aiProvidersAddTestAndDelete() = runTest(dispatcher) {
        val api = FakeFeatureApi()
        api.providerList = listOf(AIProviderDto(id = "p1", provider = "mock", model = "mock-1", enabled = true))
        val vm = AiProvidersViewModel(api)
        vm.load()
        advanceUntilIdle()
        assertEquals(1, vm.state.value.status?.providers)
        assertEquals(1, vm.state.value.providers.size)

        vm.addProvider("openai", "", "", "", true)
        advanceUntilIdle()
        assertEquals("Model is required", vm.state.value.validationError)
        assertNull(api.createdProvider)

        vm.addProvider("openai", "gpt-4o-mini", "", "https://example.test", true)
        advanceUntilIdle()
        assertEquals("openai", api.createdProvider?.provider)
        assertNull(api.createdProvider?.apiKey)
        assertEquals("https://example.test", api.createdProvider?.baseUrl)
        assertEquals("Provider added", vm.state.value.notice)

        vm.testProvider("p1")
        advanceUntilIdle()
        assertEquals("OK · ok", vm.state.value.testResults["p1"])

        api.testResult = AIProviderTestDto(provider = "mock", ok = false, message = "boom")
        vm.testProvider("p1")
        advanceUntilIdle()
        assertEquals("Failed · boom", vm.state.value.testResults["p1"])

        vm.deleteProvider("p1")
        advanceUntilIdle()
        assertTrue(api.deleted.contains("p1"))
    }

    @Test
    fun receiptsAnalyzeAndCreateTransaction() = runTest(dispatcher) {
        val api = FakeFeatureApi()
        api.accountList = listOf(AccountDto(id = "acc-1", name = "Cash", type = "cash", currency = "EUR"))
        val vm = ReceiptsViewModel(api)
        vm.load()
        advanceUntilIdle()
        assertEquals("acc-1", vm.state.value.accountId)

        vm.analyze("base64")
        advanceUntilIdle()
        assertEquals("Shop", vm.state.value.result?.merchant)

        vm.createTransaction()
        advanceUntilIdle()
        val req = api.createdTransaction
        assertNotNull(req)
        assertEquals(-1250L, req?.amountMinor)
        assertEquals("cat-g", req?.categoryId)
        assertEquals("Shop", req?.counterparty)
        assertEquals("acc-1", req?.accountId)
        assertTrue(vm.state.value.created)
        assertEquals("Transaction created", vm.state.value.notice)

        api.createdTransaction = null
        api.ocrResult = api.ocrResult.copy(amountMinor = 15000, direction = "income")
        vm.analyze("base64")
        advanceUntilIdle()
        assertEquals("income", vm.state.value.direction)
        vm.setDirection("expense")
        vm.setDirection("income")
        vm.createTransaction()
        advanceUntilIdle()
        assertEquals(15000L, api.createdTransaction?.amountMinor)
    }

    @Test
    fun receiptsRejectInvalidReceiptDate() = runTest(dispatcher) {
        val api = FakeFeatureApi()
        api.accountList = listOf(AccountDto(id = "acc-1", name = "Cash", type = "cash", currency = "EUR"))
        val vm = ReceiptsViewModel(api)
        vm.load()
        advanceUntilIdle()
        api.ocrResult = api.ocrResult.copy(date = "not-a-date")
        vm.analyze("base64")
        advanceUntilIdle()
        vm.createTransaction()
        advanceUntilIdle()
        assertEquals("Receipt date must be YYYY-MM-DD", vm.state.value.validationError)
        assertNull(api.createdTransaction)
    }

    @Test
    fun importsInferPreviewCommit() = runTest(dispatcher) {
        val api = FakeFeatureApi()
        api.accountList = listOf(AccountDto(id = "acc-1", name = "Cash", type = "cash", currency = "EUR"))
        val vm = ImportsViewModel(api)
        vm.load()
        advanceUntilIdle()

        vm.inferMapping()
        advanceUntilIdle()
        assertEquals("Choose a CSV file first", vm.state.value.validationError)

        vm.setFile("import.csv", "date;amount\n2026-12-01;-10\n")
        vm.inferMapping()
        advanceUntilIdle()
        assertEquals(";", vm.state.value.infer?.mapping?.delimiter)

        vm.previewImport()
        advanceUntilIdle()
        val previewReq = api.previewRequest
        assertNotNull(previewReq)
        assertEquals("acc-1", previewReq?.accountId)
        assertEquals("import.csv", previewReq?.filename)
        assertEquals(2, vm.state.value.preview?.rowsOk)
        assertEquals(1, vm.state.value.preview?.rowsError)

        vm.commitImport()
        advanceUntilIdle()
        assertEquals("committed", vm.state.value.commit?.status)
        assertEquals("Import committed: 2 created, 0 skipped", vm.state.value.notice)
    }

    @Test
    fun reportsGenerateSummaryAndAnomalies() = runTest(dispatcher) {
        val api = FakeFeatureApi()
        val session = SessionRepository(
            FakeProfileStore(session = true),
            object : SessionApi {
                override suspend fun logout() {}
            },
        )
        val vm = ReportsViewModel(FakeLedgerReader(), session, api)
        vm.load()
        advanceUntilIdle()
        assertEquals("2026-12", vm.state.value.report?.month)

        vm.generateSummary()
        advanceUntilIdle()
        assertEquals("summary", vm.state.value.summary?.narrative)

        vm.loadAnomalies()
        advanceUntilIdle()
        assertEquals("1 anomaly detected", vm.state.value.anomalies?.summary)
        assertNull(vm.state.value.anomalies?.aiSummary)

        vm.explainAnomalies()
        advanceUntilIdle()
        assertEquals("ai explanation", vm.state.value.anomalies?.aiSummary)
    }
}
