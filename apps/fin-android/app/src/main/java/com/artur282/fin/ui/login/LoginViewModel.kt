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
import com.artur282.fin.ui.describeFailure
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
)

class LoginViewModel(
    private val api: FinApiClient,
    private val tokenStore: TokenStore,
    private val session: SessionRepository,
    private val onSignedIn: () -> Unit = {},
    private val cleartextAllowed: Boolean = BuildConfig.DEBUG,
) : ViewModel() {

    private val _state = MutableStateFlow(LoginUiState(baseUrl = tokenStore.baseUrl()))
    val state: StateFlow<LoginUiState> = _state.asStateFlow()

    init {
        refreshRegistrationStatus(tokenStore.baseUrl())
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
        val baseUrl = BaseUrl.normalize(current.baseUrl, cleartextAllowed)
        if (baseUrl == null) {
            val message = if (cleartextAllowed) {
                "The API URL must start with http:// or https://"
            } else {
                "The API URL must start with https://"
            }
            _state.update { it.copy(error = message) }
            return
        }
        viewModelScope.launch {
            _state.update {
                it.copy(checkingRegistration = true, error = null, requestId = null)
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
            it.copy(registerMode = false, password = "", error = null, requestId = null)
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

    fun submit() {
        val current = _state.value
        if (current.submitting) return

        val baseUrl = BaseUrl.normalize(current.baseUrl, cleartextAllowed)
        if (baseUrl == null) {
            val message = if (cleartextAllowed) {
                "The API URL must start with http:// or https://"
            } else {
                "The API URL must start with https://"
            }
            _state.update { it.copy(error = message) }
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
                tokenStore.saveLogin(
                    baseUrl = baseUrl,
                    email = auth.user.email,
                    accessToken = auth.tokens.accessToken,
                    refreshToken = auth.tokens.refreshToken,
                    baseCurrency = auth.user.baseCurrency,
                )
                tokenStore.savePreferences(
                    preferredLanguage = auth.user.preferredLanguage,
                    onboardingCompleted = auth.user.onboardingCompleted,
                )
                _state.update { it.copy(submitting = false, password = "") }
                session.onSignedIn()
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

    companion object {
        fun factory(
            api: FinApiClient,
            tokenStore: TokenStore,
            session: SessionRepository,
            onSignedIn: () -> Unit = {},
            cleartextAllowed: Boolean = BuildConfig.DEBUG,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { LoginViewModel(api, tokenStore, session, onSignedIn, cleartextAllowed) }
        }
    }
}
