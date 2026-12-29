package com.artur282.fin.ui.login

import com.artur282.fin.data.api.FinApiClient
import com.artur282.fin.data.auth.TokenSource
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** S6: forgot/reset password flow on the login screen. */
@OptIn(ExperimentalCoroutinesApi::class)
class PasswordResetViewModelTest {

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
    fun forgotPasswordValidatesEmailAndShowsTheServerMessage() = runTest(dispatcher) {
        val requests = mutableListOf<CapturedRequest>()
        val engine = MockEngine { request ->
            requests += request.capture()
            when (request.url.encodedPath) {
                "/v1/auth/registration-status" -> respondJson(
                    """{"registration_open":false,"single_user":true}""",
                )
                "/v1/auth/password/forgot" -> respondJson(
                    """{"message":"if the email is registered, a password reset link has been sent"}""",
                    HttpStatusCode.Accepted,
                )
                else -> respondJson("{}", HttpStatusCode.NotFound)
            }
        }
        val viewModel = viewModel(engine)

        viewModel.startPasswordReset()
        assertEquals(PasswordResetStep.REQUEST, viewModel.state.value.passwordResetStep)

        viewModel.requestPasswordReset()
        assertEquals("Email is required", viewModel.state.value.error)

        viewModel.onEmailChange("not-an-email")
        viewModel.requestPasswordReset()
        assertEquals("Enter a valid email address.", viewModel.state.value.error)

        viewModel.onEmailChange("  user@example.com  ")
        viewModel.requestPasswordReset()

        val state = awaitState(viewModel) {
            !it.submitting && it.passwordResetStep == PasswordResetStep.RESET
        }
        assertNull(state.error)
        assertEquals(
            "if the email is registered, a password reset link has been sent",
            state.resetMessage,
        )
        val forgot = requests.single { it.path == "/v1/auth/password/forgot" }
        assertEquals("POST", forgot.method)
        assertEquals("fin.example.com", forgot.host)
        assertNull(forgot.authorization)
        assertTrue(forgot.body, forgot.body.contains("\"email\":\"user@example.com\""))
    }

