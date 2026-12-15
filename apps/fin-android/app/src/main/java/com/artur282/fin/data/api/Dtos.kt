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
    val version: Int = 1,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("deleted_at") val deletedAt: String? = null,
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
    val version: Int = 1,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("deleted_at") val deletedAt: String? = null,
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
