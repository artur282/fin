package com.artur282.fin.ui.features

import com.artur282.fin.data.api.AIAnswerDto
import com.artur282.fin.data.api.AICategorizationRuleDto
import com.artur282.fin.data.api.AICategorizeBulkDto
import com.artur282.fin.data.api.AICategorizeDto
import com.artur282.fin.data.api.AIOCRDto
import com.artur282.fin.data.api.AIOCRRequest
import com.artur282.fin.data.api.AIProviderCreateRequest
import com.artur282.fin.data.api.AIProviderDto
import com.artur282.fin.data.api.AIProviderTestDto
import com.artur282.fin.data.api.AIQuestionRequest
import com.artur282.fin.data.api.AIStatusDto
import com.artur282.fin.data.api.AISummaryDto
import com.artur282.fin.data.api.AISummaryRequest
import com.artur282.fin.data.api.AccountCreateRequest
import com.artur282.fin.data.api.AccountDto
import com.artur282.fin.data.api.AnomalyListDto
import com.artur282.fin.data.api.BudgetCreateRequest
import com.artur282.fin.data.api.BudgetDto
import com.artur282.fin.data.api.BudgetStatusDto
import com.artur282.fin.data.api.BudgetSuggestionDto
import com.artur282.fin.data.api.BudgetUpdateRequest
import com.artur282.fin.data.api.BulkCategorizeDto
import com.artur282.fin.data.api.CategoryCreateRequest
import com.artur282.fin.data.api.CategoryDto
import com.artur282.fin.data.api.FeatureApi
import com.artur282.fin.data.api.ForecastDto
import com.artur282.fin.data.api.GoalCreateRequest
import com.artur282.fin.data.api.GoalDto
import com.artur282.fin.data.api.GoalMilestoneCreateRequest
import com.artur282.fin.data.api.GoalMilestoneDto
import com.artur282.fin.data.api.ImportCommitDto
import com.artur282.fin.data.api.ImportMappingInferDto
import com.artur282.fin.data.api.ImportMappingInferRequest
import com.artur282.fin.data.api.ImportPreviewDto
import com.artur282.fin.data.api.ImportPreviewPdfRequest
import com.artur282.fin.data.api.ImportPreviewRequest
import com.artur282.fin.data.api.PlannedEventCreateRequestDto
import com.artur282.fin.data.api.PlannedEventDto
import com.artur282.fin.data.api.SubscriptionCreateRequest
import com.artur282.fin.data.api.SubscriptionDetectionDto
import com.artur282.fin.data.api.SubscriptionDto
import com.artur282.fin.data.api.SubscriptionUpdateRequest
import com.artur282.fin.data.api.TransactionCreateRequest
import com.artur282.fin.data.api.TransactionDto
import com.artur282.fin.data.api.TransferCreateRequest
import com.artur282.fin.data.api.TransferDto
import com.artur282.fin.data.api.UserDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class FakeCategoriesFeatureApi : FeatureApi {
    var categoryList = emptyList<CategoryDto>()
    var rulesList = emptyList<AICategorizationRuleDto>()
    var deletedRules = mutableListOf<String>()
    var categorizeRequests = mutableListOf<Pair<Boolean, Int>>()
    var categorizeBulkResult = AICategorizeBulkDto()
    var createCategoryRequest: CategoryCreateRequest? = null

    override suspend fun categories(): List<CategoryDto> = categoryList

    override suspend fun createCategory(request: CategoryCreateRequest): CategoryDto {
        createCategoryRequest = request
        return CategoryDto(id = "cat-new", name = request.name, kind = request.kind, bucket = request.bucket)
    }

    override suspend fun updateCategory(
        id: String,
        name: String,
        kind: String,
        bucket: String?,
    ): CategoryDto = CategoryDto(id = id, name = name, kind = kind, bucket = bucket)

    override suspend fun deleteCategory(id: String) = Unit

    override suspend fun categorizationRules(): List<AICategorizationRuleDto> = rulesList

    override suspend fun deleteCategorizationRule(id: String) {
        deletedRules += id
    }

    override suspend fun categorizeBulk(apply: Boolean, limit: Int): AICategorizeBulkDto {
        categorizeRequests += apply to limit
        return categorizeBulkResult
    }

    override suspend fun accounts(): List<AccountDto> = error("unused")

    override suspend fun createAccount(request: AccountCreateRequest): AccountDto = error("unused")

    override suspend fun updateMe(
        preferredLanguage: String?,
        baseCurrency: String?,
        onboardingCompleted: Boolean?,
    ): UserDto = error("unused")

    override suspend fun budgets(): List<BudgetDto> = error("unused")

    override suspend fun budgetStatus(month: String?, period: String?): List<BudgetStatusDto> =
        error("unused")

    override suspend fun budgetSuggestions(months: Int): List<BudgetSuggestionDto> = error("unused")

    override suspend fun createBudget(request: BudgetCreateRequest): BudgetDto = error("unused")

    override suspend fun updateBudget(id: String, request: BudgetUpdateRequest): BudgetDto =
        error("unused")

    override suspend fun deleteBudget(id: String) = error("unused")

    override suspend fun goals(): List<GoalDto> = error("unused")

    override suspend fun createGoal(request: GoalCreateRequest): GoalDto = error("unused")

    override suspend fun updateGoal(
        id: String,
        name: String,
        targetMinor: Long,
        currency: String,
        targetDate: String,
        accountId: String?,
        priority: Int?,
    ): GoalDto = error("unused")

    override suspend fun deleteGoal(id: String) = error("unused")

    override suspend fun goalMilestones(goalId: String): List<GoalMilestoneDto> = error("unused")

    override suspend fun createGoalMilestone(
        goalId: String,
        request: GoalMilestoneCreateRequest,
    ): GoalMilestoneDto = error("unused")

    override suspend fun deleteGoalMilestone(goalId: String, milestoneId: String) = error("unused")

    override suspend fun subscriptions(): List<SubscriptionDto> = error("unused")

    override suspend fun createSubscription(request: SubscriptionCreateRequest): SubscriptionDto =
        error("unused")

    override suspend fun updateSubscription(
        id: String,
        request: SubscriptionUpdateRequest,
    ): SubscriptionDto = error("unused")

    override suspend fun detectSubscriptions(): SubscriptionDetectionDto = error("unused")

    override suspend fun updateSubscriptionStatus(id: String, status: String): SubscriptionDto =
        error("unused")

    override suspend fun deleteSubscription(id: String) = error("unused")

    override suspend fun forecast(months: Int, currency: String?): ForecastDto = error("unused")

    override suspend fun aiStatus(): AIStatusDto = error("unused")

    override suspend fun aiProviders(): List<AIProviderDto> = error("unused")

    override suspend fun createAiProvider(request: AIProviderCreateRequest): AIProviderDto =
        error("unused")

    override suspend fun testAiProvider(id: String): AIProviderTestDto = error("unused")

    override suspend fun deleteAiProvider(id: String) = error("unused")

    override suspend fun aiAsk(request: AIQuestionRequest): AIAnswerDto = error("unused")

    override suspend fun aiSummary(request: AISummaryRequest): AISummaryDto = error("unused")

    override suspend fun anomalies(explain: Boolean): AnomalyListDto = error("unused")

    override suspend fun aiOcr(request: AIOCRRequest): AIOCRDto = error("unused")

    override suspend fun categorizeTransaction(transactionId: String, apply: Boolean): AICategorizeDto =
        error("unused")

    override suspend fun bulkCategorize(
        transactionIds: List<String>,
        categoryId: String?,
    ): BulkCategorizeDto = error("unused")

    override suspend fun inferImportMapping(
        request: ImportMappingInferRequest,
    ): ImportMappingInferDto = error("unused")

    override suspend fun previewImport(request: ImportPreviewRequest): ImportPreviewDto =
        error("unused")

    override suspend fun previewImportPdf(request: ImportPreviewPdfRequest): ImportPreviewDto =
        error("unused")

    override suspend fun commitImport(importId: String): ImportCommitDto = error("unused")

    override suspend fun createTransaction(request: TransactionCreateRequest): TransactionDto =
        error("unused")

    override suspend fun createTransfer(request: TransferCreateRequest): TransferDto =
        error("unused")

    override suspend fun deleteTransfer(id: String) = error("unused")

    override suspend fun createPlannedEvent(request: PlannedEventCreateRequestDto): PlannedEventDto? =
        error("unused")
}

