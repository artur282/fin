package com.artur282.fin.data.api

/** Server-backed feature endpoints used by the More hub screens (issue #81). */
interface FeatureApi {
    suspend fun categories(): List<CategoryDto>
    suspend fun createCategory(request: CategoryCreateRequest): CategoryDto
    suspend fun updateCategory(
        id: String,
        name: String,
        kind: String,
        bucket: String?,
    ): CategoryDto
    suspend fun deleteCategory(id: String)
    suspend fun accounts(): List<AccountDto>
    suspend fun createAccount(request: AccountCreateRequest): AccountDto
    suspend fun updateMe(
        preferredLanguage: String? = null,
        baseCurrency: String? = null,
        onboardingCompleted: Boolean? = null,
    ): UserDto

    // --- budgets ---
    suspend fun budgets(): List<BudgetDto>
    suspend fun budgetStatus(month: String?, period: String? = null): List<BudgetStatusDto>
    suspend fun budgetSuggestions(months: Int = 3): List<BudgetSuggestionDto>
    suspend fun createBudget(request: BudgetCreateRequest): BudgetDto
    suspend fun updateBudget(id: String, request: BudgetUpdateRequest): BudgetDto
    suspend fun deleteBudget(id: String)

    // --- goals ---
    suspend fun goals(): List<GoalDto>
    suspend fun createGoal(request: GoalCreateRequest): GoalDto
    suspend fun updateGoal(
        id: String,
        name: String,
        targetMinor: Long,
        currency: String,
        targetDate: String,
        accountId: String?,
        priority: Int? = null,
    ): GoalDto
    suspend fun deleteGoal(id: String)
    suspend fun goalMilestones(goalId: String): List<GoalMilestoneDto>
    suspend fun createGoalMilestone(goalId: String, request: GoalMilestoneCreateRequest): GoalMilestoneDto
    suspend fun deleteGoalMilestone(goalId: String, milestoneId: String)

    // --- subscriptions ---
    suspend fun subscriptions(): List<SubscriptionDto>
    suspend fun createSubscription(request: SubscriptionCreateRequest): SubscriptionDto
    suspend fun updateSubscription(id: String, request: SubscriptionUpdateRequest): SubscriptionDto
    suspend fun detectSubscriptions(): SubscriptionDetectionDto
    suspend fun updateSubscriptionStatus(id: String, status: String): SubscriptionDto
    suspend fun deleteSubscription(id: String)

    // --- forecast ---
    suspend fun forecast(months: Int, currency: String?): ForecastDto

    // --- AI ---
    suspend fun aiStatus(): AIStatusDto
    suspend fun aiProviders(): List<AIProviderDto>
    suspend fun createAiProvider(request: AIProviderCreateRequest): AIProviderDto
    suspend fun testAiProvider(id: String): AIProviderTestDto
    suspend fun deleteAiProvider(id: String)
    suspend fun aiAsk(request: AIQuestionRequest): AIAnswerDto
    suspend fun aiSummary(request: AISummaryRequest): AISummaryDto
    suspend fun anomalies(explain: Boolean): AnomalyListDto
    suspend fun aiOcr(request: AIOCRRequest): AIOCRDto
    suspend fun categorizationRules(): List<AICategorizationRuleDto>
    suspend fun deleteCategorizationRule(id: String)
    suspend fun categorizeTransaction(transactionId: String, apply: Boolean = false): AICategorizeDto
    suspend fun categorizeBulk(apply: Boolean = false, limit: Int = 20): AICategorizeBulkDto
    suspend fun bulkCategorize(transactionIds: List<String>, categoryId: String?): BulkCategorizeDto

    // --- imports ---
    suspend fun inferImportMapping(request: ImportMappingInferRequest): ImportMappingInferDto
    suspend fun previewImport(request: ImportPreviewRequest): ImportPreviewDto
    suspend fun previewImportPdf(request: ImportPreviewPdfRequest): ImportPreviewDto
    suspend fun commitImport(importId: String): ImportCommitDto

    // --- transactions (receipts) ---
    suspend fun createTransaction(request: TransactionCreateRequest): TransactionDto
    suspend fun createTransfer(request: TransferCreateRequest): TransferDto
    suspend fun deleteTransfer(id: String)
    suspend fun createPlannedEvent(request: PlannedEventCreateRequestDto): PlannedEventDto? = null
}
