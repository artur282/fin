package com.artur282.fin.ui.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.SessionRepository
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.FinApiClient
import com.artur282.fin.data.api.RegistrationStatusDto
import com.artur282.fin.data.auth.TokenStore
import com.artur282.fin.BuildConfig
import com.artur282.fin.domain.BaseUrl
import com.artur282.fin.domain.LocalNetwork
import com.artur282.fin.ui.UiError
import com.artur282.fin.ui.describeFailure
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** S6: steps of the forgot/reset password flow on the login screen. */
enum class PasswordResetStep {
    REQUEST,
    RESET,
}

data class LoginUiState(
    val baseUrl: String,
    val email: String = "",
    val password: String = "",
    val submitting: Boolean = false,
    val registerMode: Boolean = false,
    val checkingRegistration: Boolean = false,
    val registrationStatus: RegistrationStatusDto? = null,
    val defaultCurrency: String = "EUR",
    val error: String? = null,
    val requestId: String? = null,
    /** Confirmation shown on the sign-in screen, e.g. after a password reset. */
    val notice: String? = null,
    /** Null on the sign-in/register form; set while resetting a password. */
    val passwordResetStep: PasswordResetStep? = null,
    val resetToken: String = "",
    val newPassword: String = "",
    /** Generic server message returned by POST /v1/auth/password/forgot. */
    val resetMessage: String? = null,
)

