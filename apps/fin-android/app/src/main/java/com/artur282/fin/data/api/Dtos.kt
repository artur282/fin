package com.artur282.fin.data.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Wire shapes mirroring apps/fin-api/src/fin_api/schemas.py. Only the fields
// this scaffold reads are modelled; the client ignores unknown keys, so adding
// fields to the API does not break the app.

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
data class SubscriptionSummaryDto(
    val count: Int = 0,
    @SerialName("monthly_minor") val monthlyMinor: Long = 0,
)

@Serializable
data class MonthlyReportDto(
    val month: String,
    val currency: String,
    @SerialName("income_minor") val incomeMinor: Long,
    @SerialName("expenses_minor") val expensesMinor: Long,
    @SerialName("net_minor") val netMinor: Long,
    @SerialName("top_categories") val topCategories: List<CategoryTotalDto> = emptyList(),
    val subscriptions: SubscriptionSummaryDto = SubscriptionSummaryDto(),
    @SerialName("excluded_transactions") val excludedTransactions: Int = 0,
    val note: String = "",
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
