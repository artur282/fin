package com.artur282.fin.ui.features

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.FrameworkApplyResultDto
import com.artur282.fin.data.api.FrameworkDocumentDto
import com.artur282.fin.data.api.PlanningApi
import com.artur282.fin.ui.describeFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class FrameworkUiState(
    val filename: String = "framework.md",
    val content: String = "",
    val loading: Boolean = false,
    val applying: Boolean = false,
    val document: FrameworkDocumentDto? = null,
    val applyResult: FrameworkApplyResultDto? = null,
    val error: String? = null,
    val notice: String? = null,
)

class FrameworkViewModel(
    private val api: PlanningApi,
    private val onExpired: () -> Unit,
) : ViewModel() {

    private val _state = MutableStateFlow(FrameworkUiState())
    val state: StateFlow<FrameworkUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            try {
                val latest = api.latestFramework()
                if (latest != null) {
                    _state.update { it.copy(document = latest, filename = latest.filename) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // No previous framework document is fine.
            }
        }
    }

    fun onFilenameChange(value: String) = _state.update {
        it.copy(filename = value, error = null, notice = null)
    }

    fun onContentChange(value: String) = _state.update {
        it.copy(content = value, error = null, notice = null)
    }

    fun parse() {
        val current = _state.value
        if (current.loading) return
        if (current.content.isBlank()) {
            _state.update { it.copy(error = "Choose a .md or .txt file first", notice = null) }
            return
        }
        val filename = current.filename.trim().ifEmpty { "framework.md" }
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, notice = null, applyResult = null) }
            try {
                val document = api.parseFramework(filename, current.content)
                _state.update {
                    it.copy(
                        loading = false,
                        document = document,
                        filename = document.filename,
                        notice = "Framework parsed; review the summary before applying",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is ApiException && e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(loading = false, error = describeFailure(e).message) }
            }
        }
    }

    fun apply() {
        val document = _state.value.document ?: return
        if (_state.value.applying) return
        if (document.status == "applied") {
            _state.update { it.copy(error = "This framework document was already applied") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(applying = true, error = null, notice = null) }
            try {
                val result = api.applyFramework(document.id)
                _state.update {
                    it.copy(
                        applying = false,
                        applyResult = result,
                        document = it.document?.copy(status = result.status),
                        notice = "Framework applied to the ledger",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is ApiException && e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(applying = false, error = describeFailure(e).message) }
            }
        }
    }

    companion object {
        fun factory(api: PlanningApi, onExpired: () -> Unit): ViewModelProvider.Factory =
            viewModelFactory { initializer { FrameworkViewModel(api, onExpired) } }
    }
}
