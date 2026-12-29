package com.artur282.fin.ui.features

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.FeatureApi
import com.artur282.fin.data.api.ForecastDto
import com.artur282.fin.ui.describeFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ForecastUiState(
    val horizon: Int = 6,
    val currencyInput: String = "",
    val loading: Boolean = false,
    val forecast: ForecastDto? = null,
    val error: String? = null,
    val requestId: String? = null,
    val validationError: String? = null,
)

class ForecastViewModel(
    private val api: FeatureApi,
    private val onExpired: () -> Unit = {},
) : ViewModel() {

    private val _state = MutableStateFlow(ForecastUiState())
    val state: StateFlow<ForecastUiState> = _state.asStateFlow()

    fun onHorizonChange(months: Int) {
        _state.update { it.copy(horizon = months.coerceIn(3, 12)) }
        load()
    }

    fun onCurrencyChange(value: String) = _state.update {
        it.copy(currencyInput = value, validationError = null, error = null, requestId = null)
    }

    fun load() {
        val current = _state.value
        val raw = normalizeCurrency(current.currencyInput)
        if (raw.isNotEmpty() && !FEATURE_CURRENCY.matches(raw)) {
            _state.update { it.copy(validationError = FEATURE_CURRENCY_ERROR, error = null, requestId = null) }
            return
        }
        val currency = raw.ifEmpty { null }
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, requestId = null, validationError = null) }
            try {
                val forecast = api.forecast(current.horizon, currency)
                _state.update { it.copy(loading = false, forecast = forecast) }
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

    companion object {
        fun factory(api: FeatureApi, onExpired: () -> Unit = {}): ViewModelProvider.Factory =
            viewModelFactory { initializer { ForecastViewModel(api, onExpired) } }
    }
}
