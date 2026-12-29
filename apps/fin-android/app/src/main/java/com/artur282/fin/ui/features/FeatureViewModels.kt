package com.artur282.fin.ui.features

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.api.AccountDto
import com.artur282.fin.data.api.AIAnswerDto
import com.artur282.fin.data.api.AIOCRDto
import com.artur282.fin.data.api.AIOCRRequest
import com.artur282.fin.data.api.AIProviderCreateRequest
import com.artur282.fin.data.api.AIProviderDto
import com.artur282.fin.data.api.AIProposedActionDto
import com.artur282.fin.data.api.AIQuestionAttachment
import com.artur282.fin.data.api.AIQuestionHistoryMessage
import com.artur282.fin.data.api.AIQuestionRequest
import com.artur282.fin.data.api.AIStatusDto
import com.artur282.fin.data.api.AISummaryRequest
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.BudgetCreateRequest
import com.artur282.fin.data.api.BudgetDto
import com.artur282.fin.data.api.BudgetStatusDto
import com.artur282.fin.data.api.BudgetSuggestionDto
import com.artur282.fin.data.api.BudgetUpdateRequest
import com.artur282.fin.data.api.CategoryDto
import com.artur282.fin.data.api.FeatureApi
import com.artur282.fin.data.api.ForecastDto
import com.artur282.fin.data.api.GoalCreateRequest
import com.artur282.fin.data.api.GoalDto
import com.artur282.fin.data.api.GoalMilestoneCreateRequest
import com.artur282.fin.data.api.GoalMilestoneDto
import com.artur282.fin.data.api.ImportCommitDto
import com.artur282.fin.data.api.ImportMappingInferDto
import com.artur282.fin.data.api.ImportMappingInferRequest
import com.artur282.fin.data.api.ImportPreviewDto
import com.artur282.fin.data.api.ImportPreviewPdfRequest
import com.artur282.fin.data.api.ImportPreviewRequest
import com.artur282.fin.data.api.PlannedEventCreateRequestDto
import com.artur282.fin.data.api.SubscriptionCreateRequest
import com.artur282.fin.data.api.SubscriptionDetectionDto
import com.artur282.fin.data.api.SubscriptionDto
import com.artur282.fin.data.api.SubscriptionUpdateRequest
import com.artur282.fin.data.api.TransactionCreateRequest
import com.artur282.fin.ui.describeFailure
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal const val FEATURE_CURRENCY_ERROR = "Currency must be a 3-10 character uppercase code"
internal val FEATURE_CURRENCY = Regex("[A-Z0-9]{3,10}")

internal fun normalizeCurrency(raw: String): String = raw.trim().uppercase(Locale.ROOT)

internal fun currencyErrorOrNull(raw: String): String? {
    val value = normalizeCurrency(raw)
    return if (value.isEmpty() || !FEATURE_CURRENCY.matches(value)) FEATURE_CURRENCY_ERROR else null
}

// --- budgets ---------------------------------------------------------------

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

// --- goals -----------------------------------------------------------------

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

// --- subscriptions ---------------------------------------------------------

data class SubscriptionForm(
    val id: String? = null,
    val merchant: String = "",
    val amountRaw: String = "",
    val currency: String = "",
    val cadence: String = "monthly",
    val nextRenewal: String = "",
    val direction: String = "expense",
)

data class SubscriptionsUiState(
    val loading: Boolean = true,
    val items: List<SubscriptionDto> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
    val requestId: String? = null,
    val notice: String? = null,
    val form: SubscriptionForm? = null,
    val validationError: String? = null,
)

