package com.artur282.fin.data.api

import com.artur282.fin.data.auth.TokenSource
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Preserve tests for the API client behavior the sync work reuses: a 401 with
 * `code == "unauthorized"` refreshes once and replays with the new token, and
 * the server error envelope still becomes a typed [ApiException].
 */
class FinApiClientTest {

    @Test
    fun refreshesOnceAndReplaysWithTheNewToken() = runTest {
        val tokens = FakeTokens()
        val seen = mutableListOf<String?>()
        val engine = MockEngine { request ->
            seen += request.headers[HttpHeaders.Authorization]
            when {
                request.url.encodedPath == "/v1/auth/refresh" -> respondJson(
                    """{"access_token":"new-access","refresh_token":"rotated","token_type":"bearer","expires_in":900}""",
                )
                request.headers[HttpHeaders.Authorization] == "Bearer new-access" -> respondJson(
                    """[{"account_id":"a1","name":"Checking","currency":"EUR","balance_minor":12345}]""",
                )
                else -> respondJson(
                    """{"error":{"code":"unauthorized","message":"expired token","request_id":"req-1"}}""",
                    HttpStatusCode.Unauthorized,
                )
            }
        }

        val client = FinApiClient(tokens, engine)
        val balances = client.accountBalances()

        assertEquals(1, balances.size)
        assertEquals(12345L, balances.single().balanceMinor)
        assertEquals("new-access" to "rotated", tokens.saved)
        assertEquals(
            listOf("Bearer old-access", null, "Bearer new-access"),
            seen,
        )
    }

    @Test
    fun serverErrorsBecomeTypedApiExceptions() = runTest {
        val engine = MockEngine {
            respondJson(
                """{"error":{"code":"validation_error","message":"bad input","request_id":"req-9"}}""",
                HttpStatusCode.UnprocessableEntity,
            )
        }
        val client = FinApiClient(FakeTokens(), engine)

        val failure = runCatching { client.accountBalances() }.exceptionOrNull()

        assertTrue(failure is ApiException)
        failure as ApiException
        assertEquals(422, failure.status)
        assertEquals("validation_error", failure.code)
        assertEquals("bad input", failure.message)
        assertEquals("req-9", failure.requestId)
    }

    @Test
    fun monthlyReportSendsTheRequestedCurrencyAndParsesConversionMetadata() = runTest {
        val queries = mutableListOf<String?>()
        val engine = MockEngine { request ->
            queries += request.url.encodedQuery
            respondJson(
                """
                {"month":"2026-05","currency":"USD","income_minor":0,"expenses_minor":0,
                 "net_minor":0,"converted_transactions":2,
                 "applied_rates":[{"from_currency":"USD","to_currency":"EUR",
                 "rate_date":"2026-05-01","rate_micros":800000,"reciprocal":false}]}
                """.trimIndent(),
            )
        }
        val client = FinApiClient(FakeTokens(), engine)

        val report = client.monthlyReport("2026-05", "USD")
        client.monthlyReport("2026-05", null)

        assertEquals("month=2026-05&currency=USD", queries[0])
        assertEquals("month=2026-05", queries[1])
        assertEquals(2, report.convertedTransactions)
        assertEquals(800_000L, report.appliedRates.single().rateMicros)
        assertEquals("USD", report.appliedRates.single().fromCurrency)
        assertEquals(false, report.appliedRates.single().reciprocal)
    }

    @Test
    fun createAccountSendsExplicitRequiredFieldsIncludingDefaultType() = runTest {
        var payload = ""
        val engine = MockEngine { request ->
            payload = (request.body as TextContent).text
            respondJson(
                """{"id":"acc-1","name":"Wallet","type":"checking","currency":"USDC"}""",
            )
        }
        val client = FinApiClient(FakeTokens(), engine)

        val account = client.createAccount(
            AccountCreateRequest(name = "Wallet", type = "checking", currency = "USDC"),
        )

        assertEquals("acc-1", account.id)
        assertEquals("checking", account.type)
        assertEquals("USDC", account.currency)
        assertTrue(payload.contains("\"type\":\"checking\""))
        assertTrue(payload.contains("\"currency\":\"USDC\""))
        assertTrue(payload.contains("\"opening_balance_minor\":0"))
    }

    @Test
    fun registrationStatusAndUpdateMeParseOnboardingPreferences() = runTest {
        val seen = mutableListOf<Pair<String, String>>()
        val engine = MockEngine { request ->
            seen += request.url.encodedPath to request.method.value
            when (request.url.encodedPath) {
                "/v1/auth/registration-status" -> respondJson(
                    """{"registration_open":true,"single_user":true}""",
                )
                "/v1/me" -> respondJson(
                    """
                    {"id":"u1","email":"qa@example.com","base_currency":"USD",
                     "created_at":"2026-12-25T00:00:00Z","preferred_language":"es",
                     "onboarding_completed":true}
                    """.trimIndent(),
                )
                else -> respondJson("{}", HttpStatusCode.NotFound)
            }
        }
        val client = FinApiClient(FakeTokens(), engine)

        val status = client.registrationStatus("http://test.local")
        val user = client.updateMe(
            preferredLanguage = "es",
            baseCurrency = "USD",
            onboardingCompleted = true,
        )

        assertTrue(status.registrationOpen)
        assertTrue(status.singleUser)
        assertEquals("es", user.preferredLanguage)
        assertEquals("USD", user.baseCurrency)
        assertTrue(user.onboardingCompleted)
        assertEquals(
            listOf(
                "/v1/auth/registration-status" to "GET",
                "/v1/me" to "PATCH",
            ),
            seen,
        )
    }

    private fun MockRequestHandleScope.respondJson(
        content: String,
        status: HttpStatusCode = HttpStatusCode.OK,
    ) = respond(
        content = content,
        status = status,
        headers = headersOf(HttpHeaders.ContentType, "application/json"),
    )

    private class FakeTokens : TokenSource {
        private var access = "old-access"
        private var refresh = "refresh-1"
        var saved: Pair<String, String>? = null

        override fun baseUrl(): String = "http://test.local"
        override fun accessToken(): String = access
        override fun refreshToken(): String = refresh
        override fun saveTokens(accessToken: String, refreshToken: String) {
            access = accessToken
            refresh = refreshToken
            saved = accessToken to refreshToken
        }
    }
}
