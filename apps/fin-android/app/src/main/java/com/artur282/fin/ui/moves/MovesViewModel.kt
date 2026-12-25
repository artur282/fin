package com.artur282.fin.ui.moves

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.MoveInput
import com.artur282.fin.data.MovesRepository
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.OutboxMutationEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate

data class MoveItem(
    val id: String,
    val date: String,
    val amountMinor: Long,
    val currency: String,
    val accountId: String,
    val accountName: String,
    val categoryId: String?,
    val categoryName: String?,
    val counterparty: String?,
    val description: String?,
    val notes: String?,
    val pending: Boolean,
    val conflict: Boolean,
    /** A create that never reached the server; deleting it removes both sides. */
    val unsyncedCreate: Boolean,
)

data class MoveFormState(
    val id: String? = null,
    val accountId: String = "",
    val currency: String = "",
    val date: String,
    val amount: String = "",
    val counterparty: String = "",
    val description: String = "",
    val categoryId: String? = null,
    val notes: String = "",
    val saving: Boolean = false,
    val error: String? = null,
)

data class MovesUiState(
    val loading: Boolean = true,
    val items: List<MoveItem> = emptyList(),
    val accounts: List<AccountEntity> = emptyList(),
    val categories: List<CategoryEntity> = emptyList(),
    val form: MoveFormState? = null,
    val deleteCandidate: MoveItem? = null,
    val notice: String? = null,
    val error: String? = null,
)

/**
 * Reads the move list from Room and performs offline create/edit/delete through
 * [MovesRepository]. The list is the source of truth even while offline.
 */
