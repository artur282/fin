package com.artur282.fin.data.api

import com.artur282.fin.data.LedgerReader
import com.artur282.fin.data.SessionApi
import com.artur282.fin.data.auth.TokenSource
import com.artur282.fin.data.sync.SyncApi
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException

/**
 * Ktor client for the Fin API.
 *
 * Access tokens are sent as `Authorization: Bearer`. On a 401 with
 * `code == "unauthorized"` the client performs exactly one refresh through
 * `POST /v1/auth/refresh` (serialised by a mutex, refresh tokens rotate) and
 * replays the request once. A transport failure during refresh keeps the
 * session alive: only a refused refresh signs the user out. Tokens are never
 * written to the log.
 */
class FinApiClient(
    private val tokenStore: TokenSource,
    engine: HttpClientEngine? = null,
) : SyncApi, LedgerReader, SessionApi, FeatureApi, PlanningApi {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    private val client = HttpClient(engine ?: OkHttp.create()) {
        expectSuccess = false
        install(ContentNegotiation) { json(json) }
        install(HttpTimeout) {
            connectTimeoutMillis = 10_000
            requestTimeoutMillis = 20_000
        }
    }

    private val refreshMutex = Mutex()

    suspend fun login(baseUrl: String, email: String, password: String): AuthResponseDto {
        val response = postWithoutAuth {
            client.post("${baseUrl.trimEnd('/')}/v1/auth/login") {
                contentType(ContentType.Application.Json)
                setBody(
                    LoginRequestDto(
                        email = email,
                        password = password,
                        deviceName = "Fin Android",
                        platform = "android",
                    ),
                )
            }
        }
        if (!response.status.isSuccess()) throw response.toApiException()
        return response.body()
    }

    /** Public probe: whether this personal server still accepts its owner account. */
    suspend fun registrationStatus(baseUrl: String): RegistrationStatusDto {
        val response = try {
            client.get("${baseUrl.trimEnd('/')}/v1/auth/registration-status")
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw ApiException.offline()
        } catch (e: Exception) {
            throw ApiException.offline()
        }
        if (!response.status.isSuccess()) throw response.toApiException()
        return response.body()
    }

    /**
     * Creates the server user for a local profile being connected. The server's
     * single-user default closes registration once a user exists.
     */
    suspend fun register(
        baseUrl: String,
        email: String,
        password: String,
        baseCurrency: String,
    ): AuthResponseDto {
        val response = postWithoutAuth {
            client.post("${baseUrl.trimEnd('/')}/v1/auth/register") {
                contentType(ContentType.Application.Json)
                setBody(
                    RegisterRequestDto(
                        email = email,
                        password = password,
                        baseCurrency = baseCurrency,
                    ),
                )
            }
        }
        if (!response.status.isSuccess()) throw response.toApiException()
        return response.body()
    }

    /** Best-effort device revocation. Local sign-out never depends on it. */
    override suspend fun logout() {
        val token = tokenStore.accessToken() ?: return
        try {
            client.post("${tokenStore.baseUrl().trimEnd('/')}/v1/auth/logout") { bearerAuth(token) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Ignored on purpose: clearing the local session is the real sign-out.
        }
    }

    override suspend fun accountBalances(): List<AccountBalanceDto> =
        authorizedGet("/v1/accounts/balances").body()

    override suspend fun monthlyReport(month: String?, currency: String?): MonthlyReportDto {
        val params = buildList {
            if (!month.isNullOrBlank()) add("month=$month")
            if (!currency.isNullOrBlank()) add("currency=$currency")
        }
        val query = if (params.isEmpty()) "" else "?" + params.joinToString("&")
        return authorizedGet("/v1/reports/monthly$query").body()
    }


    // --- feature screens (issue #81) ---------------------------------------

    override suspend fun categories(): List<CategoryDto> =
        authorizedGet("/v1/categories").body()

    override suspend fun createCategory(request: CategoryCreateRequest): CategoryDto {
        val payload = buildJsonObject {
            put("name", request.name)
            put("kind", request.kind)
            if (request.bucket != null) put("bucket", request.bucket) else put("bucket", JsonNull)
        }
        return authorizedJson(HttpMethod.Post, "/v1/categories", payload.toString()).body()
    }

    override suspend fun updateCategory(
        id: String,
        name: String,
        kind: String,
        bucket: String?,
    ): CategoryDto {
        val payload = buildJsonObject {
            put("name", name)
            put("kind", kind)
            if (bucket != null) put("bucket", bucket) else put("bucket", JsonNull)
        }
        return authorizedJson(HttpMethod.Patch, "/v1/categories/$id", payload.toString()).body()
    }

    override suspend fun deleteCategory(id: String) {
        authorizedJson(HttpMethod.Delete, "/v1/categories/$id")
    }

    override suspend fun accounts(): List<AccountDto> =
        authorizedGet("/v1/accounts").body()

    override suspend fun createAccount(request: AccountCreateRequest): AccountDto {
        // Send every required field explicitly: kotlinx.serialization omits
        // properties equal to their defaults (e.g. type = "checking"), and the
        // API requires type even when it matches the default.
        val payload = buildJsonObject {
            put("name", request.name)
            put("type", request.type)
            put("currency", request.currency)
            put("opening_balance_minor", request.openingBalanceMinor)
        }
        return authorizedJson(HttpMethod.Post, "/v1/accounts", payload.toString()).body()
    }

    override suspend fun updateMe(
        preferredLanguage: String?,
        baseCurrency: String?,
        onboardingCompleted: Boolean?,
    ): UserDto {
        val payload = buildJsonObject {
            if (preferredLanguage != null) put("preferred_language", preferredLanguage)
            if (baseCurrency != null) put("base_currency", baseCurrency)
            if (onboardingCompleted != null) put("onboarding_completed", onboardingCompleted)
        }
        return authorizedJson(HttpMethod.Patch, "/v1/me", payload.toString()).body()
    }

    override suspend fun budgets(): List<BudgetDto> =
        authorizedGet("/v1/budgets").body()

    override suspend fun budgetStatus(month: String?, period: String?): List<BudgetStatusDto> {
        val params = buildList {
            if (!month.isNullOrBlank()) add("month=$month")
            if (!period.isNullOrBlank()) add("period=$period")
        }
        val query = if (params.isEmpty()) "" else "?" + params.joinToString("&")
        return authorizedGet("/v1/budgets/status$query").body()
    }

    override suspend fun budgetSuggestions(months: Int): List<BudgetSuggestionDto> =
        authorizedGet("/v1/budgets/suggestions?months=$months").body()

    override suspend fun createBudget(request: BudgetCreateRequest): BudgetDto =
        authorizedJson(HttpMethod.Post, "/v1/budgets", encode(request)).body()

    override suspend fun updateBudget(id: String, request: BudgetUpdateRequest): BudgetDto =
        authorizedJson(HttpMethod.Patch, "/v1/budgets/$id", encode(request)).body()

    override suspend fun deleteBudget(id: String) {
        authorizedJson(HttpMethod.Delete, "/v1/budgets/$id")
    }

    override suspend fun goals(): List<GoalDto> =
        authorizedGet("/v1/goals").body()

    override suspend fun createGoal(request: GoalCreateRequest): GoalDto =
        authorizedJson(HttpMethod.Post, "/v1/goals", encode(request)).body()

    override suspend fun updateGoal(
        id: String,
        name: String,
        targetMinor: Long,
        currency: String,
        targetDate: String,
        accountId: String?,
        priority: Int?,
    ): GoalDto {
        val payload = buildJsonObject {
            put("name", name)
            put("target_minor", targetMinor)
            put("currency", currency)
            put("target_date", targetDate)
            if (accountId != null) put("account_id", accountId) else put("account_id", JsonNull)
            priority?.let { put("priority", it) }
        }
        return authorizedJson(HttpMethod.Patch, "/v1/goals/$id", payload.toString()).body()
    }

    override suspend fun deleteGoal(id: String) {
        authorizedJson(HttpMethod.Delete, "/v1/goals/$id")
    }

    override suspend fun goalMilestones(goalId: String): List<GoalMilestoneDto> =
        authorizedJson(HttpMethod.Get, "/v1/goals/$goalId/milestones").body()

    override suspend fun createGoalMilestone(
        goalId: String,
        request: GoalMilestoneCreateRequest,
    ): GoalMilestoneDto =
        authorizedJson(HttpMethod.Post, "/v1/goals/$goalId/milestones", encode(request)).body()

    override suspend fun deleteGoalMilestone(goalId: String, milestoneId: String) {
        authorizedJson(HttpMethod.Delete, "/v1/goals/$goalId/milestones/$milestoneId")
    }

    override suspend fun subscriptions(): List<SubscriptionDto> =
        authorizedGet("/v1/subscriptions").body()

    override suspend fun createSubscription(request: SubscriptionCreateRequest): SubscriptionDto =
        authorizedJson(HttpMethod.Post, "/v1/subscriptions", encode(request)).body()

    override suspend fun updateSubscription(
        id: String,
        request: SubscriptionUpdateRequest,
    ): SubscriptionDto =
        authorizedJson(
            HttpMethod.Patch,
            "/v1/subscriptions/$id",
            encode(request),
        ).body()

    override suspend fun detectSubscriptions(): SubscriptionDetectionDto =
        authorizedJson(HttpMethod.Post, "/v1/subscriptions/detect").body()

    override suspend fun updateSubscriptionStatus(id: String, status: String): SubscriptionDto =
        authorizedJson(
            HttpMethod.Patch,
            "/v1/subscriptions/$id",
            encode(SubscriptionStatusRequest(status)),
        ).body()

    override suspend fun deleteSubscription(id: String) {
        authorizedJson(HttpMethod.Delete, "/v1/subscriptions/$id")
    }

    override suspend fun forecast(months: Int, currency: String?): ForecastDto {
        val query = buildList {
            add("months=$months")
            if (!currency.isNullOrBlank()) add("currency=$currency")
        }.joinToString("&")
        return authorizedGet("/v1/forecast?$query").body()
    }

    override suspend fun aiStatus(): AIStatusDto =
        authorizedGet("/v1/ai/status").body()

    override suspend fun aiProviders(): List<AIProviderDto> =
        authorizedGet("/v1/ai/providers").body()

    override suspend fun createAiProvider(request: AIProviderCreateRequest): AIProviderDto =
        authorizedJson(HttpMethod.Post, "/v1/ai/providers", encode(request)).body()

    override suspend fun testAiProvider(id: String): AIProviderTestDto =
        authorizedJson(HttpMethod.Post, "/v1/ai/providers/$id/test").body()

    override suspend fun deleteAiProvider(id: String) {
        authorizedJson(HttpMethod.Delete, "/v1/ai/providers/$id")
    }

    override suspend fun aiAsk(request: AIQuestionRequest): AIAnswerDto =
        authorizedJson(HttpMethod.Post, "/v1/ai/ask", encode(request)).body()

    override suspend fun aiSummary(request: AISummaryRequest): AISummaryDto =
        authorizedJson(HttpMethod.Post, "/v1/ai/summary", encode(request)).body()

    override suspend fun anomalies(explain: Boolean): AnomalyListDto =
        authorizedGet("/v1/anomalies?explain=$explain").body()

    override suspend fun aiOcr(request: AIOCRRequest): AIOCRDto =
        authorizedJson(HttpMethod.Post, "/v1/ai/ocr", encode(request)).body()

    override suspend fun categorizationRules(): List<AICategorizationRuleDto> =
        authorizedJson(HttpMethod.Get, "/v1/ai/categorization-rules").body()

    override suspend fun deleteCategorizationRule(id: String) {
        authorizedJson(HttpMethod.Delete, "/v1/ai/categorization-rules/$id")
    }

    override suspend fun categorizeTransaction(transactionId: String, apply: Boolean): AICategorizeDto =
        authorizedJson(
            HttpMethod.Post,
            "/v1/ai/categorize",
            encode(AICategorizeRequest(transactionId, apply)),
        ).body()

    override suspend fun categorizeBulk(apply: Boolean, limit: Int): AICategorizeBulkDto =
        authorizedJson(
            HttpMethod.Post,
            "/v1/ai/categorize/bulk",
            encode(AICategorizeBulkRequest(apply, limit)),
        ).body()

    override suspend fun bulkCategorize(
        transactionIds: List<String>,
        categoryId: String?,
    ): BulkCategorizeDto =
        authorizedJson(
            HttpMethod.Post,
            "/v1/transactions/bulk-categorize",
            encode(BulkCategorizeRequest(transactionIds, categoryId)),
        ).body()

    override suspend fun inferImportMapping(request: ImportMappingInferRequest): ImportMappingInferDto =
        authorizedJson(HttpMethod.Post, "/v1/imports/infer-mapping", encode(request)).body()

    override suspend fun previewImport(request: ImportPreviewRequest): ImportPreviewDto =
        authorizedJson(HttpMethod.Post, "/v1/imports/preview", encode(request)).body()

    override suspend fun previewImportPdf(request: ImportPreviewPdfRequest): ImportPreviewDto =
        authorizedJson(HttpMethod.Post, "/v1/imports/preview-pdf", encode(request)).body()

    override suspend fun commitImport(importId: String): ImportCommitDto =
        authorizedJson(HttpMethod.Post, "/v1/imports/$importId/commit").body()

    override suspend fun createTransaction(request: TransactionCreateRequest): TransactionDto =
        authorizedJson(HttpMethod.Post, "/v1/transactions", encode(request)).body()

    override suspend fun createTransfer(request: TransferCreateRequest): TransferDto =
        authorizedJson(HttpMethod.Post, "/v1/transfers", encode(request)).body()

    override suspend fun deleteTransfer(id: String) {
        authorizedJson(HttpMethod.Delete, "/v1/transfers/$id")
    }

    /** Full server account export (GET /v1/export) as the raw JSON document. */
    suspend fun exportData(): String = authorizedGet("/v1/export").bodyAsText()

    suspend fun devices(): List<DeviceDto> = authorizedGet("/v1/devices").body()

    suspend fun revokeDevice(id: String) {
        authorizedJson(HttpMethod.Delete, "/v1/devices/$id")
    }

    suspend fun forgotPassword(baseUrl: String, email: String): MessageDto {
        val body = buildJsonObject { put("email", email) }.toString()
        val response = postWithoutAuth {
            client.post("${baseUrl.trimEnd('/')}/v1/auth/password/forgot") {
                contentType(ContentType.Application.Json)
                setBody(TextContent(body, ContentType.Application.Json))
            }
        }
        if (!response.status.isSuccess()) throw response.toApiException()
        return response.body()
    }

    suspend fun resetPassword(baseUrl: String, token: String, newPassword: String) {
        val body = buildJsonObject {
            put("token", token)
            put("new_password", newPassword)
        }.toString()
        val response = postWithoutAuth {
            client.post("${baseUrl.trimEnd('/')}/v1/auth/password/reset") {
                contentType(ContentType.Application.Json)
                setBody(TextContent(body, ContentType.Application.Json))
            }
        }
        if (!response.status.isSuccess()) throw response.toApiException()
    }

    override suspend fun allocation(month: String?, currency: String?): AllocationDto {
        val params = buildList {
            if (!month.isNullOrBlank()) add("month=$month")
            if (!currency.isNullOrBlank()) add("currency=$currency")
        }
        val query = if (params.isEmpty()) "" else "?" + params.joinToString("&")
        return authorizedJson(HttpMethod.Get, "/v1/planning/allocation$query").body()
    }

    override suspend fun runway(currency: String?): RunwayDto {
        val query = if (currency.isNullOrBlank()) "" else "?currency=$currency"
        return authorizedJson(HttpMethod.Get, "/v1/planning/runway$query").body()
    }

    override suspend fun planningProjection(to: String?, scenario: String?): ProjectionDto {
        val params = buildList {
            if (!to.isNullOrBlank()) add("to=$to")
            if (!scenario.isNullOrBlank()) add("scenario=$scenario")
        }
        val query = if (params.isEmpty()) "" else "?" + params.joinToString("&")
        return authorizedJson(HttpMethod.Get, "/v1/planning/projection$query").body()
    }

    override suspend fun plannedEvents(): List<PlannedEventDto> =
        authorizedJson(HttpMethod.Get, "/v1/planned-events").body()

    override suspend fun parseFramework(filename: String, content: String): FrameworkDocumentDto =
        authorizedJson(
            HttpMethod.Post,
            "/v1/ai/framework/parse",
            encode(FrameworkParseRequestDto(filename, content)),
        ).body()

    override suspend fun latestFramework(): FrameworkDocumentDto? = try {
        authorizedJson(HttpMethod.Get, "/v1/ai/framework/latest").body()
    } catch (e: ApiException) {
        if (e.status == 404) null else throw e
    }

    override suspend fun applyFramework(documentId: String, request: FrameworkApplyRequestDto): FrameworkApplyResultDto =
        authorizedJson(HttpMethod.Post, "/v1/ai/framework/$documentId/apply", encode(request)).body()

    override suspend fun planningSettings(): PlanningSettingsDto? =
        authorizedJson(HttpMethod.Get, "/v1/planning/settings").body()

    override suspend fun updatePlanningSettings(request: PlanningSettingsUpdateDto): PlanningSettingsDto? =
        authorizedJson(HttpMethod.Patch, "/v1/planning/settings", encode(request)).body()

    override suspend fun createPlannedEvent(request: PlannedEventCreateRequestDto): PlannedEventDto? =
        authorizedJson(HttpMethod.Post, "/v1/planned-events", encode(request)).body()

    override suspend fun deletePlannedEvent(id: String) {
        authorizedJson(HttpMethod.Delete, "/v1/planned-events/$id")
    }

    override suspend fun settlePlannedEvent(id: String) {
        authorizedJson(HttpMethod.Post, "/v1/planned-events/$id/settle")
    }

    override suspend fun postPlannedEvent(id: String) {
        authorizedJson(HttpMethod.Post, "/v1/planned-events/$id/post")
    }

    override suspend fun reminders(): List<ReminderDto> =
        authorizedJson(HttpMethod.Get, "/v1/reminders").body()

    override suspend fun createReminder(request: ReminderCreateRequestDto): ReminderDto? =
        authorizedJson(HttpMethod.Post, "/v1/reminders", encode(request)).body()

    override suspend fun completeReminder(id: String) {
        authorizedJson(HttpMethod.Post, "/v1/reminders/$id/complete")
    }

    override suspend fun deleteReminder(id: String) {
        authorizedJson(HttpMethod.Delete, "/v1/reminders/$id")
    }

    override suspend fun investments(): InvestmentListDto? =
        authorizedJson(HttpMethod.Get, "/v1/investments").body()

    override suspend fun createInvestment(request: InvestmentCreateRequestDto): InvestmentDto? =
        authorizedJson(HttpMethod.Post, "/v1/investments", encode(request)).body()

    override suspend fun deleteInvestment(id: String) {
        authorizedJson(HttpMethod.Delete, "/v1/investments/$id")
    }

    override suspend fun planVsReal(from: String, to: String, currency: String?): PlanVsRealDto? {
        val params = buildList {
            add("from=$from")
            add("to=$to")
            if (!currency.isNullOrBlank()) add("currency=$currency")
        }
        return authorizedJson(HttpMethod.Get, "/v1/planning/plan-vs-real?" + params.joinToString("&")).body()
    }

    private inline fun <reified T> encode(value: T): String = json.encodeToString(value)

    // --- sync -------------------------------------------------------------


    override suspend fun bootstrap(): BootstrapDto =
        authorizedGet("/v1/sync/bootstrap").body()

    override suspend fun pull(since: Long, limit: Int): PullResponseDto =
        authorizedGet("/v1/sync/pull?since=$since&limit=$limit").body()

    override suspend fun push(mutations: List<MutationDto>): PushResponseDto {
        val request = PushRequestDto(mutations = mutations)
        return authorizedPost("/v1/sync/push", request).body()
    }

    /** Maps transport failures of the unauthenticated auth calls to an offline error. */
    private suspend fun postWithoutAuth(send: suspend () -> HttpResponse): HttpResponse = try {
        send()
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        throw ApiException.offline()
    } catch (e: Exception) {
        throw ApiException.offline()
    }

    private suspend fun authorizedGet(path: String): HttpResponse =
        authorized { token -> sendGet(path, token) }

    private suspend fun authorizedPost(path: String, request: PushRequestDto): HttpResponse =
        authorized { token -> sendPost(path, token, request) }

    /**
     * Sends an authenticated request, refreshing once on a 401 `unauthorized`.
     * A transport failure during refresh keeps the session alive: only a
     * refused refresh signs the user out.
     */
    private suspend fun authorized(send: suspend (String?) -> HttpResponse): HttpResponse {
        val usedToken = tokenStore.accessToken()
        var response = send(usedToken)
        if (response.status == HttpStatusCode.Unauthorized) {
            val failure = response.toApiException()
            if (failure.code != CODE_UNAUTHORIZED) throw failure
            when (refreshIfNeeded(usedToken)) {
                RefreshOutcome.REFRESHED ->
                    response = send(tokenStore.accessToken())
                // A dead network is not proof that the refresh token is invalid:
                // keep the session and let the user retry.
                RefreshOutcome.UNAVAILABLE -> throw ApiException.offline()
                RefreshOutcome.REJECTED -> throw failure
            }
        }
        if (!response.status.isSuccess()) throw response.toApiException()
        return response
    }

    private suspend fun sendGet(path: String, token: String?): HttpResponse {
        val url = tokenStore.baseUrl().trimEnd('/') + path
        return try {
            client.get(url) {
                if (token != null) bearerAuth(token)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw ApiException.offline()
        } catch (e: Exception) {
            throw ApiException.offline()
        }
    }

    private suspend fun sendPost(
        path: String,
        token: String?,
        request: PushRequestDto,
    ): HttpResponse {
        val url = tokenStore.baseUrl().trimEnd('/') + path
        return try {
            client.post(url) {
                if (token != null) bearerAuth(token)
                contentType(ContentType.Application.Json)
                setBody(request)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw ApiException.offline()
        } catch (e: Exception) {
            throw ApiException.offline()
        }
    }


    private suspend fun authorizedJson(
        method: HttpMethod,
        path: String,
        body: String? = null,
    ): HttpResponse = authorized { token -> sendJson(method, path, token, body) }

    private suspend fun sendJson(
        method: HttpMethod,
        path: String,
        token: String?,
        body: String?,
    ): HttpResponse {
        val url = tokenStore.baseUrl().trimEnd('/') + path
        return try {
            client.request(url) {
                this.method = method
                if (token != null) bearerAuth(token)
                if (body != null) {
                    contentType(ContentType.Application.Json)
                    setBody(TextContent(body, ContentType.Application.Json))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw ApiException.offline()
        } catch (e: Exception) {
            throw ApiException.offline()
        }
    }

    /**
     * Refreshes only when the stored access token is still the one that failed:
     * a request that lost the race with a refresh just retries.
     */
    private suspend fun refreshIfNeeded(usedToken: String?): RefreshOutcome =
        refreshMutex.withLock {
            val current = tokenStore.accessToken()
            if (!current.isNullOrBlank() && current != usedToken) {
                return@withLock RefreshOutcome.REFRESHED
            }
            val refreshToken = tokenStore.refreshToken() ?: return@withLock RefreshOutcome.REJECTED
            val response = try {
                client.post("${tokenStore.baseUrl().trimEnd('/')}/v1/auth/refresh") {
                    contentType(ContentType.Application.Json)
                    setBody(RefreshRequestDto(refreshToken))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@withLock RefreshOutcome.UNAVAILABLE
            }
            if (!response.status.isSuccess()) {
                return@withLock if (response.status.value >= 500) {
                    RefreshOutcome.UNAVAILABLE
                } else {
                    RefreshOutcome.REJECTED
                }
            }
            val pair = try {
                response.body<TokenPairDto>()
            } catch (_: Exception) {
                return@withLock RefreshOutcome.REJECTED
            }
            tokenStore.saveTokens(pair.accessToken, pair.refreshToken)
            RefreshOutcome.REFRESHED
        }

    private suspend fun HttpResponse.toApiException(): ApiException {
        val text = try {
            bodyAsText()
        } catch (_: Exception) {
            ""
        }
        val detail = try {
            json.decodeFromString<ApiErrorEnvelope>(text).error
        } catch (_: Exception) {
            null
        }
        return ApiException(
            status = status.value,
            code = detail?.code ?: "http_${status.value}",
            message = detail?.message ?: "Request failed with HTTP ${status.value}",
            requestId = detail?.requestId,
        )
    }

    private enum class RefreshOutcome { REFRESHED, REJECTED, UNAVAILABLE }

    private companion object {
        const val CODE_UNAUTHORIZED = "unauthorized"
    }
}