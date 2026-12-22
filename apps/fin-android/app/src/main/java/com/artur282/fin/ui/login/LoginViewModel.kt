package com.artur282.fin.ui.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.SessionRepository
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.FinApiClient
import com.artur282.fin.data.auth.TokenStore
import com.artur282.fin.BuildConfig
import com.artur282.fin.domain.BaseUrl
import com.artur282.fin.domain.LocalNetwork
import com.artur282.fin.ui.describeFailure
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

    fun onBaseUrlChange(value: String) {
        _state.update { it.copy(baseUrl = value, error = null, requestId = null) }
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

        viewModelScope.launch {
            _state.update { it.copy(submitting = true, error = null, requestId = null) }
            try {
                val auth = api.login(baseUrl, current.email.trim(), current.password)
                tokenStore.saveLogin(
                    baseUrl = baseUrl,
                    email = auth.user.email,
                    accessToken = auth.tokens.accessToken,
                    refreshToken = auth.tokens.refreshToken,
                    baseCurrency = auth.user.baseCurrency,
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
