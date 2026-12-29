package com.artur282.fin.ui.features

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.api.AIProviderCreateRequest
import com.artur282.fin.data.api.AIProviderDto
import com.artur282.fin.data.api.AIStatusDto
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.FeatureApi
import com.artur282.fin.ui.describeFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AiProvidersUiState(
    val loading: Boolean = true,
    val status: AIStatusDto? = null,
    val providers: List<AIProviderDto> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
    val requestId: String? = null,
    val notice: String? = null,
    val validationError: String? = null,
    val testResults: Map<String, String> = emptyMap(),
)

class AiProvidersViewModel(
    private val api: FeatureApi,
    private val onExpired: () -> Unit = {},
) : ViewModel() {

    private val _state = MutableStateFlow(AiProvidersUiState())
    val state: StateFlow<AiProvidersUiState> = _state.asStateFlow()

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, requestId = null) }
            try {
                val (status, providers) = coroutineScope {
                    val s = async { api.aiStatus() }
                    val p = async { api.aiProviders() }
                    s.await() to p.await()
                }
                _state.update { it.copy(loading = false, status = status, providers = providers) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(loading = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(loading = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    fun clearValidationError() = _state.update { it.copy(validationError = null) }

    fun addProvider(
        provider: String,
        model: String,
        apiKey: String,
        baseUrl: String,
        enabled: Boolean,
    ) {
        if (model.trim().isEmpty()) {
            _state.update { it.copy(validationError = "Model is required") }
            return
        }
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, validationError = null, error = null, requestId = null) }
            try {
                api.createAiProvider(
                    AIProviderCreateRequest(
                        provider = provider,
                        model = model.trim(),
                        apiKey = apiKey.takeIf { it.isNotBlank() },
                        baseUrl = baseUrl.trim().takeIf { it.isNotEmpty() },
                        enabled = enabled,
                    ),
                )
                _state.update { it.copy(busy = false, notice = "Provider added") }
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(busy = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(busy = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    fun testProvider(id: String) {
        viewModelScope.launch {
            _state.update { it.copy(error = null, requestId = null) }
            try {
                val result = api.testAiProvider(id)
                val text = if (result.ok) "OK · ${result.message}" else "Failed · ${result.message}"
                _state.update { it.copy(testResults = it.testResults + (id to text)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    fun deleteProvider(id: String) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, requestId = null) }
            try {
                api.deleteAiProvider(id)
                _state.update {
                    it.copy(
                        busy = false,
                        notice = "Provider removed",
                        testResults = it.testResults - id,
                    )
                }
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(busy = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(busy = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    private suspend fun refresh() {
        try {
            val (status, providers) = coroutineScope {
                val s = async { api.aiStatus() }
                val p = async { api.aiProviders() }
                s.await() to p.await()
            }
            _state.update { it.copy(status = status, providers = providers) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep the previous lists if the refresh fails.
        }
    }

    fun clearNotice() = _state.update { it.copy(notice = null, error = null) }

    companion object {
        fun factory(api: FeatureApi, onExpired: () -> Unit = {}): ViewModelProvider.Factory =
            viewModelFactory { initializer { AiProvidersViewModel(api, onExpired) } }
    }
}