class SubscriptionsViewModel(
    private val api: FeatureApi,
    private val onExpired: () -> Unit = {},
    private val baseCurrency: () -> String = { "EUR" },
    private val today: () -> LocalDate = { LocalDate.now() },
) : ViewModel() {

    private val _state = MutableStateFlow(SubscriptionsUiState())
    val state: StateFlow<SubscriptionsUiState> = _state.asStateFlow()

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, requestId = null) }
            try {
                val items = api.subscriptions()
                _state.update { it.copy(loading = false, items = items) }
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

    fun detect() = action("Detection complete") {
        val s: SubscriptionDetectionDto = api.detectSubscriptions()
        "Detected ${s.detected}, updated ${s.updated}, skipped ${s.skipped}"
    }

    fun openCreate() {
        val currency = baseCurrency().trim().uppercase(Locale.ROOT)
        _state.update {
            it.copy(
                form = SubscriptionForm(
                    currency = currency,
                    nextRenewal = today().toString(),
                ),
                validationError = null,
                notice = null,
                error = null,
            )
        }
    }

    fun openEdit(item: SubscriptionDto) = _state.update {
        it.copy(
            form = SubscriptionForm(
                id = item.id,
                merchant = item.merchant,
                amountRaw = item.amountMinor.toString(),
                currency = item.currency,
                cadence = item.cadence,
                nextRenewal = item.nextRenewal,
                direction = item.direction,
            ),
            validationError = null,
            notice = null,
            error = null,
        )
    }

    fun updateForm(transform: (SubscriptionForm) -> SubscriptionForm) = _state.update { state ->
        val form = state.form ?: return@update state
        state.copy(form = transform(form), validationError = null)
    }

    fun dismissForm() = _state.update { it.copy(form = null, validationError = null) }

    fun saveForm() {
        val current = _state.value
        val form = current.form ?: return
        val merchant = form.merchant.trim()
        val amount = form.amountRaw.trim().toLongOrNull()
        val currency = normalizeCurrency(form.currency)
        val validation = when {
            merchant.isEmpty() || merchant.length > 160 -> "Merchant must be 1 to 160 characters"
            amount == null || amount <= 0L -> "Amount must be greater than zero"
            !FEATURE_CURRENCY.matches(currency) -> FEATURE_CURRENCY_ERROR
            form.cadence !in SUBSCRIPTION_CADENCES -> "Cadence must be weekly, monthly, quarterly or yearly"
            form.direction !in SUBSCRIPTION_DIRECTIONS -> "Direction must be expense or income"
            form.nextRenewal.isBlank() ||
                runCatching { LocalDate.parse(form.nextRenewal.trim()) }.isFailure ->
                "Next renewal must be YYYY-MM-DD"
            else -> null
        }
        if (validation != null) {
            _state.update { it.copy(validationError = validation) }
            return
        }
        if (current.busy) return
        val renewal = form.nextRenewal.trim()
        viewModelScope.launch {
            _state.update {
                it.copy(busy = true, validationError = null, error = null, requestId = null)
            }
            try {
                if (form.id == null) {
                    api.createSubscription(
                        SubscriptionCreateRequest(
                            merchant = merchant,
                            amountMinor = amount!!,
                            currency = currency,
                            cadence = form.cadence,
                            nextRenewal = renewal,
                            status = "confirmed",
                            confidence = 100,
                            direction = form.direction,
                        ),
                    )
                } else {
                    api.updateSubscription(
                        form.id,
                        SubscriptionUpdateRequest(
                            merchant = merchant,
                            amountMinor = amount!!,
                            currency = currency,
                            cadence = form.cadence,
                            nextRenewal = renewal,
                            status = "confirmed",
                            confidence = 100,
                            direction = form.direction,
                        ),
                    )
                }
                _state.update {
                    it.copy(
                        busy = false,
                        form = null,
                        notice = if (form.id == null) "Subscription created" else "Subscription updated",
                    )
                }
                try {
                    val items = api.subscriptions()
                    _state.update { it.copy(items = items) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Keep the previous list if the refresh fails.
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

    fun setStatus(id: String, status: String) = action(
        when (status) {
            "confirmed" -> "Subscription confirmed"
            "ignored" -> "Subscription ignored"
            "cancelled" -> "Subscription cancelled"
            else -> "Subscription updated"
        },
    ) {
        api.updateSubscriptionStatus(id, status)
        null
    }

    fun delete(id: String) = action("Subscription deleted") {
        api.deleteSubscription(id)
        null
    }

    private fun action(
        defaultNotice: String,
        block: suspend () -> String?,
    ) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, requestId = null) }
            try {
                val custom = block()
                _state.update { it.copy(busy = false, notice = custom ?: defaultNotice) }
                try {
                    val items = api.subscriptions()
                    _state.update { it.copy(items = items) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Action succeeded; keep the previous list.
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

    fun clearNotice() = _state.update { it.copy(notice = null, error = null) }

    companion object {
        private val SUBSCRIPTION_CADENCES = setOf("weekly", "monthly", "quarterly", "yearly")
        private val SUBSCRIPTION_DIRECTIONS = setOf("expense", "income")

        fun factory(
            api: FeatureApi,
            baseCurrency: () -> String = { "EUR" },
            onExpired: () -> Unit = {},
        ): ViewModelProvider.Factory =
            viewModelFactory { initializer { SubscriptionsViewModel(api, onExpired, baseCurrency) } }
    }
}

// --- forecast --------------------------------------------------------------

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

// --- AI ask ----------------------------------------------------------------

data class AskAttachment(
    val filename: String,
    val mediaType: String,
    val dataBase64: String,
)

data class AskDraftState(
    val action: AIProposedActionDto,
    val confirming: Boolean = false,
    val confirmed: Boolean = false,
    val dismissed: Boolean = false,
    val error: String? = null,
)

data class AskTurn(
    val id: Long,
    val question: String,
    val attachments: List<AskAttachment>,
    val answer: AIAnswerDto? = null,
    val pending: Boolean = false,
    val error: String? = null,
    val requestId: String? = null,
    val drafts: List<AskDraftState> = emptyList(),
)

data class AskUiState(
    val question: String = "",
    val attachments: List<AskAttachment> = emptyList(),
    val turns: List<AskTurn> = emptyList(),
    val asking: Boolean = false,
    val validationError: String? = null,
)

class AskViewModel(
    private val api: FeatureApi,
    private val onExpired: () -> Unit = {},
) : ViewModel() {

    private val _state = MutableStateFlow(AskUiState())
    val state: StateFlow<AskUiState> = _state.asStateFlow()
    private var nextTurnId = 1L

    fun onQuestionChange(value: String) = _state.update {
        it.copy(question = value, validationError = null)
    }

    fun addAttachment(filename: String, mediaType: String, dataBase64: String) {
        val current = _state.value
        if (current.attachments.size >= MAX_ATTACHMENTS) {
            _state.update { it.copy(validationError = "Attach up to 4 files.") }
            return
        }
        if (mediaType !in ALLOWED_MEDIA_TYPES) {
            _state.update { it.copy(validationError = "Attach an image (PNG, JPEG, WebP) or a PDF.") }
            return
        }
        if (dataBase64.isBlank() || dataBase64.length > MAX_ATTACHMENT_BASE64_CHARS) {
            _state.update { it.copy(validationError = "Attachment is empty or larger than 5 MiB.") }
            return
        }
        _state.update {
            it.copy(
                attachments = it.attachments + AskAttachment(filename, mediaType, dataBase64),
                validationError = null,
            )
        }
    }

    fun removeAttachment(index: Int) = _state.update {
        it.copy(attachments = it.attachments.filterIndexed { i, _ -> i != index }, validationError = null)
    }

    fun newChat() = _state.update {
        if (it.asking) it else AskUiState()
    }

    fun ask() {
        val current = _state.value
        val question = current.question.trim()
        if (question.isEmpty() && current.attachments.isEmpty()) {
            _state.update { it.copy(validationError = "Question is required") }
            return
        }
        if (current.asking) return
        val history = current.turns
            .filter { it.answer != null && it.error == null && !it.pending }
            .takeLast(8)
            .flatMap { turn ->
                listOf(
                    AIQuestionHistoryMessage(role = "user", content = turn.question.ifBlank { "Analyze the attachment." }),
                    AIQuestionHistoryMessage(role = "assistant", content = turn.answer?.answer.orEmpty()),
                )
            }
        val request = AIQuestionRequest(
            question = question,
            history = history,
            attachments = current.attachments.map {
                AIQuestionAttachment(
                    filename = it.filename,
                    mediaType = it.mediaType,
                    dataBase64 = it.dataBase64,
                )
            },
        )
        val turnId = nextTurnId++
        val turn = AskTurn(
            id = turnId,
            question = question,
            attachments = current.attachments,
            pending = true,
        )
        _state.update {
            it.copy(
                question = "",
                attachments = emptyList(),
                turns = it.turns + turn,
                asking = true,
                validationError = null,
            )
        }
        viewModelScope.launch {
            try {
                val answer = api.aiAsk(request)
                _state.update { state ->
                    state.copy(
                        asking = false,
                        turns = state.turns.map { item ->
                            if (item.id != turnId) item
                            else item.copy(
                                pending = false,
                                answer = answer,
                                drafts = answer.proposedActions.map { AskDraftState(action = it) },
                            )
                        },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                failTurn(turnId, e.message, e.requestId)
            } catch (e: Exception) {
                val failure = describeFailure(e)
                failTurn(turnId, failure.message, failure.requestId)
            }
        }
    }

    private fun failTurn(turnId: Long, message: String, requestId: String?) = _state.update { state ->
        state.copy(
            asking = false,
            turns = state.turns.map { item ->
                if (item.id != turnId) item else item.copy(pending = false, error = message, requestId = requestId)
            },
        )
    }

    fun dismissDraft(turnId: Long, draftIndex: Int) = updateDraft(turnId, draftIndex) {
        if (it.confirmed || it.confirming) it else it.copy(dismissed = true)
    }

    fun confirmDraft(turnId: Long, draftIndex: Int) {
        val turn = _state.value.turns.firstOrNull { it.id == turnId } ?: return
        val draft = turn.drafts.getOrNull(draftIndex) ?: return
        if (draft.confirming || draft.confirmed || draft.dismissed) return
        val action = draft.action
        val currency = normalizeCurrency(action.currency)
        val parsedDate = action.date?.takeIf { it.isNotBlank() }?.let {
            runCatching { LocalDate.parse(it) }.getOrNull()
        }
        val needsDate = action.kind != "create_budget"
        val validation = when {
            action.kind !in DRAFT_KINDS -> "Unsupported draft action."
            !FEATURE_CURRENCY.matches(currency) -> FEATURE_CURRENCY_ERROR
            action.amountMinor == 0L -> "Draft amount must not be zero."
            needsDate && parsedDate == null -> "Draft date must be YYYY-MM-DD"
            action.kind == "create_transaction" && action.accountId.isNullOrBlank() -> "Draft has no account."
            action.kind == "create_planned_event" && action.name.isNullOrBlank() && action.counterparty.isNullOrBlank() ->
                "Draft has no name."
            action.kind == "create_subscription" && action.name.isNullOrBlank() && action.counterparty.isNullOrBlank() ->
                "Draft has no name."
            action.kind == "create_goal" && action.name.isNullOrBlank() && action.counterparty.isNullOrBlank() ->
                "Draft has no name."
            action.kind == "create_goal" && parsedDate!!.isBefore(LocalDate.now()) ->
                "Target date must not be in the past"
            else -> null
        }
        if (validation != null) {
            updateDraft(turnId, draftIndex) { it.copy(error = validation) }
            return
        }
        updateDraft(turnId, draftIndex) { it.copy(confirming = true, error = null) }
        viewModelScope.launch {
            try {
                when (action.kind) {
                    "create_transaction" -> api.createTransaction(
                        TransactionCreateRequest(
                            accountId = action.accountId!!,
                            date = action.date!!,
                            amountMinor = signedAmount(action),
                            currency = currency,
                            counterparty = action.counterparty,
                            description = action.description,
                            categoryId = action.categoryId,
                            source = "android",
                        ),
                    )
                    "create_planned_event" -> api.createPlannedEvent(
                        PlannedEventCreateRequestDto(
                            name = action.name?.takeIf { it.isNotBlank() }
                                ?: action.counterparty?.takeIf { it.isNotBlank() }
                                ?: "Planned event",
                            date = action.date!!,
                            direction = action.direction,
                            amountMinor = abs(action.amountMinor),
                            currency = currency,
                            scenario = "base",
                            status = "planned",
                            includeInProjection = true,
                            recurrence = action.recurrence.takeIf { it in RECURRENCES } ?: "none",
                            accountId = action.accountId,
                            categoryId = action.categoryId,
                            counterparty = action.counterparty,
                            notes = action.notes,
                        ),
                    )
                    "create_subscription" -> api.createSubscription(
                        SubscriptionCreateRequest(
                            merchant = action.name?.takeIf { it.isNotBlank() }
                                ?: action.counterparty?.takeIf { it.isNotBlank() }
                                ?: "Recurring item",
                            amountMinor = abs(action.amountMinor),
                            currency = currency,
                            cadence = action.recurrence.takeIf { it in RECURRENCES && it != "none" } ?: "monthly",
                            nextRenewal = action.date!!,
                            status = "confirmed",
                            confidence = 100,
                            direction = action.direction,
                        ),
                    )
                    "create_goal" -> api.createGoal(
                        GoalCreateRequest(
                            name = action.name?.takeIf { it.isNotBlank() }
                                ?: action.counterparty?.takeIf { it.isNotBlank() }
                                ?: "Goal",
                            targetMinor = abs(action.amountMinor),
                            currency = currency,
                            targetDate = action.date!!,
                            accountId = action.accountId,
                        ),
                    )
                    "create_budget" -> api.createBudget(
                        BudgetCreateRequest(
                            categoryId = action.categoryId,
                            period = action.period?.takeIf { it in BUDGET_PERIODS } ?: "month",
                            amountMinor = abs(action.amountMinor),
                            currency = currency,
                            rollover = false,
                        ),
                    )
                }
                updateDraft(turnId, draftIndex) { it.copy(confirming = false, confirmed = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                updateDraft(turnId, draftIndex) {
                    it.copy(confirming = false, error = e.message)
                }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                updateDraft(turnId, draftIndex) {
                    it.copy(confirming = false, error = failure.message)
                }
            }
        }
    }

    private fun updateDraft(
        turnId: Long,
        draftIndex: Int,
        transform: (AskDraftState) -> AskDraftState,
    ) = _state.update { state ->
        state.copy(
            turns = state.turns.map { turn ->
                if (turn.id != turnId) turn
                else turn.copy(
                    drafts = turn.drafts.mapIndexed { index, draft ->
                        if (index == draftIndex) transform(draft) else draft
                    },
                )
            },
        )
    }

    companion object {
        private const val MAX_ATTACHMENTS = 4
        private const val MAX_ATTACHMENT_BASE64_CHARS = 7_000_000
        private val ALLOWED_MEDIA_TYPES = setOf("image/png", "image/jpeg", "image/webp", "application/pdf")
        private val DRAFT_KINDS = setOf(
            "create_transaction",
            "create_planned_event",
            "create_subscription",
            "create_goal",
            "create_budget",
        )
        private val RECURRENCES = setOf("none", "weekly", "monthly", "quarterly", "yearly")
        private val BUDGET_PERIODS = setOf("week", "month", "quarter", "year")

        private fun signedAmount(action: AIProposedActionDto): Long {
            val magnitude = abs(action.amountMinor)
            return if (action.direction == "income") magnitude else -magnitude
        }

        fun factory(api: FeatureApi, onExpired: () -> Unit = {}): ViewModelProvider.Factory =
            viewModelFactory { initializer { AskViewModel(api, onExpired) } }
    }
}

// --- AI providers ----------------------------------------------------------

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

// --- receipts (OCR) --------------------------------------------------------

data class ReceiptsUiState(
    val loadingAccounts: Boolean = true,
    val accounts: List<AccountDto> = emptyList(),
    val accountId: String? = null,
    val analyzing: Boolean = false,
    val creating: Boolean = false,
    val result: AIOCRDto? = null,
    val direction: String = "expense",
    val created: Boolean = false,
    val error: String? = null,
    val requestId: String? = null,
    val notice: String? = null,
    val validationError: String? = null,
)

class ReceiptsViewModel(
    private val api: FeatureApi,
    private val onExpired: () -> Unit = {},
) : ViewModel() {

    private val _state = MutableStateFlow(ReceiptsUiState())
    val state: StateFlow<ReceiptsUiState> = _state.asStateFlow()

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

    fun selectAccount(id: String) = _state.update { it.copy(accountId = id, validationError = null) }

    fun setDirection(value: String) = _state.update {
        it.copy(direction = if (value == "income") "income" else "expense", validationError = null)
    }

    fun analyze(imageBase64: String) {
        if (_state.value.analyzing) return
        viewModelScope.launch {
            _state.update {
                it.copy(
                    analyzing = true,
                    result = null,
                    created = false,
                    error = null,
                    requestId = null,
                    notice = null,
                    validationError = null,
                )
            }
            try {
                val receipt = api.aiOcr(AIOCRRequest(imageBase64))
                _state.update {
                    it.copy(
                        analyzing = false,
                        result = receipt,
                        direction = if (receipt.direction == "income") "income" else "expense",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(analyzing = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(analyzing = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    fun createTransaction() {
        val current = _state.value
        val receipt = current.result ?: return
        val accountId = current.accountId
        val validation = when {
            accountId == null || current.accounts.none { it.id == accountId } -> "Select an account"
            receipt.date.isBlank() || runCatching { LocalDate.parse(receipt.date) }.isFailure ->
                "Receipt date must be YYYY-MM-DD"
            !FEATURE_CURRENCY.matches(normalizeCurrency(receipt.currency)) -> FEATURE_CURRENCY_ERROR
            receipt.amountMinor == 0L -> "Receipt amount must not be zero"
            else -> null
        }
        if (validation != null) {
            _state.update { it.copy(validationError = validation) }
            return
        }
        if (current.creating) return
        viewModelScope.launch {
            _state.update {
                it.copy(creating = true, validationError = null, error = null, requestId = null)
            }
            try {
                val signedAmount = if (current.direction == "income") {
                    abs(receipt.amountMinor)
                } else {
                    -abs(receipt.amountMinor)
                }
                api.createTransaction(
                    TransactionCreateRequest(
                        accountId = accountId!!,
                        date = receipt.date.trim(),
                        amountMinor = signedAmount,
                        currency = normalizeCurrency(receipt.currency),
                        counterparty = receipt.merchant.trim().takeIf { it.isNotEmpty() },
                        description = "Receipt",
                        categoryId = receipt.suggestedCategoryId,
                        source = "android",
                    ),
                )
                _state.update { it.copy(creating = false, created = true, notice = "Transaction created") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(creating = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(creating = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    companion object {
        fun factory(api: FeatureApi, onExpired: () -> Unit = {}): ViewModelProvider.Factory =
            viewModelFactory { initializer { ReceiptsViewModel(api, onExpired) } }
    }
}

// --- imports ---------------------------------------------------------------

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
