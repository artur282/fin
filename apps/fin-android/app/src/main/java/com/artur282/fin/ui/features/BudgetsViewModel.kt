package com.artur282.fin.ui.features

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.BudgetCreateRequest
import com.artur282.fin.data.api.BudgetDto
import com.artur282.fin.data.api.BudgetStatusDto
import com.artur282.fin.data.api.BudgetSuggestionDto
import com.artur282.fin.data.api.BudgetUpdateRequest
import com.artur282.fin.data.api.CategoryDto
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

data class BudgetsUiState(
    val loading: Boolean = true,
    val baseCurrency: String = "EUR",
    val budgets: List<BudgetDto> = emptyList(),
    val statuses: List<BudgetStatusDto> = emptyList(),
    val suggestions: List<BudgetSuggestionDto> = emptyList(),
    val categories: List<CategoryDto> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
    val requestId: String? = null,
    val notice: String? = null,
    val validationError: String? = null,
)

private data class BudgetsData(
    val budgets: List<BudgetDto>,
    val statuses: List<BudgetStatusDto>,
    val suggestions: List<BudgetSuggestionDto>,
    val categories: List<CategoryDto>,
)

private data class BudgetsRefresh(
    val budgets: List<BudgetDto>,
    val statuses: List<BudgetStatusDto>,
    val suggestions: List<BudgetSuggestionDto>,
)

data class BudgetInput(
    val id: String? = null,
    val categoryId: String? = null,
    val period: String = "month",
    val amountMinor: Long,
    val currency: String,
    val rollover: Boolean = false,
)

class BudgetsViewModel(
    private val api: FeatureApi,
    private val baseCurrency: () -> String,
    private val onExpired: () -> Unit = {},
) : ViewModel() {

    private val _state = MutableStateFlow(BudgetsUiState(baseCurrency = baseCurrency()))
    val state: StateFlow<BudgetsUiState> = _state.asStateFlow()

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, requestId = null) }
            try {
                val data = coroutineScope {
                    val b = async { api.budgets() }
                    val s = async { api.budgetStatus(null) }
                    val g = async { api.budgetSuggestions() }
                    val c = async { api.categories() }
                    BudgetsData(b.await(), s.await(), g.await(), c.await())
                }
                _state.update {
                    it.copy(
                        loading = false,
                        budgets = data.budgets,
                        statuses = data.statuses,
                        suggestions = data.suggestions,
                        categories = data.categories,
                    )
                }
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

    fun saveBudget(input: BudgetInput) {
        val currency = normalizeCurrency(input.currency)
        val validation = when {
            input.amountMinor <= 0L -> "Amount must be greater than zero"
            !FEATURE_CURRENCY.matches(currency) -> FEATURE_CURRENCY_ERROR
            else -> null
        }
        if (validation != null) {
            _state.update { it.copy(validationError = validation) }
            return
        }
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, validationError = null, error = null, requestId = null) }
            try {
                if (input.id == null) {
                    api.createBudget(
                        BudgetCreateRequest(
                            categoryId = input.categoryId,
                            period = input.period,
                            amountMinor = input.amountMinor,
                            currency = currency,
                            rollover = input.rollover,
                        ),
                    )
                } else {
                    api.updateBudget(
                        input.id,
                        BudgetUpdateRequest(
                            categoryId = input.categoryId,
                            period = input.period,
                            amountMinor = input.amountMinor,
                            currency = currency,
                            rollover = input.rollover,
                        ),
                    )
                }
                _state.update {
                    it.copy(
                        busy = false,
                        notice = if (input.id == null) "Budget created" else "Budget updated",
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

    fun useSuggestion(suggestion: BudgetSuggestionDto) {
        if (suggestion.existingBudgetId != null) return
        saveBudget(
            BudgetInput(
                categoryId = suggestion.categoryId,
                period = "month",
                amountMinor = suggestion.suggestedAmountMinor,
                currency = suggestion.currency,
            ),
        )
    }

    fun deleteBudget(id: String) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, requestId = null) }
            try {
                api.deleteBudget(id)
                _state.update { it.copy(busy = false, notice = "Budget deleted") }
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
            val data = coroutineScope {
                val b = async { api.budgets() }
                val s = async { api.budgetStatus(null) }
                val g = async { api.budgetSuggestions() }
                BudgetsRefresh(b.await(), s.await(), g.await())
            }
            _state.update {
                it.copy(budgets = data.budgets, statuses = data.statuses, suggestions = data.suggestions)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The action already succeeded; keep the previous lists on refresh failure.
        }
    }

    fun clearNotice() = _state.update { it.copy(notice = null, error = null) }

    companion object {
        fun factory(
            api: FeatureApi,
            baseCurrency: () -> String,
            onExpired: () -> Unit = {},
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { BudgetsViewModel(api, baseCurrency, onExpired) }
        }
    }
}
