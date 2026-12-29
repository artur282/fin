package com.artur282.fin.ui.features

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.api.AIAnswerDto
import com.artur282.fin.data.api.AIProposedActionDto
import com.artur282.fin.data.api.AIQuestionAttachment
import com.artur282.fin.data.api.AIQuestionHistoryMessage
import com.artur282.fin.data.api.AIQuestionRequest
import com.artur282.fin.data.api.AccountCreateRequest
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.BudgetCreateRequest
import com.artur282.fin.data.api.CategoryCreateRequest
import com.artur282.fin.data.api.FeatureApi
import com.artur282.fin.data.api.GoalCreateRequest
import com.artur282.fin.data.api.PlannedEventCreateRequestDto
import com.artur282.fin.data.api.SubscriptionCreateRequest
import com.artur282.fin.data.api.TransactionCreateRequest
import com.artur282.fin.ui.describeFailure
import java.time.LocalDate
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
            _state.update {
                it.copy(validationError = "Attach an image (PNG, JPEG, WebP), a PDF, text or Markdown file.")
            }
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
        val needsDate = action.kind !in setOf("create_budget", "create_account", "create_category")
        val amountOptional = action.kind in setOf("create_account", "create_category")
        val validation = when {
            action.kind !in DRAFT_KINDS -> "Unsupported draft action."
            action.kind != "create_category" && !FEATURE_CURRENCY.matches(currency) ->
                FEATURE_CURRENCY_ERROR
            action.amountMinor == 0L && !amountOptional -> "Draft amount must not be zero."
            needsDate && parsedDate == null -> "Draft date must be YYYY-MM-DD"
            action.kind == "create_transaction" && action.accountId.isNullOrBlank() -> "Draft has no account."
            action.kind == "create_planned_event" && action.name.isNullOrBlank() && action.counterparty.isNullOrBlank() ->
                "Draft has no name."
            action.kind == "create_subscription" && action.name.isNullOrBlank() && action.counterparty.isNullOrBlank() ->
                "Draft has no name."
            action.kind == "create_goal" && action.name.isNullOrBlank() && action.counterparty.isNullOrBlank() ->
                "Draft has no name."
            action.kind == "create_account" && action.name.isNullOrBlank() ->
                "Draft has no name."
            action.kind == "create_category" && action.name.isNullOrBlank() ->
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
                    "create_account" -> api.createAccount(
                        AccountCreateRequest(
                            name = action.name?.trim()?.takeIf { it.isNotBlank() } ?: "Account",
                            type = action.accountType?.takeIf { it in ACCOUNT_TYPES } ?: "other",
                            currency = currency,
                            openingBalanceMinor = signedAmount(action),
                        ),
                    )
                    "create_category" -> api.createCategory(
                        CategoryCreateRequest(
                            name = action.name?.trim()?.takeIf { it.isNotBlank() } ?: "Category",
                            kind = if (action.direction == "income") "income" else "expense",
                            bucket = action.bucket?.takeIf { it in CATEGORY_BUCKETS },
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
        private val ALLOWED_MEDIA_TYPES = setOf(
            "image/png",
            "image/jpeg",
            "image/webp",
            "application/pdf",
            "text/plain",
            "text/markdown",
        )
        private val DRAFT_KINDS = setOf(
            "create_transaction",
            "create_planned_event",
            "create_subscription",
            "create_goal",
            "create_budget",
            "create_account",
            "create_category",
        )
        private val RECURRENCES = setOf("none", "weekly", "monthly", "quarterly", "yearly")
        private val BUDGET_PERIODS = setOf("week", "month", "quarter", "year")
        private val ACCOUNT_TYPES = setOf(
            "checking",
            "savings",
            "cash",
            "credit_card",
            "loan",
            "other",
        )
        private val CATEGORY_BUCKETS = setOf("needs", "wants", "savings")

        private fun signedAmount(action: AIProposedActionDto): Long {
            val magnitude = abs(action.amountMinor)
            return if (action.direction == "income") magnitude else -magnitude
        }

        fun factory(api: FeatureApi, onExpired: () -> Unit = {}): ViewModelProvider.Factory =
            viewModelFactory { initializer { AskViewModel(api, onExpired) } }
    }
}
