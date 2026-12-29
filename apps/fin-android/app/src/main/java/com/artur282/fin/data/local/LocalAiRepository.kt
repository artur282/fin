package com.artur282.fin.data.local

import com.artur282.fin.data.api.AIAnswerDto
import com.artur282.fin.data.api.AICitationDto
import com.artur282.fin.data.api.AIOCRDto
import com.artur282.fin.data.api.AIProposedActionDto
import com.artur282.fin.data.api.AIProviderCreateRequest
import com.artur282.fin.data.api.AIProviderDto
import com.artur282.fin.data.api.AIProviderTestDto
import com.artur282.fin.data.api.AIQuestionAttachment
import com.artur282.fin.data.api.AIQuestionRequest
import com.artur282.fin.data.api.AIStatusDto
import com.artur282.fin.data.api.AISummaryDto
import com.artur282.fin.data.api.AIUsageDto
import com.artur282.fin.data.api.AnomalyListDto
import com.artur282.fin.data.api.BudgetStatusDto
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.LocalAiProviderEntity
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.PlannedEventEntity
import com.artur282.fin.data.db.SubscriptionEntity
import com.artur282.fin.data.db.TransactionEntity
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

/** Result of one direct completion through the first enabled local provider. */
data class LocalAiCompletion(
    val text: String,
    val provider: String,
    val model: String,
    val usage: AIUsageDto,
)

/**
 * Local-profile AI: provider metadata in Room, API keys only in
 * [LocalAiKeyStore], and direct HTTPS calls from the device to the configured
 * provider. Mirrors apps/fin-web/src/lib/local-ai.ts and the server prompts
 * and validators in apps/fin-api/src/fin_api/services.
 */
