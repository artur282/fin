package com.artur282.fin.ui.features

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.api.AccountDto
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.FeatureApi
import com.artur282.fin.data.api.ImportCommitDto
import com.artur282.fin.data.api.ImportMappingInferDto
import com.artur282.fin.data.api.ImportMappingInferRequest
import com.artur282.fin.data.api.ImportPreviewDto
import com.artur282.fin.data.api.ImportPreviewPdfRequest
import com.artur282.fin.data.api.ImportPreviewRequest
import com.artur282.fin.ui.describeFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ImportsUiState(
    val loadingAccounts: Boolean = true,
    val accounts: List<AccountDto> = emptyList(),
    val accountId: String? = null,
    val filename: String = "",
    val content: String = "",
    val isPdf: Boolean = false,
    val contentBase64: String? = null,
    val infer: ImportMappingInferDto? = null,
    val preview: ImportPreviewDto? = null,
    val commit: ImportCommitDto? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val requestId: String? = null,
    val notice: String? = null,
    val validationError: String? = null,
)

class ImportsViewModel(
    private val api: FeatureApi,
    private val onExpired: () -> Unit = {},
) : ViewModel() {

    private val _state = MutableStateFlow(ImportsUiState())
    val state: StateFlow<ImportsUiState> = _state.asStateFlow()

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loadingAccounts = true, error = null, requestId = null) }
            try {
                val accounts = api.accounts().filter { it.archivedAt == null }
                _state.update { current ->
                    val selected = current.accountId?.takeIf { id -> accounts.any { it.id == id } }
                        ?: accounts.firstOrNull()?.id
                    current.copy(loadingAccounts = false, accounts = accounts, accountId = selected)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(loadingAccounts = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(loadingAccounts = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    fun setFile(filename: String, content: String) = _state.update {
        it.copy(
            filename = filename,
            content = content,
            isPdf = false,
            contentBase64 = null,
            infer = null,
            preview = null,
            commit = null,
            error = null,
            requestId = null,
            notice = null,
            validationError = null,
        )
    }

    fun setPdfFile(filename: String, contentBase64: String) {
        if (filename.isBlank() || contentBase64.isBlank()) {
            _state.update { it.copy(validationError = "Choose a CSV or PDF file first") }
            return
        }
        _state.update {
            it.copy(
                filename = filename,
                content = "",
                isPdf = true,
                contentBase64 = contentBase64,
                infer = null,
                preview = null,
                commit = null,
                error = null,
                requestId = null,
                notice = null,
                validationError = null,
            )
        }
    }

    fun selectAccount(id: String) = _state.update { it.copy(accountId = id, validationError = null) }

    fun inferMapping() {
        val current = _state.value
        if (
            current.filename.isBlank() ||
            (!current.isPdf && current.content.isBlank()) ||
            (current.isPdf && current.contentBase64.isNullOrBlank())
        ) {
            _state.update { it.copy(validationError = "Choose a CSV or PDF file first") }
            return
        }
        if (current.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, validationError = null, error = null, requestId = null) }
            try {
                val infer = api.inferImportMapping(
                    ImportMappingInferRequest(
                        filename = current.filename,
                        content = if (current.isPdf) null else current.content,
                        contentBase64 = if (current.isPdf) current.contentBase64 else null,
                    ),
                )
                _state.update {
                    it.copy(busy = false, infer = infer, preview = null, commit = null)
                }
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

    fun previewImport() {
        val current = _state.value
        val mapping = current.infer?.mapping
        val accountId = current.accountId
        val validation = when {
            mapping == null -> "Infer the mapping first"
            accountId == null || current.accounts.none { it.id == accountId } -> "Select an account"
            else -> null
        }
        if (validation != null) {
            _state.update { it.copy(validationError = validation) }
            return
        }
        if (current.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, validationError = null, error = null, requestId = null) }
            try {
                val preview = if (current.isPdf) {
                    api.previewImportPdf(
                        ImportPreviewPdfRequest(
                            accountId = accountId!!,
                            filename = current.filename,
                            contentBase64 = current.contentBase64!!,
                            mapping = mapping!!,
                        ),
                    )
                } else {
                    api.previewImport(
                        ImportPreviewRequest(accountId!!, current.filename, current.content, mapping!!),
                    )
                }
                _state.update { it.copy(busy = false, preview = preview, commit = null) }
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

    fun commitImport() {
        val current = _state.value
        val preview = current.preview
        if (preview == null) {
            _state.update { it.copy(validationError = "Preview the import first") }
            return
        }
        if (current.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, validationError = null, error = null, requestId = null) }
            try {
                val commit = api.commitImport(preview.importId)
                _state.update {
                    it.copy(
                        busy = false,
                        commit = commit,
                        notice = "Import committed: ${commit.created} created, ${commit.skipped} skipped",
                    )
                }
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

    companion object {
        fun factory(api: FeatureApi, onExpired: () -> Unit = {}): ViewModelProvider.Factory =
            viewModelFactory { initializer { ImportsViewModel(api, onExpired) } }
    }
}
