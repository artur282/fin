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
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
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
) : SyncApi, LedgerReader, SessionApi {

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