class CategoriesCategorizationViewModelTest {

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
    fun loadFetchesRulesAndDeleteNeedsConfirmation() = runTest(dispatcher) {
        val api = FakeCategoriesFeatureApi()
        api.categoryList = listOf(CategoryDto(id = "c1", name = "Food", kind = "expense"))
        val rule = AICategorizationRuleDto(
            id = "r1",
            matchPattern = "tienda",
            categoryId = "c1",
            categoryName = "Food",
        )
        api.rulesList = listOf(rule)
        val vm = CategoriesViewModel(api)

        vm.load()
        advanceUntilIdle()
        assertEquals(1, vm.state.value.categories.size)
        assertEquals(listOf(rule), vm.state.value.rules)
        assertFalse(vm.state.value.loading)

        vm.requestDeleteRule(rule)
        assertEquals(rule, vm.state.value.ruleDeleteCandidate)
        assertTrue(api.deletedRules.isEmpty())

        vm.confirmDeleteRule()
        advanceUntilIdle()
        assertEquals(listOf("r1"), api.deletedRules)
        assertTrue(vm.state.value.rules.isEmpty())
        assertNull(vm.state.value.ruleDeleteCandidate)
        assertEquals("Categorization rule deleted", vm.state.value.notice)

        vm.requestDeleteRule(rule)
        vm.dismissDeleteRule()
        assertNull(vm.state.value.ruleDeleteCandidate)
        assertTrue(api.deletedRules.size == 1)
    }

