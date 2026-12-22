package com.artur282.fin.ui.features

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.api.AllocationDto
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.PlanningApi
import com.artur282.fin.data.api.PlannedEventDto
import com.artur282.fin.data.api.ProjectionDto
import com.artur282.fin.data.api.RunwayDto
import com.artur282.fin.ui.describeFailure
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PlanUiState(
    val loading: Boolean = false,
    val allocation: AllocationDto? = null,
    val runway: RunwayDto? = null,
    val projection: ProjectionDto? = null,
    val events: List<PlannedEventDto> = emptyList(),
    val projectionTo: String = LocalDate.now().plusMonths(1).toString(),
    val scenario: String = "base",
    val projectionLoading: Boolean = false,
    val error: String? = null,
)

class PlanViewModel(
    private val api: PlanningApi,
    private val baseCurrency: () -> String,
    private val onExpired: () -> Unit,
) : ViewModel() {

    private val _state = MutableStateFlow(PlanUiState())
    val state: StateFlow<PlanUiState> = _state.asStateFlow()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val month = YearMonth.now().toString()
                val currency = baseCurrency()
                val allocation = api.allocation(month, currency)
                val runway = api.runway(currency)
                val events = api.plannedEvents()
                val projection = api.planningProjection(_state.value.projectionTo, _state.value.scenario)
                _state.update {
                    it.copy(
                        loading = false,
                        allocation = allocation,
                        runway = runway,
                        events = events,
                        projection = projection,
                        error = null,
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

    fun onProjectionToChange(value: String) = _state.update { it.copy(projectionTo = value) }

    fun onScenarioChange(value: String) = _state.update { it.copy(scenario = value) }

    fun loadProjection() {
        viewModelScope.launch {
            _state.update { it.copy(projectionLoading = true, error = null) }
            try {
                val projection = api.planningProjection(_state.value.projectionTo.trim(), _state.value.scenario.trim().ifEmpty { "base" })
                _state.update { it.copy(projectionLoading = false, projection = projection) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is ApiException && e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(projectionLoading = false, error = describeFailure(e).message) }
            }
        }
    }

    companion object {
        fun factory(
            api: PlanningApi,
            baseCurrency: () -> String,
            onExpired: () -> Unit,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { PlanViewModel(api, baseCurrency, onExpired) }
        }
    }
}
