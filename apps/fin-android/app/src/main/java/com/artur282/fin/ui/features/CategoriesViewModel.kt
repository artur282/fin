package com.artur282.fin.ui.features

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.CategoryCreateRequest
import com.artur282.fin.data.api.CategoryDto
import com.artur282.fin.data.api.FeatureApi
import com.artur282.fin.ui.describeFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CategoryFormState(
    val id: String? = null,
    val name: String = "",
    val kind: String = "expense",
    val bucket: String? = null,
    val saving: Boolean = false,
)

data class CategoriesUiState(
    val loading: Boolean = true,
    val categories: List<CategoryDto> = emptyList(),
    val form: CategoryFormState? = null,
    val deleteCandidate: CategoryDto? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val requestId: String? = null,
    val validationError: String? = null,
    val notice: String? = null,
)

/** Server-mode category management parity with the web Categories page (#87). */
class CategoriesViewModel(
    private val api: FeatureApi,
    private val onExpired: () -> Unit = {},
) : ViewModel() {

    private val _state = MutableStateFlow(CategoriesUiState())
    val state: StateFlow<CategoriesUiState> = _state.asStateFlow()

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, requestId = null) }
            try {
                val categories = api.categories()
                _state.update { it.copy(loading = false, categories = categories) }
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

    fun openCreate() = _state.update {
        it.copy(form = CategoryFormState(), validationError = null, notice = null)
    }

    fun openEdit(category: CategoryDto) = _state.update {
        it.copy(
            form = CategoryFormState(
                id = category.id,
                name = category.name,
                kind = category.kind,
                bucket = category.bucket,
            ),
            validationError = null,
            notice = null,
        )
    }

    fun dismissForm() = _state.update { it.copy(form = null, validationError = null) }

    fun onNameChange(value: String) = updateForm { it.copy(name = value) }

    fun onKindChange(value: String) = updateForm { it.copy(kind = value) }

    fun onBucketChange(value: String?) = updateForm { it.copy(bucket = value) }

    fun save() {
        val form = _state.value.form ?: return
        val name = form.name.trim()
        if (name.isEmpty()) {
            _state.update { it.copy(validationError = "Category name is required") }
            return
        }
        if (_state.value.busy || form.saving) return
        updateForm { it.copy(saving = true) }
        viewModelScope.launch {
            _state.update { it.copy(busy = true, validationError = null, error = null, requestId = null) }
            try {
                if (form.id == null) {
                    api.createCategory(
                        CategoryCreateRequest(name = name, kind = form.kind, bucket = form.bucket),
                    )
                } else {
                    api.updateCategory(form.id, name, form.kind, form.bucket)
                }
                _state.update {
                    it.copy(
                        busy = false,
                        form = null,
                        notice = if (form.id == null) "Category added" else "Category updated",
                    )
                }
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                updateForm { it.copy(saving = false) }
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(busy = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                updateForm { it.copy(saving = false) }
                val failure = describeFailure(e)
                _state.update { it.copy(busy = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    fun requestDelete(category: CategoryDto) = _state.update {
        it.copy(deleteCandidate = category, validationError = null)
    }

    fun dismissDelete() = _state.update { it.copy(deleteCandidate = null) }

    fun confirmDelete() {
        val candidate = _state.value.deleteCandidate ?: return
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, requestId = null, validationError = null) }
            try {
                api.deleteCategory(candidate.id)
                _state.update {
                    it.copy(
                        busy = false,
                        deleteCandidate = null,
                        categories = it.categories.filter { item -> item.id != candidate.id },
                        notice = "Category deleted",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update {
                    it.copy(busy = false, deleteCandidate = null, error = e.message, requestId = e.requestId)
                }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update {
                    it.copy(
                        busy = false,
                        deleteCandidate = null,
                        error = failure.message,
                        requestId = failure.requestId,
                    )
                }
            }
        }
    }

    private fun refresh() {
        viewModelScope.launch {
            try {
                val categories = api.categories()
                _state.update { it.copy(categories = categories) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) onExpired()
                else _state.update { it.copy(error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    private fun updateForm(transform: (CategoryFormState) -> CategoryFormState) = _state.update { state ->
        state.form?.let { state.copy(form = transform(it)) } ?: state
    }

    companion object {
        fun factory(api: FeatureApi, onExpired: () -> Unit = {}): ViewModelProvider.Factory =
            viewModelFactory { initializer { CategoriesViewModel(api, onExpired) } }
    }
}