class LocalAiRepository(
    private val store: LocalStore,
    private val keys: LocalAiKeyStore,
    private val http: HttpClient,
    private val baseCurrency: () -> String = { "EUR" },
    private val now: () -> String = { Instant.now().toString() },
    private val today: () -> LocalDate = { LocalDate.now() },
) {

    private val client = LocalAiClient(http)

    suspend fun status(): AIStatusDto {
        val enabled = store.allLocalAiProviders().count { it.enabled }
        return AIStatusDto(
            available = enabled > 0,
            providers = enabled,
            masterKey = true,
        )
    }

    suspend fun providers(): List<AIProviderDto> = store.allLocalAiProviders().map { it.toDto() }

    suspend fun createProvider(request: AIProviderCreateRequest): AIProviderDto {
        val provider = request.provider.trim()
        if (provider !in LOCAL_AI_SPECS) {
            throw IllegalArgumentException("Choose a supported AI provider.")
        }
        val model = request.model.trim()
        if (model.isEmpty()) throw IllegalArgumentException("Model is required.")
        val baseUrl = validateBaseUrl(request.baseUrl)
        val needsKey = provider != "mock"
        val apiKey = request.apiKey?.trim().orEmpty()
        if (needsKey && apiKey.isEmpty()) {
            throw IllegalArgumentException("API key is required for this provider.")
        }
        if (store.allLocalAiProviders().any { it.provider == provider }) {
            throw IllegalArgumentException("this provider is already configured")
        }
        val id = "local-${UUID.randomUUID()}"
        if (needsKey) keys.save(id, apiKey)
        val stamp = now()
        val row = LocalAiProviderEntity(
            id = id,
            provider = provider,
            model = model,
            baseUrl = baseUrl,
            enabled = request.enabled,
            lastUsedAt = null,
            lastError = null,
            createdAt = stamp,
            updatedAt = stamp,
        )
        try {
            store.putLocalAiProvider(row)
        } catch (e: Exception) {
            if (needsKey) {
                try {
                    keys.delete(id)
                } catch (_: Exception) {
                    // Best-effort cleanup; the provider was never stored.
                }
            }
            throw e
        }
        return row.toDto()
    }

    suspend fun testProvider(id: String): AIProviderTestDto {
        val provider = store.localAiProvider(id)
            ?: throw IllegalArgumentException("AI provider not found")
        if (provider.provider == "mock") {
            val current = store.localAiProvider(id) ?: provider
            store.putLocalAiProvider(current.copy(lastError = null, updatedAt = now()))
            return AIProviderTestDto(
                provider = provider.provider,
                ok = true,
                message = "mock provider always available",
            )
        }
        val model = provider.model.trim()
        val result = try {
            val secret = readSecret(provider.id)
            client.chat(
                provider = provider,
                apiKey = secret,
                messages = listOf(LocalAiMessage(role = "user", content = "ping")),
                maxTokens = 1,
                temperature = 0.0,
                responseSchema = null,
            )
            AIProviderTestDto(
                provider = provider.provider,
                ok = true,
                message = "$model responded",
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: LocalAiCallException) {
            // A 2xx response with no text (reasoning models) already proved the
            // endpoint and key; only malformed non-2xx/network cases fail.
            if (e.kind == LocalAiErrorKind.INVALID_RESPONSE) {
                AIProviderTestDto(
                    provider = provider.provider,
                    ok = true,
                    message = "$model responded",
                )
            } else {
                AIProviderTestDto(
                    provider = provider.provider,
                    ok = false,
                    message = safeErrorMessage(e),
                )
            }
        } catch (e: Exception) {
            AIProviderTestDto(
                provider = provider.provider,
                ok = false,
                message = safeErrorMessage(e),
            )
        }
        val current = store.localAiProvider(id) ?: provider
        store.putLocalAiProvider(
            current.copy(
                lastError = if (result.ok) null else result.message.take(255),
                updatedAt = now(),
            ),
        )
        return result
    }

    suspend fun deleteProvider(id: String) {
        val existing = store.localAiProvider(id)
            ?: throw IllegalArgumentException("AI provider not found")
        if (existing.provider != "mock") {
            try {
                keys.delete(id)
            } catch (_: Exception) {
                // Removing the provider still succeeds if the key store failed.
            }
        }
        store.deleteLocalAiProvider(id)
    }

    suspend fun ask(request: AIQuestionRequest): AIAnswerDto {
        val provider = store.allLocalAiProviders().firstOrNull { it.enabled }
            ?: throw IllegalArgumentException("no AI provider is configured")
        val questionText = request.question.trim().ifEmpty { "Register or analyze this attachment." }
        val preparedAttachments = prepareAskAttachments(request.attachments)
        val images = preparedAttachments.images
        val textFacts = preparedAttachments.texts
        if (request.question.trim().isEmpty() && images.isEmpty() && textFacts.isEmpty()) {
            throw IllegalArgumentException("Enter a question or attach a receipt.")
        }
        val ledger = buildAskLedger()
        val modelName = provider.model.trim()
        var providerName = provider.provider
        var responseModel = modelName
        val step: RawAskStep
        val usage: AIUsageDto
        if (provider.provider == "mock") {
            val answerText = "(mock) $questionText"
            step = RawAskStep(
                answer = answerText,
                insufficientData = false,
                transactionIds = listOfNotNull(ledger.recent.firstOrNull()?.id),
                aggregateIds = listOf("month.net"),
                proposedActions = emptyList(),
            )
            val inputTokens = wordCount(questionText)
            val outputTokens = wordCount(answerText)
            usage = AIUsageDto(
                inputTokens = inputTokens,
                outputTokens = outputTokens,
                totalTokens = inputTokens + outputTokens,
                estimatedCostMicros = 0,
            )
        } else {
            val messages = buildList {
                add(LocalAiMessage(role = "system", content = LocalAiPrompts.LOCAL_ASK_SYSTEM))
                request.history.takeLast(ASK_HISTORY_LIMIT).forEach { entry ->
                    add(
                        LocalAiMessage(
                            role = if (entry.role == "assistant") "assistant" else "user",
                            content = entry.content.take(ASK_HISTORY_CHARS),
                        ),
                    )
                }
                val data = if (textFacts.isEmpty()) {
                    ledger.context
                } else {
                    buildJsonObject {
                        ledger.context.forEach { (key, value) -> put(key, value) }
                        put("attachments", buildJsonArray { textFacts.forEach { add(it) } })
                    }
                }
                add(
                    LocalAiMessage(
                        role = "user",
                        content = buildJsonObject {
                            put("question", questionText)
                            put("data", data)
                        }.toString(),
                        images = images,
                    ),
                )
            }
            try {
                val response = client.chat(
                    provider = provider,
                    apiKey = readSecret(provider.id),
                    messages = messages,
                    maxTokens = LocalAiPrompts.ASK_MAX_TOKENS,
                    temperature = 0.2,
                    responseSchema = LocalAiPrompts.localAskSchema,
                )
                step = parseAskStep(response.text, response.finishReason)
                providerName = response.provider.ifBlank { provider.provider }
                responseModel = response.model.ifBlank { modelName }
                usage = response.usage
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = safeErrorMessage(e)
                markError(provider, message)
                throw IllegalArgumentException(message)
            }
        }

        val recentById = ledger.recent.associateBy { it.id }
        val citedTransactionIds = step.transactionIds
            .distinct()
            .filter { recentById.containsKey(it) }
        val citedAggregateIds = step.aggregateIds
            .distinct()
            .filter { ledger.aggregates.containsKey(it) }
        val proposedActions = finalizeProposedActions(
            step.proposedActions,
            ledger.accounts,
            ledger.categories,
            ledger.allTransactions,
        )
        var insufficient = step.insufficientData
        var answer = step.answer
        if (!insufficient &&
            citedTransactionIds.isEmpty() &&
            citedAggregateIds.isEmpty() &&
            proposedActions.isEmpty()
        ) {
            insufficient = true
            answer = "I don't have enough data in your records to answer that."
        }
        if (answer.trim().isEmpty()) {
            answer = "Review the draft and confirm to register it."
        }
        markUsed(provider)

        var contextSummary =
            "${countLabel(ledger.accounts.size, "account", "accounts")}, " +
                "month ${ledger.month}, " +
                "${countLabel(ledger.budgets.size, "budget", "budgets")}, " +
                "${countLabel(ledger.subscriptions.size, "subscription", "subscriptions")}, " +
                "${countLabel(ledger.recent.size, "recent transaction", "recent transactions")}."
        if (proposedActions.isNotEmpty()) {
            contextSummary += " ${countLabel(proposedActions.size, "draft", "drafts")} proposed."
        }
        return AIAnswerDto(
            answer = answer,
            insufficientData = insufficient,
            citations = AICitationDto(
                transactionIds = citedTransactionIds,
                aggregateIds = citedAggregateIds,
            ),
            citedTransactions = citedTransactionIds.mapNotNull { recentById[it]?.toTransactionDto() },
            provider = providerName,
            model = responseModel,
            usage = usage,
            contextSummary = contextSummary,
            toolsUsed = emptyList(),
            proposedActions = proposedActions,
        )
    }

    /**
     * Vision OCR: calls the first enabled vision-capable provider and returns
     * the strict receipt fields plus a deterministic category suggestion and
     * possible duplicate transactions.
     */
    suspend fun ocr(imageBase64: String): AIOCRDto {
        val enabled = store.allLocalAiProviders().filter { it.enabled }
        if (enabled.isEmpty()) {
            throw IllegalArgumentException("Configure an AI provider in AI providers first.")
        }
        val provider = enabled.firstOrNull { localAiSupportsVision(it.provider) }
            ?: throw IllegalArgumentException("no vision-capable AI provider is configured")
        val raw = decodeBase64Strict(imageBase64)
        if (raw.size > MAX_IMAGE_BYTES) throw IllegalArgumentException("image is too large")
        val mime = sniffImageMime(raw)
        val cleanedBase64 = Base64.getEncoder().encodeToString(raw)
        val messages = listOf(
            LocalAiMessage(role = "system", content = LocalAiPrompts.OCR_SYSTEM),
            LocalAiMessage(
                role = "user",
                content = LocalAiPrompts.OCR_USER,
                images = listOf(LocalAiImage(mime, cleanedBase64)),
            ),
        )
        val response = try {
            client.chat(
                provider = provider,
                apiKey = readSecret(provider.id),
                messages = messages,
                maxTokens = LocalAiPrompts.OCR_MAX_TOKENS,
                temperature = 0.1,
                responseSchema = LocalAiPrompts.OCR_SCHEMA,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = safeErrorMessage(e)
            markError(provider, message)
            throw IllegalArgumentException(message)
        }
        val receipt = try {
            parseReceipt(response.text)
        } catch (e: IllegalArgumentException) {
            markError(provider, safeErrorMessage(e))
            throw e
        }
        val transactions = store.allTransactions()
        val categories = store.activeCategories()
        val suggestion = suggestCategory(transactions, categories, receipt)
        val duplicates = transactions
            .filter { row ->
                row.transferId == null &&
                    row.date == receipt.date &&
                    row.currency == receipt.currency &&
                    abs(row.amountMinor) == receipt.amountMinor
            }
            .sortedWith(
                compareByDescending<TransactionEntity> { it.date }
                    .thenByDescending { it.id },
            )
            .take(OCR_DUPLICATE_LIMIT)
            .map { it.toTransactionDto() }
        markUsed(provider)
        return AIOCRDto(
            merchant = receipt.merchant,
            date = receipt.date,
            amountMinor = receipt.amountMinor,
            currency = receipt.currency,
            provider = response.provider.ifBlank { provider.provider },
            model = response.model.ifBlank { provider.model },
            usage = response.usage,
            suggestedCategoryId = suggestion?.categoryId,
            suggestedCategoryName = suggestion?.categoryName,
            suggestedCategoryConfidence = suggestion?.confidence ?: 0,
            suggestedCategorySource = suggestion?.source ?: "none",
            duplicateTransactions = duplicates,
            direction = receipt.direction,
        )
    }

    /** Deterministic base summary; uses AI when enabled and falls back to [base]. */
    suspend fun enhanceSummary(base: AISummaryDto): AISummaryDto {
        val provider = store.allLocalAiProviders().firstOrNull { it.enabled } ?: return base
        val deterministicText = if (base.keyPoints.isNotEmpty()) {
            base.keyPoints.joinToString(" ")
        } else {
            base.narrative.ifBlank { "No activity recorded this month." }
        }
        if (provider.provider == "mock") {
            markUsed(provider)
            return base.copy(
                narrative = "(mock) $deterministicText",
                generatedBy = "ai",
                provider = provider.provider,
                model = provider.model,
                usage = AIUsageDto(),
            )
        }
        val facts = buildJsonObject {
            put("month", base.month)
            put("currency", base.currency)
            put("key_points", buildJsonArray { base.keyPoints.forEach { add(it) } })
            put("narrative", base.narrative)
        }
        val response = try {
            client.chat(
                provider = provider,
                apiKey = readSecret(provider.id),
                messages = listOf(
                    LocalAiMessage(role = "system", content = LocalAiPrompts.SUMMARY_SYSTEM),
                    LocalAiMessage(role = "user", content = facts.toString()),
                ),
                maxTokens = LocalAiPrompts.SUMMARY_MAX_TOKENS,
                temperature = 0.2,
                responseSchema = LocalAiPrompts.SUMMARY_SCHEMA,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            markError(provider, safeErrorMessage(e))
            return base
        }
        val narrative = parseSummaryNarrative(response.text) ?: return base
        markUsed(provider)
        return base.copy(
            narrative = narrative,
            generatedBy = "ai",
            provider = response.provider.ifBlank { provider.provider },
            model = response.model.ifBlank { provider.model },
            usage = response.usage,
        )
    }

    /** Deterministic base anomalies; [explainAnomalies] adds the AI explanation. */
    suspend fun explainAnomalies(base: AnomalyListDto): AnomalyListDto {
        if (base.anomalies.isEmpty()) return base.copy(aiSummary = null)
        val provider = store.allLocalAiProviders().firstOrNull { it.enabled } ?: return base
        if (provider.provider == "mock") {
            markUsed(provider)
            return base.copy(aiSummary = "(mock) ${base.summary}")
        }
        val userText = base.anomalies.joinToString("\n") { item ->
            "- ${item.type}: ${item.title}. ${item.detail}"
        }
        val response = try {
            client.chat(
                provider = provider,
                apiKey = readSecret(provider.id),
                messages = listOf(
                    LocalAiMessage(role = "system", content = LocalAiPrompts.ANOMALY_SYSTEM),
                    LocalAiMessage(role = "user", content = userText),
                ),
                maxTokens = LocalAiPrompts.ANOMALY_MAX_TOKENS,
                temperature = 0.2,
                responseSchema = LocalAiPrompts.ANOMALY_SCHEMA,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            markError(provider, safeErrorMessage(e))
            return base
        }
        val summary = parseAnomalySummary(response.text)
        if (summary == null) {
            markError(provider, "The AI provider returned an invalid answer.")
            return base
        }
        markUsed(provider)
        return base.copy(aiSummary = summary)
    }

    /**
     * Optional AI framework parse. Returns null when no provider is enabled,
     * when the first enabled provider is the mock provider, or when the reply
     * does not validate, so the caller falls back to the deterministic parser.
     */
    suspend fun parseFrameworkWithAi(
        filename: String,
        content: String,
        baseCurrency: String,
    ): ParsedFramework? {
        val provider = store.allLocalAiProviders().firstOrNull { it.enabled } ?: return null
        if (provider.provider == "mock") return null
        val response = try {
            client.chat(
                provider = provider,
                apiKey = readSecret(provider.id),
                messages = listOf(
                    LocalAiMessage(role = "system", content = LocalAiPrompts.FRAMEWORK_SYSTEM),
                    LocalAiMessage(
                        role = "user",
                        content = content.take(LocalAiPrompts.FRAMEWORK_MAX_CONTENT_CHARS),
                    ),
                ),
                maxTokens = LocalAiPrompts.FRAMEWORK_MAX_TOKENS,
                temperature = 0.2,
                responseSchema = LocalAiPrompts.FRAMEWORK_SCHEMA,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            markError(provider, safeErrorMessage(e))
            return null
        }
        val draft = parseFrameworkDraft(response.text) ?: return null
        markUsed(provider)
        return ParsedFramework(draft = draft, warnings = emptyList())
    }

    /** Single completion for other local features; null when no provider is enabled. */
    suspend fun complete(
        systemPrompt: String,
        userPrompt: String,
        attachments: List<AIQuestionAttachment> = emptyList(),
    ): LocalAiCompletion? {
        val provider = store.allLocalAiProviders().firstOrNull { it.enabled } ?: return null
        val images = attachmentImages(attachments)
        val messages = listOf(
            LocalAiMessage(role = "system", content = systemPrompt),
            LocalAiMessage(role = "user", content = userPrompt, images = images),
        )
        return try {
            val response = client.chat(
                provider = provider,
                apiKey = readSecret(provider.id),
                messages = messages,
                maxTokens = COMPLETE_MAX_TOKENS,
                temperature = 0.2,
            )
            markUsed(provider)
            LocalAiCompletion(
                text = response.text,
                provider = response.provider.ifBlank { provider.provider },
                model = response.model.ifBlank { provider.model },
                usage = response.usage,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = safeErrorMessage(e)
            markError(provider, message)
            throw IllegalArgumentException(message)
        }
    }

    // --- Ask context (bounded) ---------------------------------------------

    private suspend fun buildAskLedger(): AskLedger {
        val todayDate = today()
        val monthDate = todayDate.withDayOfMonth(1)
        val month = LocalPeriods.monthLabel(monthDate)
        val currency = normalizeAiCurrency(baseCurrency())
        val ledger = LocalLedgerRepository(store, baseCurrency = baseCurrency, today = today)
        val accounts = store.allAccounts()
        val balances = ledger.balances(includeArchived = true)
        val categories = store.activeCategories()
        val sortedTransactions = store.allTransactions().sortedWith(
            compareByDescending<TransactionEntity> { it.date }
                .thenByDescending { it.createdAt ?: "" }
                .thenByDescending { it.id },
        )
        val allTransactions = sortedTransactions.take(ASK_TRANSACTION_PAGE_LIMIT)
        val recent = allTransactions.take(ASK_RECENT_LIMIT)
        val report = ledger.report(month, currency)
        val budgets = ledger.budgetStatus(month)
        val subscriptions = store.allSubscriptions().filter {
            it.status == "detected" || it.status == "confirmed"
        }
        val goals = store.allGoals()
        val fxRates = store.allFxRates()
        val balanceByAccount = balances.associate { it.accountId to it.balanceMinor }
        val aggregates = LinkedHashMap<String, AskAggregate>()
        val plannedEvents = store.allPlannedEvents()
            .filter { it.status == "planned" || it.status == "pending" }
            .sortedWith(compareBy<PlannedEventEntity> { it.date }.thenBy { it.name })
            .take(20)
        val investments = store.allInvestments().take(20)
        val reminders = store.allReminders().filter { it.completedAt == null }.take(20)
        val planning = store.planningSettings()

        val accountRows = buildJsonArray {
            accounts.forEach { account ->
                val balance = balanceByAccount[account.id] ?: 0L
                val entry = AskAggregate(
                    label = "${account.name} balance",
                    amountMinor = balance,
                    currency = account.currency,
                    amountFormatted = formatMinor(balance, account.currency),
                )
                aggregates["account.${account.id}.balance"] = entry
                add(buildJsonObject {
                    put("account_id", account.id)
                    put("name", account.name)
                    put("currency", account.currency)
                    put("archived", account.archivedAt != null)
                    put("balance_minor", balance)
                    put("balance_formatted", entry.amountFormatted)
                })
            }
        }

        val incomeFormatted = formatMinor(report.incomeMinor, report.currency)
        val expensesFormatted = formatMinor(report.expensesMinor, report.currency)
        val netFormatted = formatMinor(report.netMinor, report.currency)
        val monthTotals = buildJsonObject {
            put("month", report.month)
            put("currency", report.currency)
            put("income_minor", report.incomeMinor)
            put("expenses_minor", report.expensesMinor)
            put("net_minor", report.netMinor)
            put("income_formatted", incomeFormatted)
            put("expenses_formatted", expensesFormatted)
            put("net_formatted", netFormatted)
        }
        aggregates["month.income"] = AskAggregate(
            label = "Income this month",
            amountMinor = report.incomeMinor,
            currency = report.currency,
            amountFormatted = incomeFormatted,
        )
        aggregates["month.expenses"] = AskAggregate(
            label = "Expenses this month",
            amountMinor = report.expensesMinor,
            currency = report.currency,
            amountFormatted = expensesFormatted,
        )
        aggregates["month.net"] = AskAggregate(
            label = "Net cashflow this month",
            amountMinor = report.netMinor,
            currency = report.currency,
            amountFormatted = netFormatted,
        )

        val budgetRows = buildJsonArray {
            budgets.forEach { budget ->
                val amountFormatted = formatMinor(budget.amountMinor, budget.currency)
                val spentFormatted = formatMinor(budget.spentMinor, budget.currency)
                val remainingFormatted = formatMinor(budget.remainingMinor, budget.currency)
                aggregates["budget.${budget.budgetId}.spent"] = AskAggregate(
                    label = "Spent in budget ${budget.categoryName ?: "all expenses"}",
                    amountMinor = budget.spentMinor,
                    currency = budget.currency,
                    amountFormatted = spentFormatted,
                )
                aggregates["budget.${budget.budgetId}.amount"] = AskAggregate(
                    label = "Limit of budget ${budget.categoryName ?: "all expenses"}",
                    amountMinor = budget.amountMinor,
                    currency = budget.currency,
                    amountFormatted = amountFormatted,
                )
                add(buildJsonObject {
                    put("budget_id", budget.budgetId)
                    putNullable("category_id", budget.categoryId)
                    putNullable("category_name", budget.categoryName)
                    put("period", budget.period)
                    put("currency", budget.currency)
                    put("amount_minor", budget.amountMinor)
                    put("amount_formatted", amountFormatted)
                    put("spent_minor", budget.spentMinor)
                    put("spent_formatted", spentFormatted)
                    put("remaining_minor", budget.remainingMinor)
                    put("remaining_formatted", remainingFormatted)
                    put("percent", budget.percent)
                    put("alert", budget.alert)
                })
            }
        }

        val categoryRows = buildJsonArray {
            categories.forEach { category ->
                add(buildJsonObject {
                    put("category_id", category.id)
                    put("name", category.name)
                    put("kind", category.kind)
                    putNullable("bucket", category.bucket)
                })
            }
        }

        val subscriptionRows = buildJsonArray {
            subscriptions.forEach { item ->
                add(buildJsonObject {
                    put("subscription_id", item.id)
                    put("merchant", item.merchant)
                    put("amount_minor", item.amountMinor)
                    put("amount_formatted", formatMinor(item.amountMinor, item.currency))
                    put("currency", item.currency)
                    put("cadence", item.cadence)
                    put("next_renewal", item.nextRenewal)
                    put("status", item.status)
                    put("direction", if (item.direction == "income") "income" else "expense")
                })
            }
        }

        val goalRows = buildJsonArray {
            goals.forEach { goal ->
                val progress = goal.accountId?.let { balanceByAccount[it] } ?: 0L
                add(buildJsonObject {
                    put("goal_id", goal.id)
                    put("name", goal.name)
                    put("target_minor", goal.targetMinor)
                    put("target_formatted", formatMinor(goal.targetMinor, goal.currency))
                    put("currency", goal.currency)
                    put("target_date", goal.targetDate)
                    put("progress_minor", progress)
                    put("progress_formatted", formatMinor(progress, goal.currency))
                })
            }
        }

        val fxRows = buildJsonArray {
            fxRates.forEach { rate ->
                add(buildJsonObject {
                    put("from_currency", rate.fromCurrency)
                    put("to_currency", rate.toCurrency)
                    put("rate_date", rate.rateDate)
                    put("rate_micros", rate.rateMicros)
                    put("rate", formatRateMicros(rate.rateMicros))
                    put("source", rate.source)
                })
            }
        }

        val transactionRows = buildJsonArray {
            recent.forEach { transaction ->
                add(buildJsonObject {
                    put("transaction_id", transaction.id)
                    put("date", transaction.date)
                    put("amount_minor", transaction.amountMinor)
                    put("amount_formatted", formatMinor(transaction.amountMinor, transaction.currency))
                    put("currency", transaction.currency)
                    putNullable("counterparty", transaction.counterparty)
                    putNullable("description", transaction.description)
                    putNullable("category_id", transaction.categoryId)
                    put("account_id", transaction.accountId)
                })
            }
        }

        val aggregateRows = buildJsonObject {
            aggregates.forEach { (key, value) ->
                put(key, buildJsonObject {
                    put("label", value.label)
                    put("amount_minor", value.amountMinor)
                    put("currency", value.currency)
                    put("amount_formatted", value.amountFormatted)
                })
            }
        }

        val plannedEventRows = buildJsonArray {
            plannedEvents.forEach { event ->
                add(buildJsonObject {
                    put("planned_event_id", event.id)
                    put("name", event.name)
                    put("date", event.date)
                    put("direction", event.direction)
                    put("amount_minor", event.amountMinor)
                    put("amount_formatted", formatMinor(event.amountMinor, event.currency))
                    put("currency", event.currency)
                    put("recurrence", event.recurrence)
                    put("scenario", event.scenario)
                    put("status", event.status)
                    putNullable("account_id", event.accountId)
                    putNullable("category_id", event.categoryId)
                    putNullable("counterparty", event.counterparty)
                    putNullable("notes", event.notes)
                })
            }
        }

        val investmentRows = buildJsonArray {
            investments.forEach { item ->
                add(buildJsonObject {
                    put("investment_id", item.id)
                    put("name", item.name)
                    putNullable("symbol", item.symbol)
                    put("asset_class", item.assetClass)
                    put("invested_minor", item.investedMinor)
                    put("invested_formatted", formatMinor(item.investedMinor, item.currency))
                    put("current_value_minor", item.currentValueMinor)
                    put("current_value_formatted", formatMinor(item.currentValueMinor, item.currency))
                    put("currency", item.currency)
                    putNullable("notes", item.notes)
                })
            }
        }

        val reminderRows = buildJsonArray {
            reminders.forEach { item ->
                add(buildJsonObject {
                    put("reminder_id", item.id)
                    put("title", item.title)
                    put("due_date", item.dueDate)
                    put("cadence", item.cadence)
                    putNullable("notes", item.notes)
                })
            }
        }

        val planningRow = buildJsonObject {
            put("needs_pct", planning.needsPct)
            put("wants_pct", planning.wantsPct)
            put("savings_pct", planning.savingsPct)
            val expected = planning.expectedMonthlyIncomeMinor
            if (expected == null) {
                put("expected_monthly_income_minor", JsonNull)
                put("expected_monthly_income_formatted", JsonNull)
            } else {
                put("expected_monthly_income_minor", expected)
                put("expected_monthly_income_formatted", formatMinor(expected, currency))
            }
        }

        val context = buildJsonObject {
            put("as_of", todayDate.toString())
            put("currency", currency)
            put("accounts", accountRows)
            put("categories", categoryRows)
            put("month", monthTotals)
            put("budgets", budgetRows)
            put("subscriptions", subscriptionRows)
            put("goals", goalRows)
            put("planned_events", plannedEventRows)
            put("investments", investmentRows)
            put("reminders", reminderRows)
            put("planning", planningRow)
            put("fx_rates", fxRows)
            put("transactions", transactionRows)
            put("aggregates", aggregateRows)
        }
        return AskLedger(
            month = month,
            accounts = accounts,
            categories = categories,
            allTransactions = allTransactions,
            recent = recent,
            budgets = budgets,
            subscriptions = subscriptions,
            aggregates = aggregates,
            context = context,
        )
    }

    // --- OCR deterministic helpers -----------------------------------------

    private data class CategorySuggestion(
        val categoryId: String,
        val categoryName: String,
        val confidence: Int,
        val source: String,
    )

    /**
     * Deterministic category suggestion mirroring ai_gateway.suggest_category
     * with allow_ai=False: counterparty history first, then a category name
     * match against the merchant. Learned rules are server-only.
     */
    private fun suggestCategory(
        transactions: List<TransactionEntity>,
        categories: List<CategoryEntity>,
        receipt: ParsedReceipt,
    ): CategorySuggestion? {
        historySuggestion(transactions, categories, receipt.merchant)?.let { return it }
        return nameSuggestion(categories, receipt.merchant)
    }

    private fun historySuggestion(
        transactions: List<TransactionEntity>,
        categories: List<CategoryEntity>,
        counterparty: String,
    ): CategorySuggestion? {
        if (counterparty.trim().isEmpty()) return null
        val counts = transactions
            .filter {
                it.transferId == null &&
                    it.counterparty == counterparty &&
                    it.categoryId != null
            }
            .groupingBy { it.categoryId!! }
            .eachCount()
        if (counts.isEmpty()) return null
        val total = counts.values.sum()
        val top = counts.entries.sortedWith(
            compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key },
        ).first()
        val category = categories.firstOrNull { it.id == top.key } ?: return null
        val confidence = minOf(99, Math.rint(top.value * 100.0 / total).toInt())
        return CategorySuggestion(
            categoryId = category.id,
            categoryName = category.name,
            confidence = confidence,
            source = "history",
        )
    }

    private fun nameSuggestion(
        categories: List<CategoryEntity>,
        merchant: String,
    ): CategorySuggestion? {
        val text = " $merchant".lowercase(Locale.ROOT)
        if (text.trim().isEmpty()) return null
        val matches = categories.filter { category ->
            category.name.length >= 3 &&
                text.contains(category.name.lowercase(Locale.ROOT))
        }
        if (matches.isEmpty()) return null
        val best = matches.maxByOrNull { it.name.length } ?: return null
        return CategorySuggestion(
            categoryId = best.id,
            categoryName = best.name,
            confidence = 60,
            source = "history",
        )
    }

    // --- provider bookkeeping ----------------------------------------------

    private fun readSecret(providerId: String): String? = keys.get(providerId)

    private suspend fun markUsed(provider: LocalAiProviderEntity) {
        val current = store.localAiProvider(provider.id) ?: return
        val stamp = now()
        store.putLocalAiProvider(
            current.copy(lastUsedAt = stamp, lastError = null, updatedAt = stamp),
        )
    }

    private suspend fun markError(provider: LocalAiProviderEntity, message: String) {
        val current = store.localAiProvider(provider.id) ?: return
        store.putLocalAiProvider(
            current.copy(lastError = message.take(255), updatedAt = now()),
        )
    }

    private fun safeErrorMessage(error: Throwable): String {
        if (error is LocalAiCallException) {
            return error.message ?: "The AI provider request failed."
        }
        val message = error.message?.trim().orEmpty()
        return message.ifEmpty { "The AI provider request failed." }
    }

    private fun validateBaseUrl(value: String?): String? {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            throw IllegalArgumentException("Base URL must start with http:// or https://.")
        }
        return trimmed.trimEnd('/')
    }

    private fun attachmentImages(attachments: List<AIQuestionAttachment>): List<LocalAiImage> {
        if (attachments.size > MAX_ATTACHMENTS) {
            throw IllegalArgumentException("Up to $MAX_ATTACHMENTS attachments per message.")
        }
        val images = ArrayList<LocalAiImage>(attachments.size)
        for (attachment in attachments) {
            if (attachment.mediaType == "application/pdf") {
                throw IllegalArgumentException(
                    "PDF attachments are not supported in local mode yet. Attach an image or a text file instead.",
                )
            }
            if (attachment.mediaType !in IMAGE_MEDIA_TYPES) {
                throw IllegalArgumentException("Only JPEG, PNG or WebP images are supported locally.")
            }
            if (attachment.dataBase64.trim().isEmpty()) {
                throw IllegalArgumentException("An attachment is empty.")
            }
            if (attachment.dataBase64.length > MAX_ATTACHMENT_BASE64) {
                throw IllegalArgumentException("An attachment exceeds the 5 MiB limit.")
            }
            images += LocalAiImage(
                mediaType = attachment.mediaType,
                dataBase64 = attachment.dataBase64,
            )
        }
        return images
    }

    private data class PreparedAskAttachments(
        val images: List<LocalAiImage>,
        val texts: List<JsonObject>,
    )

    private fun prepareAskAttachments(attachments: List<AIQuestionAttachment>): PreparedAskAttachments {
        if (attachments.size > MAX_ATTACHMENTS) {
            throw IllegalArgumentException("Up to $MAX_ATTACHMENTS attachments per message.")
        }
        val images = ArrayList<LocalAiImage>(attachments.size)
        val texts = ArrayList<JsonObject>(attachments.size)
        for (attachment in attachments) {
            when {
                attachment.mediaType in TEXT_MEDIA_TYPES -> {
                    if (attachment.dataBase64.trim().isEmpty()) {
                        throw IllegalArgumentException("An attachment is empty.")
                    }
                    if (attachment.dataBase64.length > MAX_ATTACHMENT_BASE64) {
                        throw IllegalArgumentException("An attachment exceeds the 5 MiB limit.")
                    }
                    val raw = decodeAttachmentBase64(attachment.dataBase64)
                    if (raw.size > MAX_ATTACHMENT_BYTES) {
                        throw IllegalArgumentException("An attachment exceeds the 5 MiB limit.")
                    }
                    val decoded = raw.toString(Charsets.UTF_8).trim()
                    if (decoded.isEmpty()) {
                        throw IllegalArgumentException("An attachment is empty.")
                    }
                    val bounded = decoded.take(MAX_TEXT_ATTACHMENT_CHARS)
                    texts += buildJsonObject {
                        put("filename", attachment.filename)
                        put("kind", if (attachment.mediaType == "text/markdown") "markdown" else "text")
                        put("text", bounded)
                        if (decoded.length > bounded.length) put("truncated", true)
                    }
                }
                attachment.mediaType == "application/pdf" -> throw IllegalArgumentException(
                    "PDF attachments are not supported in local mode yet. Attach an image or a text file instead.",
                )
                attachment.mediaType in IMAGE_MEDIA_TYPES -> {
                    if (attachment.dataBase64.trim().isEmpty()) {
                        throw IllegalArgumentException("An attachment is empty.")
                    }
                    if (attachment.dataBase64.length > MAX_ATTACHMENT_BASE64) {
                        throw IllegalArgumentException("An attachment exceeds the 5 MiB limit.")
                    }
                    images += LocalAiImage(
                        mediaType = attachment.mediaType,
                        dataBase64 = attachment.dataBase64,
                    )
                }
                else -> throw IllegalArgumentException(
                    "Only JPEG, PNG, WebP, text or Markdown files are supported locally.",
                )
            }
        }
        return PreparedAskAttachments(images = images, texts = texts)
    }

    private fun decodeAttachmentBase64(value: String): ByteArray = try {
        Base64.getDecoder().decode(value.trim())
    } catch (_: IllegalArgumentException) {
        throw IllegalArgumentException("Attachment is not valid base64.")
    }

    private fun decodeBase64Strict(value: String): ByteArray = try {
        Base64.getDecoder().decode(value)
    } catch (_: IllegalArgumentException) {
        throw IllegalArgumentException("image_base64 is not valid base64")
    }

    private fun sniffImageMime(raw: ByteArray): String {
        if (startsWithBytes(raw, JPEG_MAGIC)) return "image/jpeg"
        if (startsWithBytes(raw, PNG_MAGIC)) return "image/png"
        if (raw.size >= 12 && startsWithBytes(raw, RIFF_MAGIC) && startsWithBytes(raw.copyOfRange(8, 12), WEBP_MAGIC)) {
            return "image/webp"
        }
        throw IllegalArgumentException("unsupported image type")
    }

    private fun startsWithBytes(raw: ByteArray, prefix: ByteArray): Boolean {
        if (raw.size < prefix.size) return false
        for (index in prefix.indices) {
            if (raw[index] != prefix[index]) return false
        }
        return true
    }

    private fun LocalAiProviderEntity.toDto(): AIProviderDto = AIProviderDto(
        id = id,
        provider = provider,
        model = model,
        baseUrl = baseUrl,
        enabled = enabled,
        lastUsedAt = lastUsedAt,
        lastError = lastError,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    private fun countLabel(count: Int, singular: String, plural: String): String =
        "$count ${if (count == 1) singular else plural}"

    private fun JsonObjectBuilder.putNullable(key: String, value: String?) {
        if (value == null) put(key, JsonNull) else put(key, value)
    }

    private data class AskAggregate(
        val label: String,
        val amountMinor: Long,
        val currency: String,
        val amountFormatted: String,
    )

    private data class AskLedger(
        val month: String,
        val accounts: List<AccountEntity>,
        val categories: List<CategoryEntity>,
        val allTransactions: List<TransactionEntity>,
        val recent: List<TransactionEntity>,
        val budgets: List<BudgetStatusDto>,
        val subscriptions: List<SubscriptionEntity>,
        val aggregates: Map<String, AskAggregate>,
        val context: JsonObject,
    )

    private companion object {
        const val ASK_RECENT_LIMIT = 20
        const val ASK_TRANSACTION_PAGE_LIMIT = 200
        const val ASK_HISTORY_LIMIT = 20
        const val ASK_HISTORY_CHARS = 4000
        const val MAX_ATTACHMENTS = 4
        const val MAX_ATTACHMENT_BASE64 = 7_000_000
        const val MAX_ATTACHMENT_BYTES = 5 * 1024 * 1024
        const val MAX_TEXT_ATTACHMENT_CHARS = 8000
        const val MAX_IMAGE_BYTES = 5 * 1024 * 1024
        val TEXT_MEDIA_TYPES = setOf("text/plain", "text/markdown")
        const val OCR_DUPLICATE_LIMIT = 5
        const val COMPLETE_MAX_TOKENS = 1024
        val IMAGE_MEDIA_TYPES = setOf("image/jpeg", "image/png", "image/webp")
        val JPEG_MAGIC = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
        val PNG_MAGIC = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        )
        val RIFF_MAGIC = "RIFF".toByteArray(Charsets.US_ASCII)
        val WEBP_MAGIC = "WEBP".toByteArray(Charsets.US_ASCII)
    }
}
