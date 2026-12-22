package com.artur282.fin.ui.features

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.api.AccountDto
import com.artur282.fin.data.api.AllocationDto
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.InvestmentDto
import com.artur282.fin.data.api.InvestmentListDto
import com.artur282.fin.data.api.PlanVsRealDto
import com.artur282.fin.data.api.PlannedEventCreateRequestDto
import com.artur282.fin.data.api.PlannedEventDto
import com.artur282.fin.data.api.PlanningApi
import com.artur282.fin.data.api.PlanningSettingsDto
import com.artur282.fin.data.api.PlanningSettingsUpdateDto
import com.artur282.fin.data.api.ProjectionDto
import com.artur282.fin.data.api.ReminderCreateRequestDto
import com.artur282.fin.data.api.ReminderDto
import com.artur282.fin.data.api.InvestmentCreateRequestDto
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
    val settings: PlanningSettingsDto? = null,
    val accounts: List<AccountDto> = emptyList(),
    val reminders: List<ReminderDto> = emptyList(),
    val investments: InvestmentListDto? = null,
    val planFrom: String = YearMonth.now().toString(),
    val planTo: String = YearMonth.now().toString(),
    val planVsReal: PlanVsRealDto? = null,
    val planVsRealLoading: Boolean = false,
    val projectionTo: String = LocalDate.now().plusMonths(1).toString(),
    val scenario: String = "base",
    val projectionLoading: Boolean = false,
    val actionBusy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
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
                val current = _state.value
                val allocation = api.allocation(month, currency)
                val runway = api.runway(currency)
                val events = api.plannedEvents()
                val settings = api.planningSettings()
                val accounts = api.accounts()
                val reminders = api.reminders()
                val investments = api.investments()
                val planVsReal = api.planVsReal(current.planFrom.trim(), current.planTo.trim(), currency)
                val projection = api.planningProjection(current.projectionTo, current.scenario)
                _state.update {
                    it.copy(
                        loading = false,
                        allocation = allocation,
                        runway = runway,
                        events = events,
                        settings = settings,
                        accounts = accounts,
                        reminders = reminders,
                        investments = investments,
                        planVsReal = planVsReal,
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

    fun clearMessage() = _state.update { it.copy(error = null, notice = null) }

    fun onProjectionToChange(value: String) = _state.update { it.copy(projectionTo = value) }

    fun onScenarioChange(value: String) = _state.update { it.copy(scenario = value) }

    fun onPlanFromChange(value: String) = _state.update { it.copy(planFrom = value) }

    fun onPlanToChange(value: String) = _state.update { it.copy(planTo = value) }

    fun loadProjection() {
        viewModelScope.launch {
            _state.update { it.copy(projectionLoading = true, error = null) }
            try {
                val projection = api.planningProjection(
                    _state.value.projectionTo.trim(),
                    _state.value.scenario.trim().ifEmpty { "base" },
                )
                _state.update { it.copy(projectionLoading = false, projection = projection) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e) { it.copy(projectionLoading = false) }
            }
        }
    }

    fun loadPlanVsReal() {
        val current = _state.value
        val from = current.planFrom.trim()
        val to = current.planTo.trim()
        val monthPattern = Regex("\\d{4}-(0[1-9]|1[0-2])")
        if (!monthPattern.matches(from) || !monthPattern.matches(to)) {
            _state.update { it.copy(error = "Months must use YYYY-MM", notice = null) }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(planVsRealLoading = true, error = null) }
            try {
                val result = api.planVsReal(from, to, baseCurrency())
                _state.update { it.copy(planVsRealLoading = false, planVsReal = result) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e) { it.copy(planVsRealLoading = false) }
            }
        }
    }

    fun saveSettings(needsRaw: String, wantsRaw: String, savingsRaw: String, incomeRaw: String) {
        val needs = needsRaw.trim().toIntOrNull()
        val wants = wantsRaw.trim().toIntOrNull()
        val savings = savingsRaw.trim().toIntOrNull()
        if (needs == null || wants == null || savings == null) {
            _state.update { it.copy(error = "Percentages must be whole numbers", notice = null) }
            return
        }
        if (needs < 0 || wants < 0 || savings < 0 || needs + wants + savings != 100) {
            _state.update { it.copy(error = "Needs, wants and savings must add up to 100", notice = null) }
            return
        }
        val income = incomeRaw.trim().ifEmpty { null }?.let { it.toLongOrNull() ?: -1L }
        if (income != null && income < 0) {
            _state.update { it.copy(error = "Expected income must be a whole number of minor units", notice = null) }
            return
        }
        launchAction("Settings saved") {
            api.updatePlanningSettings(PlanningSettingsUpdateDto(needs, wants, savings, income))
            load()
        }
    }

    fun saveEvent(
        name: String,
        date: String,
        direction: String,
        amountRaw: String,
        currencyRaw: String,
        scenario: String,
        recurrence: String,
        includeInProjection: Boolean,
        accountId: String?,
    ) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            _state.update { it.copy(error = "Name is required", notice = null) }
            return
        }
        val parsedDate = runCatching { LocalDate.parse(date.trim()) }.getOrNull()
        if (parsedDate == null) {
            _state.update { it.copy(error = "Date must be YYYY-MM-DD", notice = null) }
            return
        }
        val amount = amountRaw.trim().toLongOrNull()
        if (amount == null || amount <= 0) {
            _state.update { it.copy(error = "Amount must be a positive whole number of minor units", notice = null) }
            return
        }
        val currency = currencyRaw.trim().uppercase()
        if (!FEATURE_CURRENCY.matches(currency)) {
            _state.update { it.copy(error = FEATURE_CURRENCY_ERROR, notice = null) }
            return
        }
        launchAction("Planned event created") {
            api.createPlannedEvent(
                PlannedEventCreateRequestDto(
                    name = cleanName,
                    date = parsedDate.toString(),
                    direction = direction,
                    amountMinor = amount,
                    currency = currency,
                    scenario = scenario.trim().ifEmpty { "base" },
                    recurrence = recurrence,
                    includeInProjection = includeInProjection,
                    accountId = accountId,
                ),
            )
            load()
        }
    }

    fun deleteEvent(id: String) {
        launchAction("Planned event deleted") {
            api.deletePlannedEvent(id)
            load()
        }
    }

    fun settleEvent(id: String) {
        launchAction("Planned event settled") {
            api.settlePlannedEvent(id)
            load()
        }
    }

    fun postEvent(id: String) {
        launchAction("Planned event posted") {
            api.postPlannedEvent(id)
            load()
        }
    }

    fun addReminder(title: String, dueDate: String, cadence: String) {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) {
            _state.update { it.copy(error = "Reminder title is required", notice = null) }
            return
        }
        if (runCatching { LocalDate.parse(dueDate.trim()) }.getOrNull() == null) {
            _state.update { it.copy(error = "Reminder date must be YYYY-MM-DD", notice = null) }
            return
        }
        launchAction("Reminder created") {
            api.createReminder(ReminderCreateRequestDto(cleanTitle, dueDate.trim(), cadence))
            load()
        }
    }

    fun completeReminder(id: String) {
        launchAction("Reminder completed") {
            api.completeReminder(id)
            load()
        }
    }

    fun deleteReminder(id: String) {
        launchAction("Reminder deleted") {
            api.deleteReminder(id)
            load()
        }
    }

    fun addInvestment(
        name: String,
        assetClass: String,
        investedRaw: String,
        currentRaw: String,
        currencyRaw: String,
        symbol: String,
    ) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            _state.update { it.copy(error = "Investment name is required", notice = null) }
            return
        }
        val invested = investedRaw.trim().toLongOrNull()
        val current = currentRaw.trim().toLongOrNull()
        if (invested == null || current == null || invested < 0 || current < 0) {
            _state.update { it.copy(error = "Invested and current value must be whole minor units", notice = null) }
            return
        }
        val currency = currencyRaw.trim().uppercase()
        if (!FEATURE_CURRENCY.matches(currency)) {
            _state.update { it.copy(error = FEATURE_CURRENCY_ERROR, notice = null) }
            return
        }
        launchAction("Investment created") {
            api.createInvestment(
                InvestmentCreateRequestDto(
                    name = cleanName,
                    symbol = symbol.trim().ifEmpty { null },
                    assetClass = assetClass,
                    investedMinor = invested,
                    currentValueMinor = current,
                    currency = currency,
                ),
            )
            load()
        }
    }

    fun deleteInvestment(id: String) {
        launchAction("Investment deleted") {
            api.deleteInvestment(id)
            load()
        }
    }

    private fun launchAction(successNotice: String, block: suspend () -> Unit) {
        if (_state.value.actionBusy) return
        viewModelScope.launch {
            _state.update { it.copy(actionBusy = true, error = null, notice = null) }
            try {
                block()
                _state.update { it.copy(actionBusy = false, notice = successNotice) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is ApiException && e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update {
                    it.copy(actionBusy = false, error = describeFailure(e).message)
                }
            }
        }
    }

    private fun fail(e: Exception, transform: (PlanUiState) -> PlanUiState) {
        if (e is ApiException && e.isUnauthorized) {
            onExpired()
            return
        }
        _state.update { transform(it).copy(error = describeFailure(e).message) }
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
