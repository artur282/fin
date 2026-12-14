package com.artur282.fin.ui.accounts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.OutboxMutationEntity
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** One move row inside an account detail. */
data class AccountMoveItem(
    val id: String,
    val date: String,
    val amountMinor: Long,
    val currency: String,
    val counterparty: String?,
    val description: String?,
    val categoryName: String?,
    val pending: Boolean,
    val conflict: Boolean,
)

data class AccountDetailUiState(
    val loading: Boolean = true,
    val account: AccountEntity? = null,
    val moves: List<AccountMoveItem> = emptyList(),
    val accountPending: Boolean = false,
    val accountConflict: Boolean = false,
) {
    /** Opening balance plus every live transaction on the account (S1). */
    val balanceMinor: Long
        get() = (account?.openingBalanceMinor ?: 0) + moves.sumOf { it.amountMinor }
}

/**
 * Reads one account and its moves from Room only. No API call: the detail is
 * the offline view, and the balance is opening balance plus live transactions.
 */
class AccountDetailViewModel(
    store: LocalStore,
    accountId: String,
) : ViewModel() {

    val state: StateFlow<AccountDetailUiState> = combine(
        store.observeAccounts(),
        store.observeTransactions(),
        store.observeCategories(),
        store.observeTransactionOutbox(),
        store.observeAccountOutbox(),
    ) { accounts, transactions, categories, outbox, accountOutbox ->
        val account = accounts.firstOrNull { it.id == accountId }
        val categoryNames = categories.associate { it.id to it.name }
        val mutationsByEntity = outbox.groupBy { it.entityId }
        val accountMutations = accountOutbox.filter { it.entityId == accountId }
        AccountDetailUiState(
            loading = false,
            account = account,
            accountPending = accountMutations.any {
                it.state == OutboxMutationEntity.STATE_PENDING
            },
            accountConflict = accountMutations.any {
                it.state == OutboxMutationEntity.STATE_CONFLICT
            },
            // observeTransactions() already orders date DESC, so newest first.
            moves = if (account == null) {
                emptyList()
            } else {
                transactions
                    .filter { it.accountId == accountId }
                    .map { row ->
                        val mutations = mutationsByEntity[row.id].orEmpty()
                        AccountMoveItem(
                            id = row.id,
                            date = row.date,
                            amountMinor = row.amountMinor,
                            currency = row.currency,
                            counterparty = row.counterparty,
                            description = row.description,
                            categoryName = row.categoryId?.let { categoryNames[it] },
                            pending = mutations.any {
                                it.state == OutboxMutationEntity.STATE_PENDING
                            },
                            conflict = mutations.any {
                                it.state == OutboxMutationEntity.STATE_CONFLICT
                            },
                        )
                    }
            },
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AccountDetailUiState(),
    )

    companion object {
        fun factory(store: LocalStore, accountId: String): ViewModelProvider.Factory =
            viewModelFactory {
                initializer { AccountDetailViewModel(store, accountId) }
            }
    }
}