class LoginViewModel internal constructor(
    private val api: FinApiClient,
    private val baseUrlProvider: () -> String,
    private val saveLogin: (
        baseUrl: String,
        email: String,
        accessToken: String,
        refreshToken: String,
        baseCurrency: String,
    ) -> Unit,
    private val savePreferences: (preferredLanguage: String?, onboardingCompleted: Boolean?) -> Unit,
    private val clearServerTokens: () -> Unit,
    private val onSignedIn: () -> Unit,
    private val onPasswordReset: () -> Unit,
    private val cleartextAllowed: Boolean,
) : ViewModel() {

    constructor(
        api: FinApiClient,
        tokenStore: TokenStore,
        session: SessionRepository,
        onSignedIn: () -> Unit = {},
        cleartextAllowed: Boolean = BuildConfig.DEBUG,
        onPasswordReset: () -> Unit = {},
    ) : this(
        api = api,
        baseUrlProvider = tokenStore::baseUrl,
        saveLogin = tokenStore::saveLogin,
        savePreferences = { preferredLanguage, onboardingCompleted ->
            tokenStore.savePreferences(
                preferredLanguage = preferredLanguage,
                onboardingCompleted = onboardingCompleted,
            )
        },
        clearServerTokens = tokenStore::clear,
        onSignedIn = {
            session.onSignedIn()
            onSignedIn()
        },
        onPasswordReset = onPasswordReset,
        cleartextAllowed = cleartextAllowed,
    )

    private val _state = MutableStateFlow(LoginUiState(baseUrl = baseUrlProvider()))
    val state: StateFlow<LoginUiState> = _state.asStateFlow()

    init {
        refreshRegistrationStatus(baseUrlProvider())
    }

    fun onBaseUrlChange(value: String) {
        _state.update {
            it.copy(
                baseUrl = value,
                registerMode = false,
                registrationStatus = null,
                error = null,
                requestId = null,
            )
        }
    }

    fun onDefaultCurrencyChange(value: String) {
        _state.update {
            it.copy(defaultCurrency = value.uppercase(Locale.ROOT), error = null, requestId = null)
        }
    }

    fun refreshRegistrationStatus(rawBaseUrl: String = _state.value.baseUrl) {
        val baseUrl = BaseUrl.normalize(rawBaseUrl, cleartextAllowed) ?: return
        viewModelScope.launch {
            _state.update { it.copy(checkingRegistration = true) }
            try {
                val status = api.registrationStatus(baseUrl)
                _state.update { it.copy(checkingRegistration = false, registrationStatus = status) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(checkingRegistration = false) }
            }
        }
    }

    /** Checks the server's public status before offering the one-time owner form. */
    fun prepareRegister() {
        val current = _state.value
        if (current.submitting || current.checkingRegistration) return
        if (current.passwordResetStep != null) return
        val baseUrl = BaseUrl.normalize(current.baseUrl, cleartextAllowed)
        if (baseUrl == null) {
            _state.update { it.copy(error = baseUrlError()) }
            return
        }
        viewModelScope.launch {
            _state.update {
                it.copy(
                    checkingRegistration = true,
                    error = null,
                    requestId = null,
                    notice = null,
                )
            }
            try {
                val status = api.registrationStatus(baseUrl)
                if (status.registrationOpen) {
                    _state.update {
                        it.copy(
                            checkingRegistration = false,
                            registrationStatus = status,
                            registerMode = true,
                            password = "",
                        )
                    }
                } else {
                    _state.update {
                        it.copy(
                            checkingRegistration = false,
                            registrationStatus = status,
                            error = "Registration is closed because the owner account already exists.",
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _state.update {
                    it.copy(checkingRegistration = false, error = e.message, requestId = e.requestId)
                }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update {
                    it.copy(checkingRegistration = false, error = failure.message, requestId = failure.requestId)
                }
            }
        }
    }

    fun backToLogin() {
        _state.update {
            it.copy(
                registerMode = false,
                password = "",
                error = null,
                requestId = null,
                passwordResetStep = null,
                resetToken = "",
                newPassword = "",
                resetMessage = null,
            )
        }
    }

    fun onEmailChange(value: String) {
        _state.update { it.copy(email = value, error = null, requestId = null) }
    }

    fun onPasswordChange(value: String) {
        _state.update { it.copy(password = value, error = null, requestId = null) }
    }

    /** The runtime ACCESS_LOCAL_NETWORK prompt was denied. */
    fun onLocalNetworkDenied() {
        _state.update {
            it.copy(error = LocalNetwork.PERMISSION_DENIED_MESSAGE, requestId = null)
        }
    }

    /** Opens the forgot-password flow from the sign-in card. */
    fun startPasswordReset() {
        if (_state.value.submitting) return
        _state.update {
            it.copy(
                registerMode = false,
                passwordResetStep = PasswordResetStep.REQUEST,
                resetToken = "",
                newPassword = "",
                resetMessage = null,
                notice = null,
                error = null,
                requestId = null,
            )
        }
    }

    fun onResetTokenChange(value: String) {
        _state.update { it.copy(resetToken = value, error = null, requestId = null) }
    }

    fun onNewPasswordChange(value: String) {
        _state.update { it.copy(newPassword = value, error = null, requestId = null) }
    }

    /** Email step: POST /v1/auth/password/forgot and show the generic message. */
    fun requestPasswordReset() {
        val current = _state.value
        if (current.submitting) return
        val baseUrl = BaseUrl.normalize(current.baseUrl, cleartextAllowed)
        if (baseUrl == null) {
            _state.update { it.copy(error = baseUrlError()) }
            return
        }
        val email = current.email.trim()
        if (email.isEmpty()) {
            _state.update { it.copy(error = "Email is required") }
            return
        }
        if (!EMAIL_PATTERN.matches(email)) {
            _state.update { it.copy(error = "Enter a valid email address.") }
            return
        }
        _state.update { it.copy(submitting = true, error = null, requestId = null) }
        viewModelScope.launch {
            try {
                val response = api.forgotPassword(baseUrl, email)
                _state.update {
                    it.copy(
                        submitting = false,
                        passwordResetStep = PasswordResetStep.RESET,
                        resetMessage = response.message.ifBlank { GENERIC_RESET_MESSAGE },
                        resetToken = "",
                        newPassword = "",
                        error = null,
                        requestId = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _state.update {
                    it.copy(submitting = false, error = e.message, requestId = e.requestId)
                }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update {
                    it.copy(submitting = false, error = failure.message, requestId = failure.requestId)
                }
            }
        }
    }

    /** Token step: POST /v1/auth/password/reset, then clear tokens and return to sign-in. */
    fun submitPasswordReset() {
        val current = _state.value
        if (current.submitting) return
        if (current.passwordResetStep != PasswordResetStep.RESET) return
        val baseUrl = BaseUrl.normalize(current.baseUrl, cleartextAllowed)
        if (baseUrl == null) {
            _state.update { it.copy(error = baseUrlError()) }
            return
        }
        val token = current.resetToken.trim()
        if (token.isEmpty()) {
            _state.update { it.copy(error = "Reset token is required") }
            return
        }
        val password = current.newPassword
        if (password.length < 8 || password.length > 128) {
            _state.update { it.copy(error = "Password must be between 8 and 128 characters.") }
            return
        }
        _state.update { it.copy(submitting = true, error = null, requestId = null) }
        viewModelScope.launch {
            var failed: UiError? = null
            try {
                api.resetPassword(baseUrl, token, password)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                failed = UiError(e.message, e.requestId)
            } catch (e: Exception) {
                failed = describeFailure(e)
            }
            val failure = failed
            if (failure != null) {
                _state.update {
                    it.copy(submitting = false, error = failure.message, requestId = failure.requestId)
                }
                return@launch
            }
            clearServerTokens()
            onPasswordReset()
            _state.update {
                it.copy(
                    submitting = false,
                    passwordResetStep = null,
                    registerMode = false,
                    password = "",
                    resetToken = "",
                    newPassword = "",
                    resetMessage = null,
                    error = null,
                    requestId = null,
                    notice = "Password updated. Sign in with your new password.",
                )
            }
        }
    }

    fun submit() {
        val current = _state.value
        if (current.submitting) return
        if (current.passwordResetStep != null) return

        val baseUrl = BaseUrl.normalize(current.baseUrl, cleartextAllowed)
        if (baseUrl == null) {
            _state.update { it.copy(error = baseUrlError()) }
            return
        }
        if (current.email.isBlank()) {
            _state.update { it.copy(error = "Email is required") }
            return
        }
        if (current.password.isEmpty()) {
            _state.update { it.copy(error = "Password is required") }
            return
        }
        if (current.registerMode) {
            if (current.password.length < 8) {
                _state.update { it.copy(error = "Password must be at least 8 characters.") }
                return
            }
            if (!Regex("[A-Z0-9]{3,10}").matches(current.defaultCurrency.trim().uppercase(Locale.ROOT))) {
                _state.update { it.copy(error = "Default currency must be a 3-10 character uppercase code.") }
                return
            }
        }

        viewModelScope.launch {
            _state.update { it.copy(submitting = true, error = null, requestId = null) }
            try {
                val auth = if (current.registerMode) {
                    api.register(
                        baseUrl = baseUrl,
                        email = current.email.trim(),
                        password = current.password,
                        baseCurrency = current.defaultCurrency.trim().uppercase(Locale.ROOT),
                    )
                } else {
                    api.login(baseUrl, current.email.trim(), current.password)
                }
                saveLogin(
                    baseUrl,
                    auth.user.email,
                    auth.tokens.accessToken,
                    auth.tokens.refreshToken,
                    auth.user.baseCurrency,
                )
                savePreferences(auth.user.preferredLanguage, auth.user.onboardingCompleted)
                _state.update { it.copy(submitting = false, password = "", notice = null) }
                onSignedIn()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _state.update { it.copy(submitting = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update {
                    it.copy(submitting = false, error = failure.message, requestId = failure.requestId)
                }
            }
        }
    }

    private fun baseUrlError(): String = if (cleartextAllowed) {
        "The API URL must start with http:// or https://"
    } else {
        "The API URL must start with https://"
    }

    companion object {
        private val EMAIL_PATTERN = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
        private const val GENERIC_RESET_MESSAGE =
            "If the email is registered, a password reset email has been sent."

        fun factory(
            api: FinApiClient,
            tokenStore: TokenStore,
            session: SessionRepository,
            onSignedIn: () -> Unit = {},
            cleartextAllowed: Boolean = BuildConfig.DEBUG,
            onPasswordReset: () -> Unit = {},
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                LoginViewModel(
                    api,
                    tokenStore,
                    session,
                    onSignedIn,
                    cleartextAllowed,
                    onPasswordReset,
                )
            }
        }
    }
}