class MovesViewModel(
    private val repository: MovesRepository,
    store: LocalStore,
    private val onWritten: () -> Unit = {},
) : ViewModel() {

    private data class Local(
        val form: MoveFormState? = null,
        val deleteCandidate: MoveItem? = null,
        val notice: String? = null,
        val error: String? = null,
    )

    private val local = MutableStateFlow(Local())

    val state: StateFlow<MovesUiState> = combine(
        store.observeTransactions(),
        store.observeAccounts(),
        store.observeCategories(),
        store.observeTransactionOutbox(),
        local,
    ) { transactions, accounts, categories, outbox, shell ->
        val accountNames = accounts.associate { it.id to it.name }
        val categoryNames = categories.associate { it.id to it.name }
        val perEntity = outbox.groupBy { it.entityId }
        MovesUiState(
            loading = false,
            items = transactions.map { row ->
                val mutations = perEntity[row.id].orEmpty()
                MoveItem(
                    id = row.id,
                    date = row.date,
                    amountMinor = row.amountMinor,
                    currency = row.currency,
                    accountId = row.accountId,
                    accountName = accountNames[row.accountId] ?: "Unknown account",
                    categoryId = row.categoryId,
                    categoryName = row.categoryId?.let { categoryNames[it] },
                    counterparty = row.counterparty,
                    description = row.description,
                    notes = row.notes,
                    pending = mutations.any { it.state == OutboxMutationEntity.STATE_PENDING },
                    conflict = mutations.any { it.state == OutboxMutationEntity.STATE_CONFLICT },
                    unsyncedCreate = mutations.any {
                        it.state == OutboxMutationEntity.STATE_PENDING &&
                            it.op == MovesRepository.OP_CREATE
                    },
                )
            },
            accounts = accounts,
            categories = categories,
            form = shell.form,
            deleteCandidate = shell.deleteCandidate,
            notice = shell.notice,
            error = shell.error,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MovesUiState())

    fun openCreate() {
        val account = state.value.accounts.firstOrNull { it.archivedAt == null }
        if (account == null) {
            local.update { it.copy(notice = "No accounts yet. Run a sync to load them.", error = null) }
            return
        }
        local.update {
            it.copy(
                form = MoveFormState(
                    accountId = account.id,
                    currency = account.currency,
                    date = LocalDate.now().toString(),
                ),
                notice = null,
                error = null,
            )
        }
    }

    fun openEdit(item: MoveItem) {
        if (item.conflict) {
            local.update {
                it.copy(notice = "Resolve the conflict on this move before editing it.", error = null)
            }
            return
        }
        local.update {
            it.copy(
                form = MoveFormState(
                    id = item.id,
                    accountId = item.accountId,
                    currency = item.currency,
                    date = item.date,
                    amount = item.amountMinor.toString(),
                    counterparty = item.counterparty.orEmpty(),
                    description = item.description.orEmpty(),
                    categoryId = item.categoryId,
                    notes = item.notes.orEmpty(),
                ),
                notice = null,
                error = null,
            )
        }
    }

    fun dismissForm() {
        local.update { it.copy(form = null) }
    }

    fun onAccountChange(id: String) {
        val account = state.value.accounts.firstOrNull { it.id == id }
        updateForm {
            it.copy(
                accountId = id,
                currency = account?.currency ?: it.currency,
                error = null,
            )
        }
    }

    /** Choosing a currency keeps an account of that currency selected. */
    fun onCurrencyChange(currency: String) {
        val value = currency.trim().uppercase()
        val current = local.value.form ?: return
        val candidates = state.value.accounts.filter {
            it.archivedAt == null || it.id == current.accountId
        }
        val account = candidates.firstOrNull { it.currency == value }
        if (account == null) {
            updateForm { it.copy(currency = value, error = "No account uses $value. Create one first.") }
            return
        }
        updateForm {
            it.copy(
                currency = value,
                accountId = account.id,
                error = null,
            )
        }
    }

    fun onDateChange(value: String) = updateForm { it.copy(date = value, error = null) }

    fun onAmountChange(value: String) = updateForm { it.copy(amount = value, error = null) }

    fun onCounterpartyChange(value: String) =
        updateForm { it.copy(counterparty = value, error = null) }

    fun onDescriptionChange(value: String) =
        updateForm { it.copy(description = value, error = null) }

    fun onCategoryChange(id: String?) = updateForm { it.copy(categoryId = id, error = null) }

    fun onNotesChange(value: String) = updateForm { it.copy(notes = value, error = null) }

    fun save() {
        val form = local.value.form ?: return
        if (form.saving) return
        val amount = form.amount.trim().toLongOrNull()
        if (amount == null || amount == 0L) {
            updateForm {
                it.copy(error = "Amount must be a non-zero whole number of minor units")
            }
            return
        }
        if (form.accountId.isBlank()) {
            updateForm { it.copy(error = "Select an account") }
            return
        }
        val input = MoveInput(
            accountId = form.accountId,
            date = form.date.trim(),
            amountMinor = amount,
            counterparty = form.counterparty.trim().takeIf { it.isNotEmpty() },
            description = form.description.trim().takeIf { it.isNotEmpty() },
            categoryId = form.categoryId,
            notes = form.notes.trim().takeIf { it.isNotEmpty() },
        )
        val creating = form.id == null
        updateForm { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            try {
                if (creating) {
                    repository.create(input)
                } else {
                    repository.update(form.id, input)
                }
                local.update {
                    it.copy(
                        form = null,
                        notice = if (creating) "Move saved offline" else "Move updated offline",
                        error = null,
                    )
                }
                onWritten()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateForm { it.copy(saving = false, error = e.message ?: "Could not save the move") }
            }
        }
    }

    fun requestDelete(item: MoveItem) {
        local.update { it.copy(deleteCandidate = item) }
    }

    fun dismissDelete() {
        local.update { it.copy(deleteCandidate = null) }
    }

    fun confirmDelete() {
        val candidate = local.value.deleteCandidate ?: return
        viewModelScope.launch {
            try {
                repository.delete(candidate.id)
                local.update { current ->
                    current.copy(
                        deleteCandidate = null,
                        form = current.form?.takeIf { it.id != candidate.id },
                        notice = "Move deleted offline",
                        error = null,
                    )
                }
                onWritten()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                local.update {
                    it.copy(
                        deleteCandidate = null,
                        error = e.message ?: "Could not delete the move",
                    )
                }
            }
        }
    }

    fun clearNotice() {
        local.update { it.copy(notice = null, error = null) }
    }

    private fun updateForm(block: (MoveFormState) -> MoveFormState) {
        local.update { shell -> shell.form?.let { shell.copy(form = block(it)) } ?: shell }
    }

    companion object {
        fun factory(
            repository: MovesRepository,
            store: LocalStore,
            onWritten: () -> Unit = {},
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { MovesViewModel(repository, store, onWritten) }
        }
    }
}
