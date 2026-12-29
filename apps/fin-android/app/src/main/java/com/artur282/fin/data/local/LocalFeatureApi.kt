package com.artur282.fin.data.local

import com.artur282.fin.data.AccountInput
import com.artur282.fin.data.AccountsRepository
import com.artur282.fin.data.FxRateInput
import com.artur282.fin.data.FxRatesRepository
import com.artur282.fin.data.MoveInput
import com.artur282.fin.data.MovesRepository
import com.artur282.fin.data.api.AIAnswerDto
import com.artur282.fin.data.api.AICategorizeBulkDto
import com.artur282.fin.data.api.AICategorizeDto
import com.artur282.fin.data.api.AICategorizationRuleDto
import com.artur282.fin.data.api.AIOCRDto
import com.artur282.fin.data.api.AIOCRRequest
import com.artur282.fin.data.api.AIProviderCreateRequest
import com.artur282.fin.data.api.AIProviderDto
import com.artur282.fin.data.api.AIProviderTestDto
import com.artur282.fin.data.api.AIQuestionAttachment
import com.artur282.fin.data.api.AIQuestionRequest
import com.artur282.fin.data.api.AIStatusDto
import com.artur282.fin.data.api.AISummaryDto
import com.artur282.fin.data.api.AISummaryRequest
import com.artur282.fin.data.api.AccountCreateRequest
import com.artur282.fin.data.api.AccountDto
import com.artur282.fin.data.api.AllocationDto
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
import com.artur282.fin.data.api.FrameworkApplyRequestDto
import com.artur282.fin.data.api.FrameworkApplyResultDto
import com.artur282.fin.data.api.FrameworkDocumentDto
import com.artur282.fin.data.api.GoalCreateRequest
import com.artur282.fin.data.api.GoalDto
import com.artur282.fin.data.api.GoalMilestoneCreateRequest
import com.artur282.fin.data.api.GoalMilestoneDto
import com.artur282.fin.data.api.ImportCommitDto
import com.artur282.fin.data.api.ImportMappingDto
import com.artur282.fin.data.api.ImportMappingInferDto
import com.artur282.fin.data.api.ImportMappingInferRequest
import com.artur282.fin.data.api.ImportPreviewDto
import com.artur282.fin.data.api.ImportPreviewPdfRequest
import com.artur282.fin.data.api.ImportPreviewRequest
import com.artur282.fin.data.api.ImportRowDto
import com.artur282.fin.data.api.InvestmentCreateRequestDto
import com.artur282.fin.data.api.InvestmentDto
import com.artur282.fin.data.api.InvestmentListDto
import com.artur282.fin.data.api.InvestmentTotalDto
import com.artur282.fin.data.api.PlanVsRealDto
import com.artur282.fin.data.api.PlannedEventCreateRequestDto
import com.artur282.fin.data.api.PlannedEventDto
import com.artur282.fin.data.api.PlanningApi
import com.artur282.fin.data.api.PlanningSettingsDto
import com.artur282.fin.data.api.PlanningSettingsUpdateDto
import com.artur282.fin.data.api.ProjectionDto
import com.artur282.fin.data.api.ReminderCreateRequestDto
import com.artur282.fin.data.api.ReminderDto
import com.artur282.fin.data.api.RunwayDto
import com.artur282.fin.data.api.SubscriptionCreateRequest
import com.artur282.fin.data.api.SubscriptionDetectionDto
import com.artur282.fin.data.api.SubscriptionDto
import com.artur282.fin.data.api.SubscriptionUpdateRequest
import com.artur282.fin.data.api.TransactionCreateRequest
import com.artur282.fin.data.api.TransactionDto
import com.artur282.fin.data.api.TransferCreateRequest
import com.artur282.fin.data.api.TransferDto
import com.artur282.fin.data.api.UserDto
import com.artur282.fin.data.auth.ProfileStore
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.BudgetEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.CategoryRuleEntity
import com.artur282.fin.data.db.FrameworkDocumentEntity
import com.artur282.fin.data.db.GoalEntity
import com.artur282.fin.data.db.GoalMilestoneEntity
import com.artur282.fin.data.db.InvestmentEntity
import com.artur282.fin.data.db.LocalImportEntity
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.PlannedEventEntity
import com.artur282.fin.data.db.PlanningSettingsEntity
import com.artur282.fin.data.db.ReminderEntity
import com.artur282.fin.data.db.SubscriptionEntity
import com.artur282.fin.data.db.TransactionEntity
import com.artur282.fin.data.sync.SyncGate
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Device-only implementation of FeatureApi + PlanningApi (issue #106).
 *
 * Every screen that uses the remote API in server mode calls this class in a
 * local profile, backed by the Room ledger, the local formulas and the user's
 * own AI provider key. No server URL or token is ever used.
 */
class LocalFeatureApi(
    private val store: LocalStore,
    private val gate: SyncGate,
    private val writer: LocalEntityWriter,
    private val moves: MovesRepository,
    private val accountsRepository: AccountsRepository,
    private val fxRatesRepository: FxRatesRepository,
    private val ledger: LocalLedgerRepository,
    private val ai: LocalAiRepository,
    private val localProfiles: LocalProfileRepository,
    private val profiles: ProfileStore,
    private val baseCurrency: () -> String,
    private val pdfRenderer: PdfPageRenderer? = null,
    private val today: () -> LocalDate = { LocalDate.now() },
    private val now: () -> String = { Instant.now().toString() },
) : FeatureApi, PlanningApi {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    // --- categories --------------------------------------------------------

    override suspend fun categories(): List<CategoryDto> =
        store.activeCategories()
            .sortedWith(compareBy<CategoryEntity> { it.name }.thenBy { it.id })
            .map { it.toDto() }

    override suspend fun createCategory(request: CategoryCreateRequest): CategoryDto =
        writer.createCategory(request.name, request.kind, request.bucket).toDto()

    override suspend fun updateCategory(
        id: String,
        name: String,
        kind: String,
        bucket: String?,
    ): CategoryDto = writer.updateCategory(id, name, kind, bucket).toDto()

    override suspend fun deleteCategory(id: String) {
        writer.deleteCategory(id)
    }

    // --- accounts ----------------------------------------------------------

    override suspend fun accounts(): List<AccountDto> =
        store.allAccounts()
            .filter { it.archivedAt == null }
            .map { it.toDto() }

    override suspend fun createAccount(request: AccountCreateRequest): AccountDto {
        val id = accountsRepository.create(
            AccountInput(
                name = request.name,
                type = request.type,
                currency = request.currency,
                openingBalanceMinor = request.openingBalanceMinor,
            ),
        )
        val row = store.account(id) ?: throw IllegalArgumentException("account not found")
        return row.toDto()
    }

    override suspend fun updateMe(
        preferredLanguage: String?,
        baseCurrency: String?,
        onboardingCompleted: Boolean?,
    ): UserDto {
        if (preferredLanguage != null) localProfiles.changeLanguage(preferredLanguage)
        if (baseCurrency != null) localProfiles.changeBaseCurrency(baseCurrency)
        val current = profiles.localProfile() ?: throw IllegalStateException("There is no local profile")
        if (onboardingCompleted == true) {
            localProfiles.completeOnboarding(
                language = current.preferredLanguage,
                baseCurrency = current.baseCurrency,
            )
        }
        val profile = profiles.localProfile() ?: current
        return UserDto(
            id = profile.profileId,
            email = "local@device",
            baseCurrency = profile.baseCurrency,
            createdAt = "",
            preferredLanguage = profile.preferredLanguage,
            onboardingCompleted = profile.onboardingCompleted,
        )
    }

    // --- budgets -----------------------------------------------------------

    override suspend fun budgets(): List<BudgetDto> =
        store.allBudgets()
            .sortedWith(compareBy<BudgetEntity> { it.createdAt ?: "" }.thenBy { it.id })
            .map { it.toDto() }

    override suspend fun budgetStatus(month: String?, period: String?): List<BudgetStatusDto> =
        ledger.budgetStatus(month, period)

    override suspend fun budgetSuggestions(months: Int): List<BudgetSuggestionDto> {
        if (months !in 1..12) throw IllegalArgumentException("months must be between 1 and 12")
        return LocalFormulas.budgetSuggestions(
            months = months,
            currency = resolveCurrency(null),
            transactions = store.allTransactions(),
            categories = store.allCategories(),
            budgets = store.allBudgets(),
            today = today(),
        )
    }

    override suspend fun createBudget(request: BudgetCreateRequest): BudgetDto =
        writer.createBudget(
            categoryId = request.categoryId,
            period = request.period,
            amountMinor = request.amountMinor,
            currency = request.currency,
            rollover = request.rollover,
        ).toDto()

    override suspend fun updateBudget(id: String, request: BudgetUpdateRequest): BudgetDto {
        val row = store.budget(id)?.takeIf { it.deletedAt == null }
            ?: throw IllegalArgumentException("budget not found")
        return writer.updateBudget(
            id = id,
            categoryId = request.categoryId,
            period = request.period ?: row.period,
            amountMinor = request.amountMinor ?: row.amountMinor,
            currency = request.currency ?: row.currency,
            rollover = request.rollover ?: row.rollover,
        ).toDto()
    }

    override suspend fun deleteBudget(id: String) {
        writer.deleteBudget(id)
    }

    // --- goals -------------------------------------------------------------

    override suspend fun goals(): List<GoalDto> {
        val rows = store.allGoals().sortedWith(compareBy<GoalEntity> { it.createdAt ?: "" }.thenBy { it.id })
        return rows.map { goalDto(it) }
    }

    override suspend fun createGoal(request: GoalCreateRequest): GoalDto {
        val row = writer.createGoal(
            name = request.name,
            targetMinor = request.targetMinor,
            currency = request.currency,
            targetDate = request.targetDate,
            accountId = request.accountId,
            priority = request.priority,
        )
        return goalDto(row)
    }

    override suspend fun updateGoal(
        id: String,
        name: String,
        targetMinor: Long,
        currency: String,
        targetDate: String,
        accountId: String?,
        priority: Int?,
    ): GoalDto {
        val row = writer.updateGoal(id, name, targetMinor, currency, targetDate, accountId, priority)
        return goalDto(row)
    }

    override suspend fun deleteGoal(id: String) {
        writer.deleteGoal(id)
    }

    override suspend fun goalMilestones(goalId: String): List<GoalMilestoneDto> {
        val goal = store.goal(goalId)?.takeIf { it.deletedAt == null }
            ?: throw IllegalArgumentException("goal not found")
        val progress = goalProgress(goal)
        return store.milestonesForGoal(goalId).map { it.toDto(progress) }
    }

    override suspend fun createGoalMilestone(
        goalId: String,
        request: GoalMilestoneCreateRequest,
    ): GoalMilestoneDto {
        val goal = store.goal(goalId)?.takeIf { it.deletedAt == null }
            ?: throw IllegalArgumentException("goal not found")
        val name = request.name.trim()
        if (name.isEmpty() || name.length > 120) {
            throw IllegalArgumentException("Name must be 1 to 120 characters")
        }
        if (request.targetMinor <= 0L) {
            throw IllegalArgumentException("Target must be greater than zero")
        }
        request.targetDate?.let { validateDate(it, "Target date") }
        val stamp = now()
        val row = GoalMilestoneEntity(
            id = UUID.randomUUID().toString(),
            goalId = goalId,
            name = name,
            targetMinor = request.targetMinor,
            targetDate = request.targetDate?.trim()?.takeIf { it.isNotEmpty() },
            createdAt = stamp,
        )
        store.putMilestones(listOf(row))
        return row.toDto(goalProgress(goal))
    }

    override suspend fun deleteGoalMilestone(goalId: String, milestoneId: String) {
        val row = store.milestone(milestoneId)
            ?: throw IllegalArgumentException("milestone not found")
        if (row.goalId != goalId) throw IllegalArgumentException("milestone not found")
        store.deleteMilestone(milestoneId)
    }

    private suspend fun goalProgress(row: GoalEntity): Long {
        if (row.accountId == null) return 0L
        val account = store.account(row.accountId)?.takeIf { it.deletedAt == null } ?: return 0L
        return account.openingBalanceMinor +
            store.allTransactions().filter { it.accountId == account.id }.sumOf { it.amountMinor }
    }

    private suspend fun goalDto(row: GoalEntity): GoalDto {
        var progress = 0L
        if (row.accountId != null) {
            val account = store.account(row.accountId)?.takeIf { it.deletedAt == null }
            if (account != null) {
                progress = account.openingBalanceMinor +
                    store.allTransactions().filter { it.accountId == account.id }.sumOf { it.amountMinor }
            }
        }
        val metrics = LocalFormulas.goalMetrics(
            targetMinor = row.targetMinor,
            progressMinor = progress,
            targetDate = LocalDate.parse(row.targetDate),
            today = today(),
        )
        return GoalDto(
            id = row.id,
            name = row.name,
            targetMinor = row.targetMinor,
            currency = row.currency,
            targetDate = row.targetDate,
            accountId = row.accountId,
            progressMinor = progress,
            priority = row.priority,
            requiredMonthlyMinor = metrics.requiredMonthlyMinor,
            monthsLeft = metrics.monthsLeft,
            bufferMinor = metrics.bufferMinor,
            version = row.version,
            createdAt = row.createdAt,
            updatedAt = row.updatedAt,
            deletedAt = row.deletedAt,
        )
    }

    // --- subscriptions -----------------------------------------------------

    override suspend fun subscriptions(): List<SubscriptionDto> =
        store.allSubscriptions()
            .sortedWith(compareBy<SubscriptionEntity> { it.nextRenewal }.thenBy { it.id })
            .map { it.toDto() }

    override suspend fun createSubscription(request: SubscriptionCreateRequest): SubscriptionDto =
        writer.createSubscription(
            merchant = request.merchant,
            amountMinor = request.amountMinor,
            currency = request.currency,
            cadence = request.cadence,
            nextRenewal = request.nextRenewal,
            status = request.status,
            confidence = request.confidence,
            direction = request.direction,
        ).toDto()

    override suspend fun updateSubscription(
        id: String,
        request: SubscriptionUpdateRequest,
    ): SubscriptionDto = writer.updateSubscription(
        id = id,
        merchant = request.merchant,
        amountMinor = request.amountMinor,
        currency = request.currency,
        cadence = request.cadence,
        nextRenewal = request.nextRenewal,
        status = request.status,
        confidence = request.confidence,
        direction = request.direction,
    ).toDto()

    override suspend fun detectSubscriptions(): SubscriptionDetectionDto {
        val outcome = LocalFormulas.detectSubscriptions(
            transactions = store.allTransactions(),
            categories = store.activeCategories(),
            existing = store.allSubscriptions(),
            today = today(),
        )
        for (candidate in outcome.created) {
            writer.createSubscription(
                merchant = candidate.merchant,
                amountMinor = candidate.amountMinor,
                currency = candidate.currency,
                cadence = candidate.cadence,
                nextRenewal = candidate.nextRenewal,
                status = "detected",
                confidence = candidate.confidence,
                direction = candidate.direction,
            )
        }
        for (updated in outcome.updated) {
            val candidate = updated.candidate
            writer.updateSubscription(
                id = updated.id,
                merchant = candidate.merchant,
                amountMinor = candidate.amountMinor,
                currency = candidate.currency,
                cadence = candidate.cadence,
                nextRenewal = candidate.nextRenewal,
                confidence = candidate.confidence,
                direction = candidate.direction,
            )
        }
        return SubscriptionDetectionDto(
            detected = outcome.created.size,
            updated = outcome.updated.size,
            skipped = outcome.skipped,
        )
    }

    override suspend fun updateSubscriptionStatus(id: String, status: String): SubscriptionDto =
        writer.updateSubscription(id, status = status).toDto()

    override suspend fun deleteSubscription(id: String) {
        writer.deleteSubscription(id)
    }

    // --- forecast ----------------------------------------------------------

    override suspend fun forecast(months: Int, currency: String?): ForecastDto {
        if (months !in 3..12) throw IllegalArgumentException("months must be between 3 and 12")
        return LocalFormulas.forecast(
            months = months,
            currency = resolveCurrency(currency),
            transactions = store.allTransactions(),
            subscriptions = store.allSubscriptions(),
            fxRates = store.allFxRates(),
            today = today(),
        )
    }

    // --- AI ----------------------------------------------------------------

    override suspend fun aiStatus(): AIStatusDto = ai.status()

    override suspend fun aiProviders(): List<AIProviderDto> = ai.providers()

    override suspend fun createAiProvider(request: AIProviderCreateRequest): AIProviderDto =
        ai.createProvider(request)

    override suspend fun testAiProvider(id: String): AIProviderTestDto = ai.testProvider(id)

    override suspend fun deleteAiProvider(id: String) {
        ai.deleteProvider(id)
    }

    override suspend fun aiAsk(request: AIQuestionRequest): AIAnswerDto = ai.ask(request)

    override suspend fun aiSummary(request: AISummaryRequest): AISummaryDto {
        val resolvedCurrency = resolveCurrency(request.currency)
        val month = if (request.month.isNullOrBlank()) {
            today().withDayOfMonth(1)
        } else {
            LocalPeriods.parseMonth(request.month)
        }
        val label = LocalPeriods.monthLabel(month)
        val report = ledger.report(label, resolvedCurrency)
        val previous = ledger.report(LocalPeriods.monthLabel(LocalPeriods.addMonths(month, -1)), resolvedCurrency)
        val base = LocalFormulas.deterministicSummary(label, resolvedCurrency, report, previous)
        return ai.enhanceSummary(base)
    }

    override suspend fun anomalies(explain: Boolean): AnomalyListDto {
        val base = LocalFormulas.detectAnomalies(
            transactions = store.allTransactions(),
            categories = store.allCategories(),
            subscriptions = store.allSubscriptions(),
            fxRates = store.allFxRates(),
            baseCurrency = resolveCurrency(null),
            today = today(),
        )
        return if (explain) ai.explainAnomalies(base) else base
    }

    override suspend fun aiOcr(request: AIOCRRequest): AIOCRDto = ai.ocr(request.imageBase64)

    // Local categorization is filled by the learned-rules engine (issue #107).
    override suspend fun categorizationRules(): List<AICategorizationRuleDto> =
        store.allCategoryRules().map { rule ->
            rule.toDto(store.category(rule.categoryId)?.name ?: "")
        }

    override suspend fun deleteCategorizationRule(id: String) {
        val row = store.categoryRule(id)?.takeIf { it.deletedAt == null }
            ?: throw IllegalArgumentException("categorization rule not found")
        store.putCategoryRule(row.copy(deletedAt = now(), updatedAt = now()))
    }

    override suspend fun categorizeTransaction(transactionId: String, apply: Boolean): AICategorizeDto =
        LocalCategorization.categorize(store, ai, transactionId, apply, now)

    override suspend fun categorizeBulk(apply: Boolean, limit: Int): AICategorizeBulkDto =
        LocalCategorization.categorizeBulk(store, ai, apply, limit, now)

    override suspend fun bulkCategorize(
        transactionIds: List<String>,
        categoryId: String?,
    ): BulkCategorizeDto = LocalCategorization.bulkCategorize(store, transactionIds, categoryId, now)

    private fun CategoryRuleEntity.toDto(categoryName: String): AICategorizationRuleDto =
        AICategorizationRuleDto(
            id = id,
            matchPattern = matchPattern,
            categoryId = categoryId,
            categoryName = categoryName,
            version = version,
            createdAt = createdAt,
            updatedAt = updatedAt,
        )

    // --- imports -----------------------------------------------------------

    override suspend fun inferImportMapping(request: ImportMappingInferRequest): ImportMappingInferDto {
        val content = request.content
        val contentBase64 = request.contentBase64
        if (content != null && contentBase64 != null) {
            throw IllegalArgumentException("request validation failed")
        }
        if (contentBase64 != null) {
            if (!LocalPdfImports.isPdf(request.filename)) {
                throw IllegalArgumentException("content_base64 is only supported for PDF files")
            }
            val bytes = LocalPdfImports.decodeBase64(contentBase64)
            return LocalPdfImports.inferMapping(bytes)
        }
        if (content == null) {
            throw IllegalArgumentException("request validation failed")
        }
        return LocalImports.inferMapping(request.filename, content)
    }

    override suspend fun previewImportPdf(request: ImportPreviewPdfRequest): ImportPreviewDto {
        val account = store.account(request.accountId)?.takeIf { it.deletedAt == null && it.archivedAt == null }
            ?: throw IllegalArgumentException("account not found")
        val bytes = LocalPdfImports.decodeBase64(request.contentBase64)
        val preview = LocalPdfImports.preview(
            accountId = request.accountId,
            filename = request.filename,
            bytes = bytes,
            mapping = request.mapping,
            accountCurrency = account.currency,
            existing = store.allTransactions(),
            renderer = pdfRenderer,
            visionComplete = visionCompletion(),
        )
        return storePreview(account.id, request.filename, request.mapping, preview)
    }

    override suspend fun previewImport(request: ImportPreviewRequest): ImportPreviewDto {
        val account = store.account(request.accountId)?.takeIf { it.deletedAt == null && it.archivedAt == null }
            ?: throw IllegalArgumentException("account not found")
        val preview = LocalImports.preview(
            accountId = request.accountId,
            filename = request.filename,
            content = request.content,
            mapping = request.mapping,
            accountCurrency = account.currency,
            existing = store.allTransactions(),
        )
        return storePreview(account.id, request.filename, request.mapping, preview)
    }

    private suspend fun storePreview(
        accountId: String,
        filename: String,
        mapping: ImportMappingDto,
        preview: LocalImportPreview,
    ): ImportPreviewDto {
        val importId = UUID.randomUUID().toString()
        store.putLocalImport(
            LocalImportEntity(
                id = importId,
                accountId = accountId,
                filename = filename,
                mappingJson = json.encodeToString(mapping),
                rowsJson = json.encodeToString(ListSerializer(ImportRowDto.serializer()), preview.rows),
                rowsOk = preview.rowsOk,
                rowsError = preview.rowsError,
                status = "previewed",
                createdAt = now(),
                committedAt = null,
            ),
        )
        return ImportPreviewDto(
            importId = importId,
            rows = preview.rows,
            rowsOk = preview.rowsOk,
            rowsError = preview.rowsError,
            duplicates = preview.duplicates,
        )
    }

    private suspend fun visionCompletion(): (suspend (String, String, String) -> String?)? {
        val enabled = runCatching { store.allLocalAiProviders() }.getOrNull()
        if (enabled == null) return null
        val first = enabled.firstOrNull { it.enabled } ?: return null
        if (!localAiSupportsVision(first.provider)) {
            return { _, _, _ ->
                throw LocalPdfImportException(
                    "AI provider does not support vision",
                    reason = "unsupported_provider",
                )
            }
        }
        return { systemPrompt, userPrompt, imageJpegBase64 ->
            ai.complete(
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                attachments = listOf(
                    AIQuestionAttachment(
                        filename = "page.jpg",
                        mediaType = "image/jpeg",
                        dataBase64 = imageJpegBase64,
                    ),
                ),
            )?.text
        }
    }

    override suspend fun commitImport(importId: String): ImportCommitDto {
        val record = store.localImport(importId)
            ?: throw IllegalArgumentException("import not found")
        if (record.status == "committed") {
            return ImportCommitDto(
                importId = importId,
                created = 0,
                skipped = record.rowsOk,
                errors = record.rowsError,
                status = "committed",
            )
        }
        val account = store.account(record.accountId)?.takeIf { it.deletedAt == null }
            ?: throw IllegalArgumentException("account not found")
        val rows = runCatching {
            json.decodeFromString(ListSerializer(ImportRowDto.serializer()), record.rowsJson)
        }.getOrElse { throw IllegalArgumentException("import rows could not be read") }
        val seen = store.allTransactions()
            .mapNotNull { it.externalId }
            .toMutableSet()
        var created = 0
        var skipped = 0
        var errors = 0
        for (row in rows) {
            if (row.error != null || row.date == null || row.amountMinor == null ||
                row.currency == null || row.externalId == null
            ) {
                errors += 1
                continue
            }
            if (row.externalId in seen) {
                skipped += 1
                continue
            }
            val currency = normalizeCurrency(row.currency) ?: run {
                errors += 1
                continue
            }
            if (currency != account.currency) {
                errors += 1
                continue
            }
            val outcome = runCatching {
                moves.create(
                    MoveInput(
                        accountId = account.id,
                        date = row.date,
                        amountMinor = row.amountMinor,
                        counterparty = row.counterparty,
                        description = row.description,
                        externalId = row.externalId,
                        source = "import",
                    ),
                )
            }
            if (outcome.isSuccess) {
                seen.add(row.externalId)
                created += 1
            } else {
                errors += 1
            }
        }
        store.putLocalImport(
            record.copy(
                status = "committed",
                rowsOk = created + skipped,
                rowsError = errors,
                committedAt = now(),
            ),
        )
        return ImportCommitDto(
            importId = importId,
            created = created,
            skipped = skipped,
            errors = errors,
            status = "committed",
        )
    }

    // --- transactions ------------------------------------------------------

    override suspend fun createTransaction(request: TransactionCreateRequest): TransactionDto {        val account = store.account(request.accountId)?.takeIf { it.deletedAt == null }
            ?: throw IllegalArgumentException("account not found")
        val currency = normalizeCurrency(request.currency)
            ?: throw IllegalArgumentException("currency must be a 3-10 character uppercase code")
        if (currency != account.currency) {
            throw IllegalArgumentException("transaction currency must match the account currency")
        }
        if (request.amountMinor == 0L) {
            throw IllegalArgumentException("amount_minor must not be zero")
        }
        if (request.categoryId != null) {
            val category = store.category(request.categoryId)?.takeIf { it.deletedAt == null }
                ?: throw IllegalArgumentException("category not found")
            if (category.kind == "income" && request.amountMinor <= 0L) {
                throw IllegalArgumentException("income categories require a positive amount")
            }
            if (category.kind == "expense" && request.amountMinor >= 0L) {
                throw IllegalArgumentException("expense categories require a negative amount")
            }
        }
        val id = moves.create(
            MoveInput(
                accountId = request.accountId,
                date = request.date,
                amountMinor = request.amountMinor,
                counterparty = request.counterparty,
                description = request.description,
                categoryId = request.categoryId,
                notes = request.notes,
                externalId = request.externalId,
                source = request.source,
            ),
        )
        val row = store.transaction(id) ?: throw IllegalStateException("transaction was not saved")
        return row.toDto()
    }

    override suspend fun createPlannedEvent(request: PlannedEventCreateRequestDto): PlannedEventDto? {
        val row = savePlannedEvent(request)
        return row.toDto()
    }

    override suspend fun createTransfer(request: TransferCreateRequest): TransferDto =
        LocalTransfers.create(store, gate, request, now)

    override suspend fun deleteTransfer(id: String) {
        LocalTransfers.delete(store, gate, id, now)
    }

    // --- planning ----------------------------------------------------------

    override suspend fun allocation(month: String?, currency: String?): AllocationDto {
        val monthStart = if (month.isNullOrBlank()) today().withDayOfMonth(1) else LocalPeriods.parseMonth(month)
        return LocalFormulas.allocation(
            month = monthStart,
            currency = resolveCurrency(currency),
            settings = store.planningSettings(),
            transactions = store.allTransactions(),
            categories = store.allCategories(),
            accounts = store.allAccounts(),
            goals = store.allGoals(),
            fxRates = store.allFxRates(),
            today = today(),
        )
    }

    override suspend fun runway(currency: String?): RunwayDto = LocalFormulas.runway(
        currency = resolveCurrency(currency),
        accounts = store.allAccounts(),
        transactions = store.allTransactions(),
        categories = store.allCategories(),
        fxRates = store.allFxRates(),
        today = today(),
    )

    override suspend fun planningProjection(to: String?, scenario: String?): ProjectionDto {
        val target = if (to.isNullOrBlank()) {
            today()
        } else {
            runCatching { LocalDate.parse(to.trim()) }.getOrElse {
                throw IllegalArgumentException("to must use YYYY-MM-DD")
            }
        }
        if (target.isBefore(today())) throw IllegalArgumentException("to must not be in the past")
        val cleanScenario = scenario?.trim()?.takeIf { it.isNotEmpty() } ?: "base"
        return LocalFormulas.projection(
            to = target,
            scenario = cleanScenario,
            accounts = store.allAccounts(),
            transactions = store.allTransactions(),
            events = store.allPlannedEvents(),
            fxRates = store.allFxRates(),
            today = today(),
        )
    }

    override suspend fun plannedEvents(): List<PlannedEventDto> =
        store.allPlannedEvents()
            .sortedWith(compareBy<PlannedEventEntity> { it.date }.thenBy { it.id })
            .map { it.toDto() }

    override suspend fun parseFramework(filename: String, content: String): FrameworkDocumentDto {
        if (content.isBlank()) throw IllegalArgumentException("content must not be empty")
        val cleanName = filename.trim().ifEmpty { "framework.md" }
        val deterministic = LocalFrameworkParser.parse(cleanName, content, baseCurrency(), today())
        val augmented = runCatching { ai.parseFrameworkWithAi(cleanName, content, baseCurrency()) }.getOrNull()
        val parsed = augmented ?: deterministic
        val id = UUID.randomUUID().toString()
        val stamp = now()
        val row = FrameworkDocumentEntity(
            id = id,
            filename = cleanName,
            status = "parsed",
            draftJson = json.encodeToString(FrameworkDraftDtoSerializer, parsed.draft),
            warningsJson = json.encodeToString(ListSerializer(String.serializer()), parsed.warnings),
            provider = null,
            model = null,
            createdAt = stamp,
            updatedAt = stamp,
            appliedAt = null,
        )
        store.putFrameworkDocument(row)
        return row.toDto(parsed.draft, parsed.warnings)
    }

    override suspend fun latestFramework(): FrameworkDocumentDto? =
        store.latestFrameworkDocument()?.let { row ->
            val draft = runCatching {
                json.decodeFromString(FrameworkDraftDtoSerializer, row.draftJson)
            }.getOrNull() ?: return null
            val warnings = runCatching {
                json.decodeFromString(ListSerializer(String.serializer()), row.warningsJson)
            }.getOrDefault(emptyList())
            row.toDto(draft, warnings)
        }

    override suspend fun applyFramework(
        documentId: String,
        request: FrameworkApplyRequestDto,
    ): FrameworkApplyResultDto {
        val doc = store.frameworkDocument(documentId)
            ?: throw IllegalArgumentException("framework document not found")
        if (doc.status == "applied") {
            throw IllegalArgumentException("framework document was already applied")
        }
        val draft = runCatching {
            json.decodeFromString(FrameworkDraftDtoSerializer, doc.draftJson)
        }.getOrElse { throw IllegalArgumentException("framework document could not be read") }
        val nowDate = today()
        val stamp = now()

        var createdAccounts = 0
        var createdCategories = 0
        var createdGoalId: String? = null
        var createdMilestones = 0
        var createdEvents = 0
        var createdInvestments = 0
        var createdReminders = 0
        var createdFxRateId: String? = null

        val existingAccounts = store.allAccounts()
        val accountKeys = existingAccounts
            .map { it.name.trim().lowercase(Locale.ROOT) to it.currency.uppercase(Locale.ROOT) }
            .toMutableSet()
        val accountsByCurrency = LinkedHashMap<String, String>()
        for (row in existingAccounts) {
            accountsByCurrency.putIfAbsent(row.currency.uppercase(Locale.ROOT), row.id)
        }
        if (request.applyAccounts) {
            for (account in draft.accounts) {
                val currency = account.currency.trim().uppercase(Locale.ROOT)
                val key = account.name.trim().lowercase(Locale.ROOT) to currency
                if (key in accountKeys) continue
                val id = accountsRepository.create(
                    AccountInput(
                        name = account.name,
                        type = account.type.ifBlank { "checking" },
                        currency = currency,
                        openingBalanceMinor = account.balanceMinor,
                    ),
                )
                createdAccounts += 1
                accountKeys.add(key)
                accountsByCurrency.putIfAbsent(currency, id)
            }
        }

        if (request.applyCategories) {
            val existingCategories = store.activeCategories()
                .map { it.name.trim().lowercase(Locale.ROOT) }
                .toMutableSet()
            for (category in draft.categories) {
                val key = category.name.trim().lowercase(Locale.ROOT)
                if (key.isEmpty() || key in existingCategories) continue
                writer.createCategory(category.name, "expense", category.bucket)
                createdCategories += 1
                existingCategories.add(key)
            }
        }

        if (request.applyGoal && draft.goal != null) {
            val goal = draft.goal
            val parsedDate = goal.targetDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            val targetDate = if (parsedDate == null || parsedDate.isBefore(nowDate)) {
                nowDate.plusDays(365)
            } else {
                parsedDate
            }
            val row = writer.createGoal(
                name = goal.name,
                targetMinor = goal.targetMinor,
                currency = goal.currency,
                targetDate = targetDate.toString(),
                accountId = null,
                priority = 100,
            )
            createdGoalId = row.id
            if (draft.milestones.isNotEmpty()) {
                store.putMilestones(
                    draft.milestones.map { milestone ->
                        GoalMilestoneEntity(
                            id = UUID.randomUUID().toString(),
                            goalId = row.id,
                            name = milestone.name,
                            targetMinor = milestone.targetMinor,
                            targetDate = milestone.targetDate,
                            createdAt = stamp,
                        )
                    },
                )
                createdMilestones = draft.milestones.size
            }
        }

        if (request.applyPlannedEvents) {
            for (event in draft.plannedEvents) {
                val id = UUID.randomUUID().toString()
                store.putPlannedEvent(
                    PlannedEventEntity(
                        id = id,
                        name = event.name,
                        date = event.date,
                        direction = event.direction,
                        amountMinor = event.amountMinor,
                        currency = event.currency,
                        scenario = event.scenario.ifBlank { "base" },
                        status = "planned",
                        includeInProjection = event.includeInProjection,
                        recurrence = event.recurrence,
                        accountId = accountsByCurrency[event.currency.uppercase(Locale.ROOT)],
                        categoryId = null,
                        counterparty = null,
                        notes = "Imported from framework document",
                        createdAt = stamp,
                    ),
                )
                createdEvents += 1
            }
        }

        if (request.applyInvestments) {
            for (investment in draft.investments) {
                val id = UUID.randomUUID().toString()
                store.putInvestment(
                    InvestmentEntity(
                        id = id,
                        name = investment.name,
                        symbol = investment.symbol,
                        assetClass = investment.assetClass,
                        investedMinor = investment.investedMinor,
                        currentValueMinor = investment.currentValueMinor,
                        currency = investment.currency,
                        notes = null,
                        createdAt = stamp,
                    ),
                )
                createdInvestments += 1
            }
        }

        if (request.applyReminders) {
            for (reminder in draft.reminders) {
                val id = UUID.randomUUID().toString()
                store.putReminder(
                    ReminderEntity(
                        id = id,
                        title = reminder.title,
                        dueDate = reminder.dueDate,
                        cadence = reminder.cadence,
                        notes = null,
                        completedAt = null,
                        createdAt = stamp,
                    ),
                )
                createdReminders += 1
            }
        }

        if (request.applyConversion && draft.conversion != null) {
            val conversion = draft.conversion
            val rateDate = conversion.date?.takeIf { it.isNotBlank() } ?: nowDate.toString()
            val existing = store.allFxRates().firstOrNull { row ->
                row.fromCurrency == conversion.fromCurrency &&
                    row.toCurrency == conversion.toCurrency &&
                    row.rateDate == rateDate &&
                    row.source == "framework"
            }
            createdFxRateId = if (existing != null) {
                existing.id
            } else {
                fxRatesRepository.create(
                    FxRateInput(
                        fromCurrency = conversion.fromCurrency,
                        toCurrency = conversion.toCurrency,
                        rateDate = rateDate,
                        rateMicros = conversion.rateMicros,
                        source = "framework",
                    ),
                )
            }
        }

        store.putFrameworkDocument(
            doc.copy(status = "applied", appliedAt = stamp, updatedAt = stamp),
        )
        return FrameworkApplyResultDto(
            documentId = documentId,
            status = "applied",
            createdAccounts = createdAccounts,
            createdCategories = createdCategories,
            createdGoalId = createdGoalId,
            createdMilestones = createdMilestones,
            createdPlannedEvents = createdEvents,
            createdInvestments = createdInvestments,
            createdReminders = createdReminders,
            createdFxRateId = createdFxRateId,
        )
    }

    override suspend fun planningSettings(): PlanningSettingsDto? =
        store.planningSettings().toDto()

    override suspend fun updatePlanningSettings(
        request: PlanningSettingsUpdateDto,
    ): PlanningSettingsDto? {
        if (request.needsPct !in 0..100 || request.wantsPct !in 0..100 || request.savingsPct !in 0..100) {
            throw IllegalArgumentException("Percentages must be between 0 and 100")
        }
        if (request.needsPct + request.wantsPct + request.savingsPct != 100) {
            throw IllegalArgumentException("needs_pct + wants_pct + savings_pct must equal 100")
        }
        if (request.expectedMonthlyIncomeMinor != null && request.expectedMonthlyIncomeMinor < 0L) {
            throw IllegalArgumentException("expected_monthly_income_minor must not be negative")
        }
        val row = PlanningSettingsEntity(
            id = 1,
            needsPct = request.needsPct,
            wantsPct = request.wantsPct,
            savingsPct = request.savingsPct,
            expectedMonthlyIncomeMinor = request.expectedMonthlyIncomeMinor,
        )
        store.putPlanningSettings(row)
        return row.toDto()
    }

    override suspend fun deletePlannedEvent(id: String) {
        store.plannedEvent(id) ?: throw IllegalArgumentException("planned event not found")
        store.deletePlannedEvent(id)
    }

    override suspend fun settlePlannedEvent(id: String) {
        val event = store.plannedEvent(id) ?: throw IllegalArgumentException("planned event not found")
        if (event.status == "settled") {
            throw IllegalStateException("planned event already settled")
        }
        postEventTransaction(event)
        store.putPlannedEvent(event.copy(status = "settled"))
    }

    override suspend fun postPlannedEvent(id: String) {
        val event = store.plannedEvent(id) ?: throw IllegalArgumentException("planned event not found")
        if (event.status == "cancelled") {
            throw IllegalArgumentException("planned event is cancelled")
        }
        postEventTransaction(event)
        if (event.recurrence != "none") {
            val next = LocalFormulas.addInterval(LocalDate.parse(event.date), event.recurrence)
            if (!next.isAfter(LocalDate.parse(event.date))) {
                throw IllegalArgumentException("invalid recurrence")
            }
            store.putPlannedEvent(event.copy(date = next.toString()))
        }
    }

    override suspend fun reminders(): List<ReminderDto> =
        store.allReminders()
            .sortedWith(compareBy<ReminderEntity> { it.dueDate }.thenBy { it.id })
            .map { it.toDto() }

    override suspend fun createReminder(request: ReminderCreateRequestDto): ReminderDto? {
        val title = request.title.trim()
        if (title.isEmpty() || title.length > 160) {
            throw IllegalArgumentException("Title must be 1 to 160 characters")
        }
        validateDate(request.dueDate, "Due date")
        if (request.cadence !in REMINDER_CADENCES) {
            throw IllegalArgumentException("cadence must be none, weekly, monthly, quarterly or yearly")
        }
        val row = ReminderEntity(
            id = UUID.randomUUID().toString(),
            title = title,
            dueDate = request.dueDate.trim(),
            cadence = request.cadence,
            notes = request.notes,
            completedAt = null,
            createdAt = now(),
        )
        store.putReminder(row)
        return row.toDto()
    }

    override suspend fun completeReminder(id: String) {
        val row = store.reminder(id) ?: throw IllegalArgumentException("reminder not found")
        if (row.cadence == "none") {
            store.putReminder(row.copy(completedAt = now()))
        } else {
            val due = LocalDate.parse(row.dueDate)
            val next = LocalFormulas.addInterval(due, row.cadence)
            if (!next.isAfter(due)) throw IllegalArgumentException("invalid reminder cadence")
            store.putReminder(row.copy(dueDate = next.toString(), completedAt = null))
        }
    }

    override suspend fun deleteReminder(id: String) {
        store.reminder(id) ?: throw IllegalArgumentException("reminder not found")
        store.deleteReminder(id)
    }

    override suspend fun investments(): InvestmentListDto? {
        val items = store.allInvestments().map { it.toDto() }
        val totals = items
            .groupBy { it.currency }
            .toSortedMap()
            .map { (currency, rows) ->
                val invested = rows.sumOf { it.investedMinor }
                val current = rows.sumOf { it.currentValueMinor }
                InvestmentTotalDto(
                    currency = currency,
                    investedMinor = invested,
                    currentValueMinor = current,
                    gainMinor = current - invested,
                )
            }
        return InvestmentListDto(items = items, totals = totals)
    }

    override suspend fun createInvestment(request: InvestmentCreateRequestDto): InvestmentDto? {
        val name = request.name.trim()
        if (name.isEmpty() || name.length > 120) {
            throw IllegalArgumentException("Name must be 1 to 120 characters")
        }
        val symbol = request.symbol?.trim()?.takeIf { it.isNotEmpty() }
        if (symbol != null && symbol.length > 32) {
            throw IllegalArgumentException("Symbol must be at most 32 characters")
        }
        if (request.assetClass !in ASSET_CLASSES) {
            throw IllegalArgumentException("asset_class must be fund, etf, stock, crypto, cash or other")
        }
        if (request.investedMinor < 0L || request.currentValueMinor < 0L) {
            throw IllegalArgumentException("Invested and current value must not be negative")
        }
        val currency = normalizeCurrency(request.currency)
            ?: throw IllegalArgumentException("currency must be a 3-10 character uppercase code")
        val row = InvestmentEntity(
            id = UUID.randomUUID().toString(),
            name = name,
            symbol = symbol,
            assetClass = request.assetClass,
            investedMinor = request.investedMinor,
            currentValueMinor = request.currentValueMinor,
            currency = currency,
            notes = request.notes,
            createdAt = now(),
        )
        store.putInvestment(row)
        return row.toDto()
    }

    override suspend fun deleteInvestment(id: String) {
        store.investment(id) ?: throw IllegalArgumentException("investment not found")
        store.deleteInvestment(id)
    }

    override suspend fun planVsReal(from: String, to: String, currency: String?): PlanVsRealDto? {
        val start = if (from.isBlank()) today().withDayOfMonth(1) else LocalPeriods.parseMonth(from.trim())
        val end = if (to.isBlank()) start else LocalPeriods.parseMonth(to.trim())
        if (end.isBefore(start)) throw IllegalArgumentException("from must be before or equal to to")
        val monthCount = (end.year - start.year) * 12 + (end.monthValue - start.monthValue) + 1
        if (monthCount > 36) throw IllegalArgumentException("range must span at most 36 months")
        return LocalFormulas.planVsReal(
            fromMonth = LocalPeriods.monthLabel(start),
            toMonth = LocalPeriods.monthLabel(end),
            currency = resolveCurrency(currency),
            transactions = store.allTransactions(),
            events = store.allPlannedEvents(),
            fxRates = store.allFxRates(),
        )
    }

    // --- helpers -----------------------------------------------------------

    private suspend fun savePlannedEvent(request: PlannedEventCreateRequestDto): PlannedEventEntity {
        val name = request.name.trim()
        if (name.isEmpty() || name.length > 120) {
            throw IllegalArgumentException("Name must be 1 to 120 characters")
        }
        validateDate(request.date, "Date")
        if (request.direction !in EVENT_DIRECTIONS) {
            throw IllegalArgumentException("direction must be income or expense")
        }
        if (request.amountMinor <= 0L) {
            throw IllegalArgumentException("Amount must be greater than zero")
        }
        val currency = normalizeCurrency(request.currency)
            ?: throw IllegalArgumentException("currency must be a 3-10 character uppercase code")
        val scenario = request.scenario.trim().ifEmpty { "base" }
        if (scenario.length > 60) throw IllegalArgumentException("Scenario must be at most 60 characters")
        if (request.status !in EVENT_STATUSES) {
            throw IllegalArgumentException("status must be planned, pending, settled or cancelled")
        }
        if (request.recurrence !in REMINDER_CADENCES) {
            throw IllegalArgumentException("recurrence must be none, weekly, monthly, quarterly or yearly")
        }
        request.accountId?.let { accountId ->
            val account = store.account(accountId)?.takeIf { it.deletedAt == null }
                ?: throw IllegalArgumentException("account not found")
            if (account.currency != currency) {
                throw IllegalArgumentException("transaction currency must match the account currency")
            }
        }
        request.categoryId?.let { categoryId ->
            store.category(categoryId)?.takeIf { it.deletedAt == null }
                ?: throw IllegalArgumentException("category not found")
        }
        if ((request.counterparty?.length ?: 0) > 160) {
            throw IllegalArgumentException("Counterparty must be at most 160 characters")
        }
        val row = PlannedEventEntity(
            id = UUID.randomUUID().toString(),
            name = name,
            date = request.date.trim(),
            direction = request.direction,
            amountMinor = request.amountMinor,
            currency = currency,
            scenario = scenario,
            status = request.status,
            includeInProjection = request.includeInProjection,
            recurrence = request.recurrence,
            accountId = request.accountId,
            categoryId = request.categoryId,
            counterparty = request.counterparty?.trim()?.takeIf { it.isNotEmpty() },
            notes = request.notes,
            createdAt = now(),
        )
        store.putPlannedEvent(row)
        return row
    }

    private suspend fun postEventTransaction(event: PlannedEventEntity): String {
        val accountId = event.accountId ?: throw IllegalArgumentException("planned event has no account")
        val account = store.account(accountId)?.takeIf { it.deletedAt == null }
            ?: throw IllegalArgumentException("account not found")
        if (account.currency != event.currency) {
            throw IllegalArgumentException("transaction currency must match the account currency")
        }
        event.categoryId?.let { categoryId ->
            val category = store.category(categoryId)?.takeIf { it.deletedAt == null }
                ?: throw IllegalArgumentException("category not found")
            val signed = if (event.direction == "income") event.amountMinor else -event.amountMinor
            if (category.kind == "income" && signed <= 0L) {
                throw IllegalArgumentException("income categories require a positive amount")
            }
            if (category.kind == "expense" && signed >= 0L) {
                throw IllegalArgumentException("expense categories require a negative amount")
            }
        }
        val signed = if (event.direction == "income") event.amountMinor else -event.amountMinor
        return moves.create(
            MoveInput(
                accountId = accountId,
                date = event.date,
                amountMinor = signed,
                counterparty = event.counterparty,
                description = event.name,
                categoryId = event.categoryId,
                notes = event.notes,
                source = "planned",
            ),
        )
    }

    private fun resolveCurrency(raw: String?): String {
        val value = (raw ?: baseCurrency()).trim().uppercase(Locale.ROOT)
        if (!CURRENCY.matches(value)) {
            throw IllegalArgumentException("currency must be a 3-10 character uppercase code")
        }
        return value
    }

    private fun normalizeCurrency(raw: String): String? {
        val value = raw.trim().uppercase(Locale.ROOT)
        return if (CURRENCY.matches(value)) value else null
    }

    private fun validateDate(raw: String, label: String) {
        try {
            LocalDate.parse(raw.trim())
        } catch (_: Exception) {
            throw IllegalArgumentException("$label must be YYYY-MM-DD")
        }
    }

    private companion object {
        val CURRENCY = Regex("[A-Z0-9]{3,10}")
        val REMINDER_CADENCES = setOf("none", "weekly", "monthly", "quarterly", "yearly")
        val EVENT_DIRECTIONS = setOf("income", "expense")
        val EVENT_STATUSES = setOf("planned", "pending", "settled", "cancelled")
        val ASSET_CLASSES = setOf("fund", "etf", "stock", "crypto", "cash", "other")
        val FrameworkDraftDtoSerializer = com.artur282.fin.data.api.FrameworkDraftDto.serializer()
    }
}

// --- DTO mappings ----------------------------------------------------------

private fun AccountEntity.toDto() = AccountDto(
    id = id,
    name = name,
    type = type,
    currency = currency,
    institution = institution,
    openingBalanceMinor = openingBalanceMinor,
    archivedAt = archivedAt,
    version = version,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
)

private fun CategoryEntity.toDto() = CategoryDto(
    id = id,
    parentId = parentId,
    name = name,
    kind = kind,
    color = color,
    bucket = bucket,
    version = version,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
)

private fun TransactionEntity.toDto() = TransactionDto(
    id = id,
    accountId = accountId,
    date = date,
    amountMinor = amountMinor,
    currency = currency,
    counterparty = counterparty,
    description = description,
    categoryId = categoryId,
    notes = notes,
    source = source,
    externalId = externalId,
    transferId = transferId,
    version = version,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
)

private fun BudgetEntity.toDto() = BudgetDto(
    id = id,
    categoryId = categoryId,
    period = period,
    amountMinor = amountMinor,
    currency = currency,
    rollover = rollover,
    version = version,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
)

private fun SubscriptionEntity.toDto() = SubscriptionDto(
    id = id,
    merchant = merchant,
    amountMinor = amountMinor,
    currency = currency,
    cadence = cadence,
    nextRenewal = nextRenewal,
    status = status,
    confidence = confidence,
    direction = direction,
    version = version,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
)

private fun PlanningSettingsEntity.toDto() = PlanningSettingsDto(
    needsPct = needsPct,
    wantsPct = wantsPct,
    savingsPct = savingsPct,
    expectedMonthlyIncomeMinor = expectedMonthlyIncomeMinor,
)

private fun PlannedEventEntity.toDto() = PlannedEventDto(
    id = id,
    name = name,
    date = date,
    direction = direction,
    amountMinor = amountMinor,
    currency = currency,
    scenario = scenario,
    status = status,
    includeInProjection = includeInProjection,
    recurrence = recurrence,
    accountId = accountId,
    categoryId = categoryId,
    counterparty = counterparty,
    notes = notes,
)

private fun ReminderEntity.toDto() = ReminderDto(
    id = id,
    title = title,
    dueDate = dueDate,
    cadence = cadence,
    notes = notes,
    completedAt = completedAt,
)

private fun InvestmentEntity.toDto() = InvestmentDto(
    id = id,
    name = name,
    symbol = symbol,
    assetClass = assetClass,
    investedMinor = investedMinor,
    currentValueMinor = currentValueMinor,
    gainMinor = currentValueMinor - investedMinor,
    currency = currency,
    notes = notes,
)

private fun FrameworkDocumentEntity.toDto(
    draft: com.artur282.fin.data.api.FrameworkDraftDto,
    warnings: List<String>,
) = FrameworkDocumentDto(
    id = id,
    filename = filename,
    status = status,
    draft = draft,
    warnings = warnings,
    provider = provider,
    model = model,
    createdAt = createdAt,
    updatedAt = updatedAt,
    appliedAt = appliedAt,
)

private fun GoalMilestoneEntity.toDto(progressMinor: Long) = GoalMilestoneDto(
    id = id,
    goalId = goalId,
    name = name,
    targetMinor = targetMinor,
    targetDate = targetDate,
    reached = progressMinor >= targetMinor,
    createdAt = createdAt,
    updatedAt = createdAt,
)
