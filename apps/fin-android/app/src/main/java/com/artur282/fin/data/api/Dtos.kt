package com.artur282.fin.data.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

// Wire shapes mirroring apps/fin-api/src/fin_api/schemas.py. Only the fields
// this scaffold reads are modelled; the client ignores unknown keys, so adding
// fields to the API does not break the app.

@Serializable
data class RegisterRequestDto(
    val email: String,
    val password: String,
    @SerialName("base_currency") val baseCurrency: String = "EUR",
)

@Serializable
data class LoginRequestDto(
    val email: String,
    val password: String,
    @SerialName("device_name") val deviceName: String = "Fin Android",
    val platform: String = "android",
)

@Serializable
data class RefreshRequestDto(
    @SerialName("refresh_token") val refreshToken: String,
)

@Serializable
data class TokenPairDto(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("token_type") val tokenType: String = "bearer",
    @SerialName("expires_in") val expiresIn: Int = 0,
)

@Serializable
data class UserDto(
    val id: String,
    val email: String,
    @SerialName("base_currency") val baseCurrency: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("preferred_language") val preferredLanguage: String = "en",
    @SerialName("onboarding_completed") val onboardingCompleted: Boolean = true,
)

@Serializable
data class RegistrationStatusDto(
    @SerialName("registration_open") val registrationOpen: Boolean = false,
    @SerialName("single_user") val singleUser: Boolean = true,
)

@Serializable
data class AuthResponseDto(
    val user: UserDto,
    val tokens: TokenPairDto,
)

@Serializable
data class AccountBalanceDto(
    @SerialName("account_id") val accountId: String,
    val name: String,
    val currency: String,
    @SerialName("balance_minor") val balanceMinor: Long,
)

@Serializable
data class CategoryTotalDto(
    @SerialName("category_id") val categoryId: String? = null,
    val name: String,
    @SerialName("amount_minor") val amountMinor: Long,
)

@Serializable
data class CounterpartyTotalDto(
    val counterparty: String,
    @SerialName("amount_minor") val amountMinor: Long,
)

@Serializable
data class SubscriptionSummaryDto(
    val count: Int = 0,
    @SerialName("monthly_minor") val monthlyMinor: Long = 0,
)

/** One stored FX quote applied during a conversion; reciprocal swaps direction. */
@Serializable
data class AppliedFxRateDto(
    @SerialName("from_currency") val fromCurrency: String,
    @SerialName("to_currency") val toCurrency: String,
    @SerialName("rate_date") val rateDate: String,
    @SerialName("rate_micros") val rateMicros: Long,
    val reciprocal: Boolean = false,
)

/** One row of GET /v1/budgets/status, also embedded in the monthly report. */
@Serializable
data class BudgetStatusDto(
    @SerialName("budget_id") val budgetId: String,
    @SerialName("category_id") val categoryId: String? = null,
    @SerialName("category_name") val categoryName: String? = null,
    val currency: String,
    val period: String,
    @SerialName("window_start") val windowStart: String,
    @SerialName("window_end") val windowEnd: String,
    @SerialName("amount_minor") val amountMinor: Long,
    @SerialName("spent_minor") val spentMinor: Long,
    @SerialName("remaining_minor") val remainingMinor: Long,
    val percent: Int,
    /** over, warning or ok. */
    val alert: String,
    @SerialName("converted_transactions") val convertedTransactions: Int = 0,
    @SerialName("excluded_transactions") val excludedTransactions: Int = 0,
    @SerialName("applied_rates") val appliedRates: List<AppliedFxRateDto> = emptyList(),
)

@Serializable
data class MonthlyReportDto(
    val month: String,
    val currency: String,
    @SerialName("income_minor") val incomeMinor: Long,
    @SerialName("expenses_minor") val expensesMinor: Long,
    @SerialName("net_minor") val netMinor: Long,
    @SerialName("top_categories") val topCategories: List<CategoryTotalDto> = emptyList(),
    @SerialName("top_counterparties")
    val topCounterparties: List<CounterpartyTotalDto> = emptyList(),
    val subscriptions: SubscriptionSummaryDto = SubscriptionSummaryDto(),
    @SerialName("budget_variance") val budgetVariance: List<BudgetStatusDto> = emptyList(),
    @SerialName("excluded_transactions") val excludedTransactions: Int = 0,
    val note: String = "",
    @SerialName("converted_transactions") val convertedTransactions: Int = 0,
    @SerialName("applied_rates") val appliedRates: List<AppliedFxRateDto> = emptyList(),
)

