package com.artur282.fin.ui.accounts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.AccountInput
import com.artur282.fin.data.AccountsRepository
import com.artur282.fin.data.db.AccountEntity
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

/** One account row from the Room mirror with its outbox state. */
data class AccountItem(
    val account: AccountEntity,
    val pending: Boolean,
    val conflict: Boolean,
)

data class AccountFormState(
    val id: String? = null,
    val name: String = "",
    val type: String = "checking",
    val currency: String = "EUR",
    val institution: String = "",
    val openingBalance: String = "0",
    val saving: Boolean = false,
    val error: String? = null,
)

data class AccountsUiState(
    val loading: Boolean = true,
    val items: List<AccountItem> = emptyList(),
    val form: AccountFormState? = null,
    val notice: String? = null,
    val error: String? = null,
    /** Bumped after every successful write so Home can reload its balances. */
    val revision: Int = 0,
)

/**
 * Reads accounts from Room (active and archived) and drives create/edit/
 * archive/unarchive through [AccountsRepository]. The repository and mirror
 * are shared by local and server modes; [onWritten] lets server mode trigger a
 * sync after a queued mutation.
 */
class AccountsViewModel(
    private val repository: AccountsRepository,
    store: LocalStore,
    private val defaultCurrency: () -> String = { "EUR" },
    private val onWritten: () -> Unit = {},
) : ViewModel() {

    private data class Local(
        val form: AccountFormState? = null,
        val notice: String? = null,
        val error: String? = null,
        val revision: Int = 0,
    )

    private val local = MutableStateFlow(Local())

    val state: StateFlow<AccountsUiState> = combine(
        store.observeAccounts(),
        store.observeAccountOutbox(),
        local,
    ) { accounts, outbox, shell ->
        val perEntity = outbox.groupBy { it.entityId }
        AccountsUiState(
            loading = false,
            items = accounts.map { row ->
                val mutations = perEntity[row.id].orEmpty()
                AccountItem(
                    account = row,
                    pending = mutations.any { it.state == OutboxMutationEntity.STATE_PENDING },
                    conflict = mutations.any { it.state == OutboxMutationEntity.STATE_CONFLICT },
                )
            },
            form = shell.form,
            notice = shell.notice,
            error = shell.error,
            revision = shell.revision,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AccountsUiState())

    fun openCreate() {
        local.update {
            it.copy(
                form = AccountFormState(currency = defaultCurrency()),
                notice = null,
                error = null,
            )
        }
    }

    fun openEdit(account: AccountEntity) {
        local.update {
            it.copy(
                form = AccountFormState(
                    id = account.id,
                    name = account.name,
                    type = account.type,
                    currency = account.currency,
                    institution = account.institution.orEmpty(),
                    openingBalance = account.openingBalanceMinor.toString(),
                ),
                notice = null,
                error = null,
            )
        }
    }

    fun dismissForm() {
        local.update { it.copy(form = null) }
    }

    fun onNameChange(value: String) = updateForm { it.copy(name = value, error = null) }

    fun onTypeChange(value: String) = updateForm { it.copy(type = value, error = null) }

    fun onCurrencyChange(value: String) = updateForm { it.copy(currency = value, error = null) }

    fun onInstitutionChange(value: String) =
        updateForm { it.copy(institution = value, error = null) }

    fun onOpeningBalanceChange(value: String) =
        updateForm { it.copy(openingBalance = value, error = null) }

    fun save() {
        val form = local.value.form ?: return
        if (form.saving) return
        val opening = form.openingBalance.trim().ifEmpty { "0" }.toLongOrNull()
        if (opening == null) {
            updateForm {
                it.copy(error = "Opening balance must be a whole number of minor units")
            }
            return
        }
        val input = AccountInput(
            name = form.name,
            type = form.type,
            currency = form.currency,
            institution = form.institution.takeIf { it.isNotBlank() },
            openingBalanceMinor = opening,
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
                        notice = if (creating) "Account created" else "Account updated",
                        error = null,
                        revision = it.revision + 1,
                    )
                }
                onWritten()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateForm {
                    it.copy(
                        saving = false,
                        error = e.message ?: "Could not save the account",
                    )
                }
            }
        }
    }

    fun setArchived(account: AccountEntity, archived: Boolean) {
        viewModelScope.launch {
            try {
                if (archived) repository.archive(account.id) else repository.unarchive(account.id)
                local.update {
                    it.copy(
                        notice = if (archived) "Account archived" else "Account restored",
                        error = null,
                        revision = it.revision + 1,
                    )
                }
                onWritten()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                local.update {
                    it.copy(
                        notice = null,
                        error = e.message ?: "Could not update the account",
                    )
                }
            }
        }
    }

    fun clearNotice() {
        local.update { it.copy(notice = null, error = null) }
    }

    private fun updateForm(block: (AccountFormState) -> AccountFormState) {
        local.update { shell -> shell.form?.let { shell.copy(form = block(it)) } ?: shell }
    }

    companion object {
        fun factory(
            repository: AccountsRepository,
            store: LocalStore,
            defaultCurrency: () -> String = { "EUR" },
            onWritten: () -> Unit = {},
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                AccountsViewModel(repository, store, defaultCurrency, onWritten)
            }
        }
    }
}