    @Test
    fun previewShowsItemsAndEmptyNoticeAndApplyRefreshesLists() = runTest(dispatcher) {
        val api = FakeCategoriesFeatureApi()
        val food = CategoryDto(id = "c1", name = "Food", kind = "expense")
        api.categoryList = listOf(food)
        val existingRule = AICategorizationRuleDto(
            id = "r1",
            matchPattern = "metro",
            categoryId = "c1",
            categoryName = "Food",
        )
        api.rulesList = listOf(existingRule)
        val vm = CategoriesViewModel(api)
        vm.load()
        advanceUntilIdle()

        api.categorizeBulkResult = AICategorizeBulkDto(
            items = listOf(
                AICategorizeDto(
                    transactionId = "t1",
                    categoryId = "c1",
                    categoryName = "Food",
                    confidence = 95,
                    source = "rule",
                    applied = false,
                ),
            ),
            applied = 0,
            remainingUncategorized = 1,
        )
        vm.previewCategorization()
        advanceUntilIdle()
        assertEquals(listOf(false to 20), api.categorizeRequests)
        assertEquals(1, vm.state.value.categorizationPreview?.items?.size)
        assertFalse(vm.state.value.categorizationPreview!!.items.single().applied)
        assertNull(vm.state.value.notice)

        val learned = AICategorizationRuleDto(
            id = "r2",
            matchPattern = "cafe",
            categoryId = "c1",
            categoryName = "Food",
        )
        api.rulesList = listOf(learned, existingRule)
        api.categorizeBulkResult = AICategorizeBulkDto(
            items = listOf(
                AICategorizeDto(
                    transactionId = "t1",
                    categoryId = "c1",
                    categoryName = "Food",
                    confidence = 95,
                    source = "rule",
                    applied = true,
                ),
            ),
            applied = 1,
            remainingUncategorized = 0,
        )
        vm.applyCategorization()
        advanceUntilIdle()
        assertEquals(listOf(false to 20, true to 20), api.categorizeRequests)
        assertEquals(1, vm.state.value.categorizationPreview?.applied)
        assertTrue(vm.state.value.categorizationPreview!!.items.single().applied)
        assertEquals("Applied 1 suggestion · 0 uncategorized remaining", vm.state.value.notice)
        assertEquals(listOf(learned, existingRule), vm.state.value.rules)
        assertEquals(listOf(food), vm.state.value.categories)
        assertFalse(vm.state.value.busy)

        api.categorizeBulkResult = AICategorizeBulkDto()
        vm.previewCategorization()
        advanceUntilIdle()
        assertEquals("No uncategorized transactions to categorize", vm.state.value.notice)
        assertTrue(vm.state.value.categorizationPreview!!.items.isEmpty())
    }

    @Test
    fun categoryCrudStillWorksAlongsideRules() = runTest(dispatcher) {
        val api = FakeCategoriesFeatureApi()
        val food = CategoryDto(id = "c1", name = "Food", kind = "expense", bucket = "needs")
        api.categoryList = listOf(food)
        val vm = CategoriesViewModel(api)
        vm.load()
        advanceUntilIdle()

        vm.openCreate()
        vm.onNameChange("Snacks")
        vm.onKindChange("expense")
        vm.onBucketChange("wants")
        vm.save()
        advanceUntilIdle()
        assertEquals("Snacks", api.createCategoryRequest?.name)
        assertEquals("Category added", vm.state.value.notice)
        assertNull(vm.state.value.form)
        assertEquals(listOf(food), vm.state.value.categories)
    }
}