@Serializable
data class ApiErrorEnvelope(
    val error: ApiErrorDetail,
)

@Serializable
data class ApiErrorDetail(
    val code: String = "internal_error",
    val message: String = "Request failed",
    @SerialName("request_id") val requestId: String? = null,
)

// --- sync -----------------------------------------------------------------
// Wire shapes for GET /v1/sync/bootstrap, POST /v1/sync/push and
// GET /v1/sync/pull. Payloads stay JsonObject: the server owns the canonical
// shape and the app maps the fields it stores.

@Serializable
data class AccountCreateRequest(
    val name: String,
    val type: String = "checking",
    val currency: String,
    @SerialName("opening_balance_minor") val openingBalanceMinor: Long = 0,
)

@Serializable
data class AccountDto(
    val id: String,
    val name: String,
    val type: String,
    val currency: String,
    val institution: String? = null,
    @SerialName("opening_balance_minor") val openingBalanceMinor: Long = 0,
    @SerialName("archived_at") val archivedAt: String? = null,
    val version: Int = 1,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class CategoryDto(
    val id: String,
    @SerialName("parent_id") val parentId: String? = null,
    val name: String,
    val kind: String = "expense",
    val color: String? = null,
    val bucket: String? = null,
    val version: Int = 1,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class CategoryCreateRequest(
    val name: String,
    val kind: String = "expense",
    val bucket: String? = null,
)

@Serializable
data class TransactionDto(
    val id: String,
    @SerialName("account_id") val accountId: String,
    val date: String,
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val counterparty: String? = null,
    val description: String? = null,
    @SerialName("category_id") val categoryId: String? = null,
    val notes: String? = null,
    val source: String = "manual",
    @SerialName("external_id") val externalId: String? = null,
    @SerialName("transfer_id") val transferId: String? = null,
    val version: Int = 1,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class SubscriptionDto(
    val id: String,
    val merchant: String,
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val cadence: String = "monthly",
    @SerialName("next_renewal") val nextRenewal: String,
    val status: String = "detected",
    val confidence: Int = 50,
    val direction: String = "expense",
    val version: Int = 1,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class SubscriptionCreateRequest(
    val merchant: String,
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val cadence: String = "monthly",
    @SerialName("next_renewal") val nextRenewal: String,
    val status: String = "detected",
    val confidence: Int = 50,
    val direction: String = "expense",
)

@Serializable
data class SubscriptionUpdateRequest(
    val merchant: String? = null,
    @SerialName("amount_minor") val amountMinor: Long? = null,
    val currency: String? = null,
    val cadence: String? = null,
    @SerialName("next_renewal") val nextRenewal: String? = null,
    val status: String? = null,
    val confidence: Int? = null,
    val direction: String? = null,
)

@Serializable
data class BudgetDto(
    val id: String,
    @SerialName("category_id") val categoryId: String? = null,
    val period: String = "month",
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val rollover: Boolean = false,
    val version: Int = 1,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class GoalDto(
    val id: String,
    val name: String,
    @SerialName("target_minor") val targetMinor: Long,
    val currency: String,
    @SerialName("target_date") val targetDate: String,
    @SerialName("account_id") val accountId: String? = null,
    @SerialName("progress_minor") val progressMinor: Long = 0,
    val priority: Int = 100,
    @SerialName("required_monthly_minor") val requiredMonthlyMinor: Long = 0,
    @SerialName("months_left") val monthsLeft: Int = 0,
    @SerialName("buffer_minor") val bufferMinor: Long = 0,
    val version: Int = 1,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class FxRateDto(
    val id: String,
    @SerialName("from_currency") val fromCurrency: String,
    @SerialName("to_currency") val toCurrency: String,
    @SerialName("rate_date") val rateDate: String,
    @SerialName("rate_micros") val rateMicros: Long,
    val source: String = "manual",
    val version: Int = 1,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class BootstrapDto(
    val accounts: List<AccountDto> = emptyList(),
    val categories: List<CategoryDto> = emptyList(),
    val transactions: List<TransactionDto> = emptyList(),
    val subscriptions: List<SubscriptionDto> = emptyList(),
    val budgets: List<BudgetDto> = emptyList(),
    val goals: List<GoalDto> = emptyList(),
    @SerialName("fx_rates") val fxRates: List<FxRateDto> = emptyList(),
    @SerialName("last_seq") val lastSeq: Long = 0,
)

@Serializable
data class PushRequestDto(
    @SerialName("device_id") val deviceId: String? = null,
    val mutations: List<MutationDto>,
)

@Serializable
data class MutationDto(
    @SerialName("mutation_id") val mutationId: String,
    @SerialName("client_id") val clientId: String? = null,
    val entity: String,
    @SerialName("entity_id") val entityId: String,
    val op: String,
    @SerialName("base_version") val baseVersion: Int,
    val payload: JsonObject = JsonObject(emptyMap()),
)

@Serializable
data class AppliedMutationDto(
    @SerialName("mutation_id") val mutationId: String,
    @SerialName("entity_id") val entityId: String,
    val version: Int,
    val seq: Long? = null,
    val duplicate: Boolean = false,
)

@Serializable
data class ConflictDto(
    @SerialName("mutation_id") val mutationId: String,
    val entity: String,
    @SerialName("entity_id") val entityId: String,
    @SerialName("server_version") val serverVersion: Int? = null,
    @SerialName("server_payload") val serverPayload: JsonObject? = null,
    val reason: String,
)

@Serializable
data class PushResponseDto(
    val applied: List<AppliedMutationDto> = emptyList(),
    val conflicts: List<ConflictDto> = emptyList(),
    @SerialName("next_seq") val nextSeq: Long = 0,
)

@Serializable
data class ChangeDto(
    val seq: Long,
    val entity: String,
    @SerialName("entity_id") val entityId: String,
    val op: String,
    val version: Int,
    val payload: JsonObject,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class PullResponseDto(
    val changes: List<ChangeDto> = emptyList(),
    @SerialName("next_seq") val nextSeq: Long = 0,
    @SerialName("has_more") val hasMore: Boolean = false,
)

// --- feature screens (issue #81) -------------------------------------------

@Serializable
data class BudgetSuggestionDto(
    @SerialName("category_id") val categoryId: String,
    @SerialName("category_name") val categoryName: String,
    val currency: String,
    @SerialName("months_considered") val monthsConsidered: Int = 0,
    @SerialName("months_with_spending") val monthsWithSpending: Int = 0,
    @SerialName("average_minor") val averageMinor: Long = 0,
    @SerialName("suggested_amount_minor") val suggestedAmountMinor: Long,
    @SerialName("existing_budget_id") val existingBudgetId: String? = null,
)

@Serializable
data class BudgetCreateRequest(
    @SerialName("category_id") val categoryId: String? = null,
    val period: String = "month",
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val rollover: Boolean = false,
)

@Serializable
data class BudgetUpdateRequest(
    @SerialName("category_id") val categoryId: String? = null,
    val period: String? = null,
    @SerialName("amount_minor") val amountMinor: Long? = null,
    val currency: String? = null,
    val rollover: Boolean? = null,
)

@Serializable
data class GoalCreateRequest(
    val name: String,
    @SerialName("target_minor") val targetMinor: Long,
    val currency: String,
    @SerialName("target_date") val targetDate: String,
    @SerialName("account_id") val accountId: String? = null,
    val priority: Int = 100,
)

@Serializable
data class GoalMilestoneCreateRequest(
    val name: String,
    @SerialName("target_minor") val targetMinor: Long,
    @SerialName("target_date") val targetDate: String? = null,
)

@Serializable
data class GoalMilestoneDto(
    val id: String,
    @SerialName("goal_id") val goalId: String,
    val name: String,
    @SerialName("target_minor") val targetMinor: Long,
    @SerialName("target_date") val targetDate: String? = null,
    val reached: Boolean = false,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class SubscriptionDetectionDto(
    val detected: Int = 0,
    val updated: Int = 0,
    val skipped: Int = 0,
)

@Serializable
data class SubscriptionStatusRequest(val status: String)

@Serializable
data class RenewalDto(
    @SerialName("subscription_id") val subscriptionId: String,
    val merchant: String,
    @SerialName("amount_minor") val amountMinor: Long,
    @SerialName("expected_date") val expectedDate: String,
)

@Serializable
data class ForecastMonthDto(
    val month: String,
    @SerialName("expected_income_minor") val expectedIncomeMinor: Long,
    @SerialName("expected_expenses_minor") val expectedExpensesMinor: Long,
    @SerialName("expected_net_minor") val expectedNetMinor: Long,
    @SerialName("lower_minor") val lowerMinor: Long = 0,
    @SerialName("upper_minor") val upperMinor: Long = 0,
    val renewals: List<RenewalDto> = emptyList(),
)

@Serializable
data class ForecastDto(
    val currency: String,
    val method: String = "",
    @SerialName("based_on_months") val basedOnMonths: Int = 0,
    val months: List<ForecastMonthDto> = emptyList(),
    @SerialName("converted_transactions") val convertedTransactions: Int = 0,
    @SerialName("excluded_transactions") val excludedTransactions: Int = 0,
    @SerialName("applied_rates") val appliedRates: List<AppliedFxRateDto> = emptyList(),
    val note: String = "",
)

@Serializable
data class AIStatusDto(
    val available: Boolean = false,
    val providers: Int = 0,
    @SerialName("master_key") val masterKey: Boolean = false,
)

@Serializable
data class AIProviderDto(
    val id: String,
    val provider: String,
    val model: String,
    @SerialName("base_url") val baseUrl: String? = null,
    val enabled: Boolean = true,
    @SerialName("last_used_at") val lastUsedAt: String? = null,
    @SerialName("last_error") val lastError: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class AIProviderCreateRequest(
    val provider: String,
    val model: String,
    @SerialName("api_key") val apiKey: String? = null,
    @SerialName("base_url") val baseUrl: String? = null,
    val enabled: Boolean = true,
)

@Serializable
data class AIProviderTestDto(
    val provider: String = "",
    val ok: Boolean = false,
    val message: String = "",
)

@Serializable
data class AIUsageDto(
    @SerialName("input_tokens") val inputTokens: Int = 0,
    @SerialName("output_tokens") val outputTokens: Int = 0,
    @SerialName("total_tokens") val totalTokens: Int = 0,
    @SerialName("estimated_cost_micros") val estimatedCostMicros: Long = 0,
)

@Serializable
data class AIQuestionHistoryMessage(
    val role: String,
    val content: String,
)

@Serializable
data class AIQuestionAttachment(
    val filename: String,
    @SerialName("media_type") val mediaType: String,
    @SerialName("data_base64") val dataBase64: String,
)

@Serializable
data class AIQuestionRequest(
    val question: String = "",
    val history: List<AIQuestionHistoryMessage> = emptyList(),
    val attachments: List<AIQuestionAttachment> = emptyList(),
)

@Serializable
data class AICitationDto(
    @SerialName("transaction_ids") val transactionIds: List<String> = emptyList(),
    @SerialName("aggregate_ids") val aggregateIds: List<String> = emptyList(),
)

@Serializable
data class AIProposedActionDto(
    val kind: String = "",
    val direction: String = "expense",
    @SerialName("amount_minor") val amountMinor: Long = 0,
    @SerialName("amount_formatted") val amountFormatted: String = "",
    val currency: String = "",
    @SerialName("account_id") val accountId: String? = null,
    @SerialName("account_name") val accountName: String? = null,
    val date: String? = null,
    val counterparty: String? = null,
    val description: String? = null,
    @SerialName("category_id") val categoryId: String? = null,
    @SerialName("category_name") val categoryName: String? = null,
    val name: String? = null,
    val recurrence: String = "none",
    val period: String? = null,
    val notes: String? = null,
    @SerialName("account_type") val accountType: String? = null,
    val bucket: String? = null,
    @SerialName("duplicate_transactions") val duplicateTransactions: List<TransactionDto> = emptyList(),
)

@Serializable
data class AIAnswerDto(
    val answer: String = "",
    @SerialName("insufficient_data") val insufficientData: Boolean = false,
    val citations: AICitationDto = AICitationDto(),
    @SerialName("cited_transactions") val citedTransactions: List<TransactionDto> = emptyList(),
    val provider: String = "",
    val model: String = "",
    val usage: AIUsageDto = AIUsageDto(),
    @SerialName("context_summary") val contextSummary: String = "",
    @SerialName("tools_used") val toolsUsed: List<String> = emptyList(),
    @SerialName("proposed_actions") val proposedActions: List<AIProposedActionDto> = emptyList(),
)

@Serializable
data class AISummaryRequest(
    val month: String? = null,
    val currency: String? = null,
)

@Serializable
data class AISummaryDto(
    val month: String = "",
    val currency: String = "",
    val narrative: String = "",
    @SerialName("key_points") val keyPoints: List<String> = emptyList(),
    @SerialName("generated_by") val generatedBy: String = "deterministic",
    val provider: String? = null,
    val model: String? = null,
    val usage: AIUsageDto? = null,
)

@Serializable
data class AnomalyDto(
    val id: String = "",
    val type: String = "",
    val severity: String = "info",
    val title: String = "",
    val detail: String = "",
    @SerialName("transaction_ids") val transactionIds: List<String> = emptyList(),
    @SerialName("subscription_id") val subscriptionId: String? = null,
    @SerialName("amount_minor") val amountMinor: Long? = null,
    val currency: String? = null,
    val date: String? = null,
)

@Serializable
data class AnomalyListDto(
    val anomalies: List<AnomalyDto> = emptyList(),
    val summary: String = "",
    @SerialName("ai_summary") val aiSummary: String? = null,
    @SerialName("generated_at") val generatedAt: String? = null,
)

@Serializable
data class AIOCRRequest(
    @SerialName("image_base64") val imageBase64: String,
)

@Serializable
data class AIOCRDto(
    val merchant: String = "",
    val date: String = "",
    @SerialName("amount_minor") val amountMinor: Long = 0,
    val currency: String = "EUR",
    val provider: String = "",
    val model: String = "",
    val usage: AIUsageDto = AIUsageDto(),
    @SerialName("suggested_category_id") val suggestedCategoryId: String? = null,
    @SerialName("suggested_category_name") val suggestedCategoryName: String? = null,
    @SerialName("suggested_category_confidence") val suggestedCategoryConfidence: Int = 0,
    @SerialName("suggested_category_source") val suggestedCategorySource: String = "none",
    @SerialName("duplicate_transactions") val duplicateTransactions: List<TransactionDto> = emptyList(),
    val direction: String = "expense",
)

@Serializable
data class ImportMappingDto(
    val delimiter: String = ",",
    @SerialName("date_column") val dateColumn: String = "",
    @SerialName("amount_column") val amountColumn: String = "",
    @SerialName("description_column") val descriptionColumn: String? = null,
    @SerialName("counterparty_column") val counterpartyColumn: String? = null,
    @SerialName("currency_column") val currencyColumn: String? = null,
    @SerialName("external_id_column") val externalIdColumn: String? = null,
    @SerialName("date_format") val dateFormat: String = "%Y-%m-%d",
    @SerialName("normalize_counterparty") val normalizeCounterparty: Boolean = false,
)

@Serializable
data class ImportMappingInferRequest(
    val filename: String,
    val content: String? = null,
    @SerialName("content_base64") val contentBase64: String? = null,
)

@Serializable
data class ImportMappingInferDto(
    val mapping: ImportMappingDto = ImportMappingDto(),
    val source: String = "rules",
    val confidence: Int = 0,
    val columns: List<String> = emptyList(),
)

@Serializable
data class ImportPreviewRequest(
    @SerialName("account_id") val accountId: String,
    val filename: String,
    val content: String,
    val mapping: ImportMappingDto,
)

@Serializable
data class ImportPreviewPdfRequest(
    @SerialName("account_id") val accountId: String,
    val filename: String,
    @SerialName("content_base64") val contentBase64: String,
    val mapping: ImportMappingDto,
)

@Serializable
data class ImportRowDto(
    @SerialName("row_index") val rowIndex: Int = 0,
    val date: String? = null,
    @SerialName("amount_minor") val amountMinor: Long? = null,
    val currency: String? = null,
    val counterparty: String? = null,
    val description: String? = null,
    @SerialName("external_id") val externalId: String? = null,
    val duplicate: Boolean = false,
    val error: String? = null,
)

@Serializable
data class ImportPreviewDto(
    @SerialName("import_id") val importId: String,
    val rows: List<ImportRowDto> = emptyList(),
    @SerialName("rows_ok") val rowsOk: Int = 0,
    @SerialName("rows_error") val rowsError: Int = 0,
    val duplicates: Int = 0,
)

@Serializable
data class ImportCommitDto(
    @SerialName("import_id") val importId: String,
    val created: Int = 0,
    val skipped: Int = 0,
    val errors: Int = 0,
    val status: String = "",
)

@Serializable
data class ImportDto(
    val id: String,
    @SerialName("account_id") val accountId: String,
    val filename: String,
    val status: String = "",
    @SerialName("rows_ok") val rowsOk: Int = 0,
    @SerialName("rows_error") val rowsError: Int = 0,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("committed_at") val committedAt: String? = null,
)

@Serializable
data class AICategorizationRuleDto(
    val id: String,
    @SerialName("match_pattern") val matchPattern: String,
    @SerialName("category_id") val categoryId: String,
    @SerialName("category_name") val categoryName: String = "",
    val version: Int = 1,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class AICategorizeRequest(
    @SerialName("transaction_id") val transactionId: String,
    val apply: Boolean = false,
)

@Serializable
data class AICategorizeDto(
    @SerialName("transaction_id") val transactionId: String,
    @SerialName("category_id") val categoryId: String? = null,
    @SerialName("category_name") val categoryName: String? = null,
    val confidence: Int = 0,
    val source: String = "none",
    val applied: Boolean = false,
)

@Serializable
data class AICategorizeBulkRequest(
    val apply: Boolean = false,
    val limit: Int = 20,
)

@Serializable
data class AICategorizeBulkDto(
    val items: List<AICategorizeDto> = emptyList(),
    val applied: Int = 0,
    @SerialName("remaining_uncategorized") val remainingUncategorized: Int = 0,
)

@Serializable
data class BulkCategorizeRequest(
    @SerialName("transaction_ids") val transactionIds: List<String>,
    @SerialName("category_id") val categoryId: String? = null,
)

@Serializable
data class BulkCategorizeDto(
    val updated: Int = 0,
    val skipped: List<String> = emptyList(),
)

@Serializable
data class DeviceDto(
    val id: String,
    val name: String,
    val platform: String,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("last_seen_at") val lastSeenAt: String? = null,
    @SerialName("revoked_at") val revokedAt: String? = null,
)

@Serializable
data class MessageDto(
    val message: String = "",
)

@Serializable
data class TransferCreateRequest(
    @SerialName("from_account_id") val fromAccountId: String,
    @SerialName("to_account_id") val toAccountId: String,
    val date: String,
    @SerialName("amount_minor") val amountMinor: Long,
    @SerialName("to_amount_minor") val toAmountMinor: Long? = null,
    val description: String? = null,
    val notes: String? = null,
)

@Serializable
data class TransferDto(
    val id: String,
    @SerialName("from_account_id") val fromAccountId: String,
    @SerialName("to_account_id") val toAccountId: String,
    val date: String,
    @SerialName("amount_minor") val amountMinor: Long,
    @SerialName("to_amount_minor") val toAmountMinor: Long,
    @SerialName("from_currency") val fromCurrency: String,
    @SerialName("to_currency") val toCurrency: String,
    @SerialName("rate_micros") val rateMicros: Long,
    @SerialName("source_transaction_id") val sourceTransactionId: String,
    @SerialName("target_transaction_id") val targetTransactionId: String,
)

@Serializable
data class TransactionCreateRequest(
    @SerialName("account_id") val accountId: String,
    val date: String,
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val counterparty: String? = null,
    val description: String? = null,
    @SerialName("category_id") val categoryId: String? = null,
    val notes: String? = null,
    val source: String = "android",
    @SerialName("external_id") val externalId: String? = null,
)


// --- financial framework / planning (issue #82) ---

@Serializable
data class AllocationBucketDto(
    val bucket: String,
    val pct: Int,
    @SerialName("target_minor") val targetMinor: Long,
    @SerialName("spent_minor") val spentMinor: Long,
    @SerialName("remaining_minor") val remainingMinor: Long,
)

@Serializable
data class AllocationDto(
    val month: String,
    val currency: String,
    @SerialName("income_minor") val incomeMinor: Long,
    val needs: AllocationBucketDto,
    val wants: AllocationBucketDto,
    val savings: AllocationBucketDto,
    @SerialName("goals_required_monthly_minor") val goalsRequiredMonthlyMinor: Long = 0,
    @SerialName("pocket_minor") val pocketMinor: Long = 0,
    @SerialName("uncategorized_spent_minor") val uncategorizedSpentMinor: Long = 0,
)

@Serializable
data class RunwayDto(
    val currency: String,
    @SerialName("total_assets_minor") val totalAssetsMinor: Long,
    @SerialName("monthly_essential_minor") val monthlyEssentialMinor: Long,
    @SerialName("months_covered") val monthsCovered: Double? = null,
    @SerialName("target_3_months_minor") val target3MonthsMinor: Long,
    @SerialName("target_6_months_minor") val target6MonthsMinor: Long,
)

@Serializable
data class ProjectionEventDto(
    val id: String,
    val name: String,
    val date: String,
    val direction: String,
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val recurrence: String = "none",
)

@Serializable
data class ProjectionCurrencyDto(
    val currency: String,
    @SerialName("starting_minor") val startingMinor: Long,
    @SerialName("planned_income_minor") val plannedIncomeMinor: Long,
    @SerialName("planned_expenses_minor") val plannedExpensesMinor: Long,
    @SerialName("projected_minor") val projectedMinor: Long,
    val events: List<ProjectionEventDto> = emptyList(),
)

@Serializable
data class ProjectionDto(
    val to: String,
    val scenario: String,
    val currencies: List<ProjectionCurrencyDto> = emptyList(),
)

@Serializable
data class PlannedEventDto(
    val id: String,
    val name: String,
    val date: String,
    val direction: String,
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val scenario: String = "base",
    val status: String = "planned",
    @SerialName("include_in_projection") val includeInProjection: Boolean = true,
    val recurrence: String = "none",
    @SerialName("account_id") val accountId: String? = null,
    @SerialName("category_id") val categoryId: String? = null,
    val counterparty: String? = null,
    val notes: String? = null,
)

@Serializable
data class FrameworkEntryDto(
    val name: String,
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val note: String? = null,
)

@Serializable
data class FrameworkCategoryDto(
    val name: String,
    val bucket: String? = null,
)

@Serializable
data class FrameworkGoalDto(
    val name: String,
    @SerialName("target_minor") val targetMinor: Long,
    val currency: String,
    @SerialName("target_date") val targetDate: String? = null,
)

@Serializable
data class FrameworkMilestoneDto(
    val name: String,
    @SerialName("target_minor") val targetMinor: Long,
    @SerialName("target_date") val targetDate: String? = null,
)

@Serializable
data class FrameworkEventDto(
    val name: String,
    val date: String,
    val direction: String = "expense",
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val scenario: String = "base",
    @SerialName("include_in_projection") val includeInProjection: Boolean = true,
    val recurrence: String = "none",
)

@Serializable
data class FrameworkInvestmentDto(
    val name: String,
    @SerialName("asset_class") val assetClass: String = "other",
    @SerialName("invested_minor") val investedMinor: Long = 0,
    @SerialName("current_value_minor") val currentValueMinor: Long = 0,
    val currency: String,
    val symbol: String? = null,
)

@Serializable
data class FrameworkReminderDto(
    val title: String,
    @SerialName("due_date") val dueDate: String,
    val cadence: String = "none",
)

@Serializable
data class FrameworkConversionDto(
    @SerialName("from_currency") val fromCurrency: String,
    @SerialName("to_currency") val toCurrency: String,
    @SerialName("rate_micros") val rateMicros: Long,
    val date: String? = null,
)

@Serializable
data class FrameworkPocketDto(
    @SerialName("goal_minor") val goalMinor: Long,
    val currency: String,
    @SerialName("pocket_minor") val pocketMinor: Long,
)

@Serializable
data class FrameworkAccountDto(
    val name: String,
    val currency: String,
    @SerialName("balance_minor") val balanceMinor: Long = 0,
    val type: String = "checking",
)

@Serializable
data class FrameworkDraftDto(
    val accounts: List<FrameworkAccountDto> = emptyList(),
    val income: List<FrameworkEntryDto> = emptyList(),
    val expenses: List<FrameworkEntryDto> = emptyList(),
    val categories: List<FrameworkCategoryDto> = emptyList(),
    val goal: FrameworkGoalDto? = null,
    val milestones: List<FrameworkMilestoneDto> = emptyList(),
    @SerialName("planned_events") val plannedEvents: List<FrameworkEventDto> = emptyList(),
    val investments: List<FrameworkInvestmentDto> = emptyList(),
    val reminders: List<FrameworkReminderDto> = emptyList(),
    val conversion: FrameworkConversionDto? = null,
    @SerialName("pocket_scenarios") val pocketScenarios: List<FrameworkPocketDto> = emptyList(),
    val rules: List<String> = emptyList(),
    val checklist: List<String> = emptyList(),
)

@Serializable
data class FrameworkParseRequestDto(
    val filename: String,
    val content: String,
)

@Serializable
data class FrameworkDocumentDto(
    val id: String,
    val filename: String,
    val status: String,
    val draft: FrameworkDraftDto,
    val warnings: List<String> = emptyList(),
    val provider: String? = null,
    val model: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("applied_at") val appliedAt: String? = null,
)

@Serializable
data class FrameworkApplyRequestDto(
    @SerialName("apply_accounts") val applyAccounts: Boolean = true,
    @SerialName("apply_categories") val applyCategories: Boolean = true,
    @SerialName("apply_goal") val applyGoal: Boolean = true,
    @SerialName("apply_planned_events") val applyPlannedEvents: Boolean = true,
    @SerialName("apply_investments") val applyInvestments: Boolean = true,
    @SerialName("apply_reminders") val applyReminders: Boolean = true,
    @SerialName("apply_conversion") val applyConversion: Boolean = true,
)

@Serializable
data class FrameworkApplyResultDto(
    @SerialName("document_id") val documentId: String,
    val status: String,
    @SerialName("created_accounts") val createdAccounts: Int = 0,
    @SerialName("created_categories") val createdCategories: Int = 0,
    @SerialName("created_goal_id") val createdGoalId: String? = null,
    @SerialName("created_milestones") val createdMilestones: Int = 0,
    @SerialName("created_planned_events") val createdPlannedEvents: Int = 0,
    @SerialName("created_investments") val createdInvestments: Int = 0,
    @SerialName("created_reminders") val createdReminders: Int = 0,
    @SerialName("created_fx_rate_id") val createdFxRateId: String? = null,
)


@Serializable
data class PlannedEventCreateRequestDto(
    val name: String,
    val date: String,
    val direction: String,
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val scenario: String = "base",
    val status: String = "planned",
    @SerialName("include_in_projection") val includeInProjection: Boolean = true,
    val recurrence: String = "none",
    @SerialName("account_id") val accountId: String? = null,
    @SerialName("category_id") val categoryId: String? = null,
    val counterparty: String? = null,
    val notes: String? = null,
)

@Serializable
data class PlanningSettingsDto(
    @SerialName("needs_pct") val needsPct: Int = 50,
    @SerialName("wants_pct") val wantsPct: Int = 30,
    @SerialName("savings_pct") val savingsPct: Int = 20,
    @SerialName("expected_monthly_income_minor") val expectedMonthlyIncomeMinor: Long? = null,
)

@Serializable
data class PlanningSettingsUpdateDto(
    @SerialName("needs_pct") val needsPct: Int,
    @SerialName("wants_pct") val wantsPct: Int,
    @SerialName("savings_pct") val savingsPct: Int,
    @SerialName("expected_monthly_income_minor") val expectedMonthlyIncomeMinor: Long? = null,
)

@Serializable
data class PlanVsRealRowDto(
    val month: String,
    val currency: String,
    @SerialName("actual_income_minor") val actualIncomeMinor: Long,
    @SerialName("actual_expenses_minor") val actualExpensesMinor: Long,
    @SerialName("actual_net_minor") val actualNetMinor: Long,
    @SerialName("planned_income_minor") val plannedIncomeMinor: Long,
    @SerialName("planned_expenses_minor") val plannedExpensesMinor: Long,
    @SerialName("planned_net_minor") val plannedNetMinor: Long,
    @SerialName("difference_minor") val differenceMinor: Long,
)

@Serializable
data class PlanVsRealDto(
    val currency: String,
    val rows: List<PlanVsRealRowDto> = emptyList(),
)

@Serializable
data class ReminderDto(
    val id: String,
    val title: String,
    @SerialName("due_date") val dueDate: String,
    val cadence: String = "none",
    val notes: String? = null,
    @SerialName("completed_at") val completedAt: String? = null,
)

@Serializable
data class ReminderCreateRequestDto(
    val title: String,
    @SerialName("due_date") val dueDate: String,
    val cadence: String = "none",
    val notes: String? = null,
)

@Serializable
data class InvestmentDto(
    val id: String,
    val name: String,
    val symbol: String? = null,
    @SerialName("asset_class") val assetClass: String = "other",
    @SerialName("invested_minor") val investedMinor: Long = 0,
    @SerialName("current_value_minor") val currentValueMinor: Long = 0,
    @SerialName("gain_minor") val gainMinor: Long = 0,
    val currency: String,
    val notes: String? = null,
)

@Serializable
data class InvestmentTotalDto(
    val currency: String,
    @SerialName("invested_minor") val investedMinor: Long = 0,
    @SerialName("current_value_minor") val currentValueMinor: Long = 0,
    @SerialName("gain_minor") val gainMinor: Long = 0,
)

@Serializable
data class InvestmentListDto(
    val items: List<InvestmentDto> = emptyList(),
    val totals: List<InvestmentTotalDto> = emptyList(),
)

@Serializable
data class InvestmentCreateRequestDto(
    val name: String,
    val symbol: String? = null,
    @SerialName("asset_class") val assetClass: String = "fund",
    @SerialName("invested_minor") val investedMinor: Long,
    @SerialName("current_value_minor") val currentValueMinor: Long,
    val currency: String,
    val notes: String? = null,
)