    @Test
    fun forgotPasswordFailureShowsApiErrorAndKeepsTheRequestStep() = runTest(dispatcher) {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/v1/auth/registration-status" -> respondJson(
                    """{"registration_open":false,"single_user":true}""",
                )
                "/v1/auth/password/forgot" -> respondJson(
                    """{"error":{"code":"rate_limited","message":"too many requests","request_id":"req-9"}}""",
                    HttpStatusCode.TooManyRequests,
                )
                else -> respondJson("{}", HttpStatusCode.NotFound)
            }
        }
        val viewModel = viewModel(engine)
        viewModel.startPasswordReset()
        viewModel.onEmailChange("user@example.com")

        viewModel.requestPasswordReset()

        val state = awaitState(viewModel) { !it.submitting && it.error != null }
        assertEquals("too many requests", state.error)
        assertEquals("req-9", state.requestId)
        assertEquals(PasswordResetStep.REQUEST, state.passwordResetStep)
        assertNull(state.resetMessage)
    }

    @Test
    fun resetPasswordValidatesTokenAndPasswordLengthThenClearsSession() = runTest(dispatcher) {
        val requests = mutableListOf<CapturedRequest>()
        val engine = MockEngine { request ->
            requests += request.capture()
            when (request.url.encodedPath) {
                "/v1/auth/registration-status" -> respondJson(
                    """{"registration_open":false,"single_user":true}""",
                )
                "/v1/auth/password/forgot" -> respondJson(
                    """{"message":"if the email is registered, a password reset link has been sent"}""",
                    HttpStatusCode.Accepted,
                )
                "/v1/auth/password/reset" -> {
                    assertEquals("POST", request.method.value)
                    respond("", HttpStatusCode.NoContent)
                }
                else -> respondJson("{}", HttpStatusCode.NotFound)
            }
        }
        var cleared = 0
        var resetCallbacks = 0
        val viewModel = viewModel(
            engine = engine,
            onClearTokens = { cleared += 1 },
            onPasswordReset = { resetCallbacks += 1 },
        )
        reachResetStep(viewModel)

        viewModel.onResetTokenChange("   ")
        viewModel.onNewPasswordChange("long-enough-1")
        viewModel.submitPasswordReset()
        assertEquals("Reset token is required", viewModel.state.value.error)

        viewModel.onResetTokenChange("  tok-123  ")
        viewModel.onNewPasswordChange("short")
        viewModel.submitPasswordReset()
        assertEquals("Password must be between 8 and 128 characters.", viewModel.state.value.error)

        viewModel.onNewPasswordChange("x".repeat(129))
        viewModel.submitPasswordReset()
        assertEquals("Password must be between 8 and 128 characters.", viewModel.state.value.error)
        assertEquals(0, requests.count { it.path == "/v1/auth/password/reset" })
        assertEquals(0, cleared)
        assertEquals(0, resetCallbacks)

        viewModel.onNewPasswordChange("new-password-123")
        viewModel.submitPasswordReset()

        val state = awaitState(viewModel) {
            !it.submitting && it.notice != null && it.passwordResetStep == null
        }
        assertEquals("Password updated. Sign in with your new password.", state.notice)
        assertNull(state.error)
        assertNull(state.resetMessage)
        assertTrue(state.resetToken.isEmpty())
        assertTrue(state.newPassword.isEmpty())
        assertEquals(1, cleared)
        assertEquals(1, resetCallbacks)
        val reset = requests.single { it.path == "/v1/auth/password/reset" }
        assertEquals("fin.example.com", reset.host)
        assertNull(reset.authorization)
        assertTrue(reset.body.contains("\"token\":\"tok-123\""))
        assertTrue(reset.body.contains("\"new_password\":\"new-password-123\""))
    }

    @Test
    fun resetPasswordServerErrorStaysOnResetStepAndDoesNotClearTokens() = runTest(dispatcher) {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/v1/auth/registration-status" -> respondJson(
                    """{"registration_open":false,"single_user":true}""",
                )
                "/v1/auth/password/forgot" -> respondJson(
                    """{"message":"if the email is registered, a password reset link has been sent"}""",
                    HttpStatusCode.Accepted,
                )
                "/v1/auth/password/reset" -> respondJson(
                    """{"error":{"code":"invalid_token","message":"reset token is invalid or expired","request_id":"req-2"}}""",
                    HttpStatusCode.BadRequest,
                )
                else -> respondJson("{}", HttpStatusCode.NotFound)
            }
        }
        var cleared = 0
        var resetCallbacks = 0
        val viewModel = viewModel(
            engine = engine,
            onClearTokens = { cleared += 1 },
            onPasswordReset = { resetCallbacks += 1 },
        )
        reachResetStep(viewModel)
        viewModel.onResetTokenChange("tok-123")
        viewModel.onNewPasswordChange("new-password-123")

        viewModel.submitPasswordReset()

        val state = awaitState(viewModel) { !it.submitting && it.error != null }
        assertEquals("reset token is invalid or expired", state.error)
        assertEquals("req-2", state.requestId)
        assertEquals(PasswordResetStep.RESET, state.passwordResetStep)
        assertNull(state.notice)
        assertEquals("tok-123", state.resetToken)
        assertEquals(0, cleared)
        assertEquals(0, resetCallbacks)
    }

    @Test
    fun resetFlowRejectsCleartextBaseUrlWhenDisabledAndUsesTheCurrentBaseUrl() = runTest(dispatcher) {
        val requests = mutableListOf<CapturedRequest>()
        val engine = MockEngine { request ->
            requests += request.capture()
            when (request.url.encodedPath) {
                "/v1/auth/registration-status" -> respondJson(
                    """{"registration_open":false,"single_user":true}""",
                )
                "/v1/auth/password/forgot" -> respondJson(
                    """{"message":"sent"}""",
                    HttpStatusCode.Accepted,
                )
                else -> respondJson("{}", HttpStatusCode.NotFound)
            }
        }
        val viewModel = viewModel(
            engine = engine,
            baseUrl = "http://fin.example.com",
            cleartextAllowed = false,
        )
        viewModel.startPasswordReset()
        viewModel.onEmailChange("user@example.com")

        viewModel.requestPasswordReset()
        assertEquals("The API URL must start with https://", viewModel.state.value.error)
        assertEquals(0, requests.count { it.path == "/v1/auth/password/forgot" })

        viewModel.onBaseUrlChange("https://fin.example.com/")
        viewModel.requestPasswordReset()

        val state = awaitState(viewModel) {
            !it.submitting && it.passwordResetStep == PasswordResetStep.RESET
        }
        assertEquals("sent", state.resetMessage)
        assertEquals("fin.example.com", requests.single { it.path == "/v1/auth/password/forgot" }.host)
    }

    @Test
    fun backToLoginLeavesTheResetFlowWithoutClearingTheEmail() = runTest(dispatcher) {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/v1/auth/registration-status" -> respondJson(
                    """{"registration_open":false,"single_user":true}""",
                )
                "/v1/auth/password/forgot" -> respondJson(
                    """{"message":"sent"}""",
                    HttpStatusCode.Accepted,
                )
                else -> respondJson("{}", HttpStatusCode.NotFound)
            }
        }
        val viewModel = viewModel(engine)
        reachResetStep(viewModel, email = "user@example.com")
        viewModel.onResetTokenChange("tok")
        viewModel.onNewPasswordChange("new-password-123")

        viewModel.backToLogin()

        val state = viewModel.state.value
        assertNull(state.passwordResetStep)
        assertNull(state.error)
        assertNull(state.notice)
        assertNull(state.resetMessage)
        assertTrue(state.resetToken.isEmpty())
        assertTrue(state.newPassword.isEmpty())
        assertEquals("user@example.com", state.email)
    }

    @Test
    fun signInStillStoresTokensAndInvokesCallbacks() = runTest(dispatcher) {
        val requests = mutableListOf<CapturedRequest>()
        val engine = MockEngine { request ->
            requests += request.capture()
            when (request.url.encodedPath) {
                "/v1/auth/registration-status" -> respondJson(
                    """{"registration_open":false,"single_user":true}""",
                )
                "/v1/auth/login" -> respondJson(
                    """
                    {"user":{"id":"u1","email":"user@example.com","base_currency":"EUR",
                      "created_at":"2026-12-29T00:00:00Z","preferred_language":"es",
                      "onboarding_completed":true},
                     "tokens":{"access_token":"access-1","refresh_token":"refresh-1",
                      "token_type":"bearer","expires_in":900}}
                    """.trimIndent(),
                )
                else -> respondJson("{}", HttpStatusCode.NotFound)
            }
        }
        val savedLogins = mutableListOf<List<String>>()
        val savedPreferences = mutableListOf<Pair<String?, Boolean?>>()
        var signedIn = 0
        val viewModel = viewModel(
            engine = engine,
            saveLogin = { baseUrl, email, access, refresh, currency ->
                savedLogins += listOf(baseUrl, email, access, refresh, currency)
            },
            savePreferences = { language, onboarding ->
                savedPreferences += language to onboarding
            },
            onSignedIn = { signedIn += 1 },
        )
        viewModel.onBaseUrlChange("https://fin.example.com/")
        viewModel.onEmailChange("user@example.com")
        viewModel.onPasswordChange("secret-123")

        viewModel.submit()

        awaitState(viewModel) { signedIn == 1 && !it.submitting }
        assertEquals(
            listOf(listOf("https://fin.example.com", "user@example.com", "access-1", "refresh-1", "EUR")),
            savedLogins,
        )
        assertEquals(listOf<Pair<String?, Boolean?>>("es" to true), savedPreferences)
        assertTrue(viewModel.state.value.password.isEmpty())
        val login = requests.single { it.path == "/v1/auth/login" }
        assertEquals("POST", login.method)
        assertEquals("fin.example.com", login.host)
    }

    // --- helpers ------------------------------------------------------------

    private suspend fun TestScope.reachResetStep(
        viewModel: LoginViewModel,
        email: String = "user@example.com",
    ) {
        advanceUntilIdle()
        viewModel.startPasswordReset()
        viewModel.onEmailChange(email)
        viewModel.requestPasswordReset()
        awaitState(viewModel) { !it.submitting && it.passwordResetStep == PasswordResetStep.RESET }
    }

    private fun viewModel(
        engine: MockEngine,
        baseUrl: String = "https://fin.example.com/",
        cleartextAllowed: Boolean = true,
        onClearTokens: () -> Unit = {},
        onPasswordReset: () -> Unit = {},
        onSignedIn: () -> Unit = {},
        saveLogin: (String, String, String, String, String) -> Unit = { _, _, _, _, _ -> },
        savePreferences: (String?, Boolean?) -> Unit = { _, _ -> },
    ): LoginViewModel = LoginViewModel(
        api = FinApiClient(FakeTokens(), engine),
        baseUrlProvider = { baseUrl },
        saveLogin = saveLogin,
        savePreferences = savePreferences,
        clearServerTokens = onClearTokens,
        onSignedIn = onSignedIn,
        onPasswordReset = onPasswordReset,
        cleartextAllowed = cleartextAllowed,
    )

    private fun TestScope.awaitState(
        viewModel: LoginViewModel,
        predicate: (LoginUiState) -> Boolean,
    ): LoginUiState {
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            advanceUntilIdle()
            val current = viewModel.state.value
            if (predicate(current)) return current
            Thread.sleep(10)
        }
        fail("Timed out waiting for LoginUiState; last value: ${viewModel.state.value}")
        error("unreachable")
    }

    private fun MockRequestHandleScope.respondJson(
        content: String,
        status: HttpStatusCode = HttpStatusCode.OK,
    ) = respond(
        content = content,
        status = status,
        headers = headersOf(HttpHeaders.ContentType, "application/json"),
    )

    private data class CapturedRequest(
        val path: String,
        val method: String,
        val host: String,
        val body: String,
        val authorization: String?,
    )

    private fun HttpRequestData.capture(): CapturedRequest = CapturedRequest(
        path = url.encodedPath,
        method = method.value,
        host = url.host,
        body = (body as? TextContent)?.text.orEmpty(),
        authorization = headers[HttpHeaders.Authorization],
    )

    private class FakeTokens : TokenSource {
        override fun baseUrl(): String = "https://fin.example.com"
        override fun accessToken(): String? = null
        override fun refreshToken(): String? = null
        override fun saveTokens(accessToken: String, refreshToken: String) = Unit
    }
}
