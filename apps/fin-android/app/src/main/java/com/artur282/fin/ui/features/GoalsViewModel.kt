package com.artur282.fin.ui.features

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.api.AccountDto
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.FeatureApi
import com.artur282.fin.data.api.GoalCreateRequest
import com.artur282.fin.data.api.GoalDto
import com.artur282.fin.data.api.GoalMilestoneCreateRequest
import com.artur282.fin.data.api.GoalMilestoneDto
import com.artur282.fin.ui.describeFailure
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MilestoneForm(
    val goalId: String,
    val goalName: String,
    val name: String = "",
    val targetRaw: String = "",
    val date: String = "",
)

data class GoalsUiState(
    val loading: Boolean = true,
    val baseCurrency: String = "EUR",
    val goals: List<GoalDto> = emptyList(),
    val accounts: List<AccountDto> = emptyList(),
    val milestones: Map<String, List<GoalMilestoneDto>> = emptyMap(),
    val busy: Boolean = false,
    val error: String? = null,
    val requestId: String? = null,
    val notice: String? = null,
    val validationError: String? = null,
    val milestoneNotice: String? = null,
    val milestoneError: String? = null,
    val milestoneValidationError: String? = null,
    val milestoneForm: MilestoneForm? = null,
)

class GoalsViewModel(
    private val api: FeatureApi,
    private val baseCurrency: () -> String,
    private val onExpired: () -> Unit = {},
    private val today: () -> LocalDate = { LocalDate.now() },
) : ViewModel() {

    private val _state = MutableStateFlow(GoalsUiState(baseCurrency = baseCurrency()))
    val state: StateFlow<GoalsUiState> = _state.asStateFlow()

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, requestId = null) }
            try {
                val (goals, accounts) = coroutineScope {
                    val g = async { api.goals() }
                    val a = async { api.accounts() }
                    g.await() to a.await().filter { it.archivedAt == null }
                }
                val milestones = loadMilestones(goals)
                _state.update {
                    it.copy(loading = false, goals = goals, accounts = accounts, milestones = milestones)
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

    /** Raw-string form validation; returns null when valid. */
    fun validate(
        name: String,
        targetRaw: String,
        currencyRaw: String,
        targetDateRaw: String,
    ): String? {
        if (name.trim().isEmpty() || name.trim().length > 120) return "Name must be 1 to 120 characters"
        val target = targetRaw.trim().toLongOrNull()
        if (target == null || target <= 0L) {
            return "Target must be a whole number of minor units greater than zero"
        }
        if (!FEATURE_CURRENCY.matches(normalizeCurrency(currencyRaw))) return FEATURE_CURRENCY_ERROR
        val date = try {
            LocalDate.parse(targetDateRaw.trim())
        } catch (_: Exception) {
            return "Target date must be YYYY-MM-DD"
        }
        if (date.isBefore(today())) return "Target date must not be in the past"
        return null
    }

    fun saveGoal(
        id: String?,
        name: String,
        targetRaw: String,
        currencyRaw: String,
        targetDateRaw: String,
        accountId: String?,
    ) {
        val validation = validate(name, targetRaw, currencyRaw, targetDateRaw)
        if (validation != null) {
            _state.update { it.copy(validationError = validation) }
            return
        }
        if (_state.value.busy) return
        val target = targetRaw.trim().toLong()
        val currency = normalizeCurrency(currencyRaw)
        val date = targetDateRaw.trim()
        viewModelScope.launch {
            _state.update { it.copy(busy = true, validationError = null, error = null, requestId = null) }
            try {
                if (id == null) {
                    api.createGoal(
                        GoalCreateRequest(
                            name = name.trim(),
                            targetMinor = target,
                            currency = currency,
                            targetDate = date,
                            accountId = accountId,
                        ),
                    )
                } else {
                    api.updateGoal(id, name.trim(), target, currency, date, accountId)
                }
                _state.update {
                    it.copy(
                        busy = false,
                        notice = if (id == null) "Goal created" else "Goal updated",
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

    fun deleteGoal(id: String) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, requestId = null) }
            try {
                api.deleteGoal(id)
                _state.update { it.copy(busy = false, notice = "Goal deleted") }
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

    /** Raw-string milestone validation; returns null when valid. */
    fun validateMilestone(name: String, targetRaw: String, dateRaw: String): String? {
        if (name.trim().isEmpty() || name.trim().length > 120) return "Name must be 1 to 120 characters"
        val target = targetRaw.trim().toLongOrNull()
        if (target == null || target <= 0L) {
            return "Target must be a whole number of minor units greater than zero"
        }
        if (dateRaw.trim().isNotEmpty()) {
            try {
                LocalDate.parse(dateRaw.trim())
            } catch (_: Exception) {
                return "Target date must be YYYY-MM-DD"
            }
        }
        return null
    }

    fun openAddMilestone(goal: GoalDto) {
        _state.update {
            it.copy(
                milestoneForm = MilestoneForm(goalId = goal.id, goalName = goal.name),
                milestoneValidationError = null,
                milestoneError = null,
                milestoneNotice = null,
            )
        }
    }

    fun updateMilestoneForm(transform: (MilestoneForm) -> MilestoneForm) {
        _state.update { state ->
            val form = state.milestoneForm ?: return@update state
            state.copy(milestoneForm = transform(form), milestoneValidationError = null)
        }
    }

    fun dismissMilestoneForm() {
        _state.update { it.copy(milestoneForm = null, milestoneValidationError = null) }
    }

    fun saveMilestone() {
        val form = _state.value.milestoneForm ?: return
        val validation = validateMilestone(form.name, form.targetRaw, form.date)
        if (validation != null) {
            _state.update { it.copy(milestoneValidationError = validation) }
            return
        }
        if (_state.value.busy) return
        val target = form.targetRaw.trim().toLong()
        val date = form.date.trim().takeIf { it.isNotEmpty() }
        viewModelScope.launch {
            _state.update {
                it.copy(
                    busy = true,
                    milestoneValidationError = null,
                    milestoneError = null,
                    milestoneNotice = null,
                )
            }
            try {
                api.createGoalMilestone(
                    form.goalId,
                    GoalMilestoneCreateRequest(name = form.name.trim(), targetMinor = target, targetDate = date),
                )
                val refreshed = fetchMilestonesForGoal(form.goalId)
                _state.update {
                    it.copy(
                        busy = false,
                        milestoneForm = null,
                        milestones = if (refreshed != null) it.milestones + (form.goalId to refreshed) else it.milestones,
                        milestoneNotice = "Milestone added",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(busy = false, milestoneError = e.message) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(busy = false, milestoneError = failure.message) }
            }
        }
    }

    fun deleteMilestone(goalId: String, milestoneId: String) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, milestoneError = null, milestoneNotice = null) }
            try {
                api.deleteGoalMilestone(goalId, milestoneId)
                val refreshed = fetchMilestonesForGoal(goalId)
                _state.update {
                    it.copy(
                        busy = false,
                        milestones = if (refreshed != null) it.milestones + (goalId to refreshed) else it.milestones,
                        milestoneNotice = "Milestone deleted",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(busy = false, milestoneError = e.message) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(busy = false, milestoneError = failure.message) }
            }
        }
    }

    private suspend fun loadMilestones(goals: List<GoalDto>): Map<String, List<GoalMilestoneDto>> =
        coroutineScope {
            var unauthorized = false
            val entries = goals.map { goal ->
                async {
                    val items = try {
                        api.goalMilestones(goal.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ApiException) {
                        if (e.isUnauthorized) unauthorized = true
                        emptyList()
                    } catch (_: Exception) {
                        emptyList()
                    }
                    goal.id to items
                }
            }.map { it.await() }
            if (unauthorized) onExpired()
            entries.toMap()
        }

    private suspend fun fetchMilestonesForGoal(goalId: String): List<GoalMilestoneDto>? = try {
        api.goalMilestones(goalId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        if (e.isUnauthorized) onExpired()
        null
    } catch (_: Exception) {
        null
    }

    private suspend fun refresh() {
        try {
            val goals = api.goals()
            val milestones = loadMilestones(goals)
            _state.update { it.copy(goals = goals, milestones = milestones) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep the previous list if the refresh fails.
        }
    }

    fun clearNotice() = _state.update { it.copy(notice = null, error = null) }

    companion object {
        fun factory(
            api: FeatureApi,
            baseCurrency: () -> String,
            onExpired: () -> Unit = {},
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { GoalsViewModel(api, baseCurrency, onExpired) }
        }
    }
}
