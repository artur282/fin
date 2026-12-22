package com.artur282.fin.ui.connect

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.local.ConnectOutcome
import com.artur282.fin.data.local.ConnectRepository
import com.artur282.fin.BuildConfig
import com.artur282.fin.domain.BaseUrl
import com.artur282.fin.domain.LocalNetwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ConnectUiState(
    val baseUrl: String,
    val email: String = "",
    val password: String = "",
    val submitting: Boolean = false,
    val error: String? = null,
    val requestId: String? = null,
    /** The server account has data: show Use server data or Cancel. */
    val serverHasData: Boolean = false,
)

/** S10: connect the local profile to a server from Settings. */
class ConnectViewModel(
    private val repository: ConnectRepository,
    defaultBaseUrl: String,
    private val cleartextAllowed: Boolean = BuildConfig.DEBUG,
) : ViewModel() {

    private val _state = MutableStateFlow(ConnectUiState(baseUrl = defaultBaseUrl))
    val state: StateFlow<ConnectUiState> = _state.asStateFlow()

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
                handle(repository.connect(baseUrl, current.email.trim(), current.password))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(submitting = false, error = e.message ?: "The connection failed")
                }
            }
        }
    }

    /** Explicit destructive confirmation from the server-has-data dialog. */
    fun useServerData() {
        if (_state.value.submitting) return
        viewModelScope.launch {
            _state.update {
                it.copy(submitting = true, serverHasData = false, error = null, requestId = null)
            }
            try {
                handle(repository.useServerData())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(submitting = false, error = e.message ?: "The connection failed")
                }
            }
        }
    }

    fun cancelServerData() {
        repository.cancel()
        _state.update { it.copy(serverHasData = false) }
    }

    private fun handle(outcome: ConnectOutcome) {
        when (outcome) {
            ConnectOutcome.Connected -> _state.update {
                // The session flips to server mode and this screen leaves.
                it.copy(submitting = false, password = "", serverHasData = false)
            }
            ConnectOutcome.ServerHasData -> _state.update {
                it.copy(submitting = false, serverHasData = true)
            }
            // The server refused an upload: the local profile and rows stay.
            is ConnectOutcome.Conflicted -> _state.update {
                it.copy(submitting = false, serverHasData = false, error = outcome.message)
            }
            is ConnectOutcome.Failed -> _state.update {
                it.copy(
                    submitting = false,
                    error = outcome.message,
                    requestId = outcome.requestId,
                )
            }
        }
    }

    companion object {
        fun factory(
            repository: ConnectRepository,
            defaultBaseUrl: String,
            cleartextAllowed: Boolean = BuildConfig.DEBUG,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { ConnectViewModel(repository, defaultBaseUrl, cleartextAllowed) }
        }
    }
}