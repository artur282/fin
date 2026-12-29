package com.artur282.fin.ui.accounts

import com.artur282.fin.ui.components.senalContentWidth
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import com.artur282.fin.ui.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalEmptyState
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalLoading
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Signal
import com.artur282.fin.ui.theme.Warning

/** Filters for the accounts list reached from Home and Account detail. */
object AccountListFilter {
    const val ALL = "all"
    const val ACTIVE = "active"
    const val ARCHIVED = "archived"
}

/**
 * Account management list: every mirrored account, including archived rows,
 * with create, edit (via detail) and archive/unarchive reachable from here.
 */
@Composable
fun AccountsScreen(
    viewModel: AccountsViewModel,
    filter: String,
    onFilterChange: (String) -> Unit,
    onOpenAccount: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    showSyncState: Boolean = true,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activeFilter = normalizeFilter(filter)

    val visible = remember(state.items, activeFilter) {
        when (activeFilter) {
            AccountListFilter.ARCHIVED -> state.items.filter { it.account.archivedAt != null }
            AccountListFilter.ACTIVE -> state.items.filter { it.account.archivedAt == null }
            else -> state.items
        }
    }

    Column(
        modifier = modifier
            .senalContentWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(
            title = "Accounts",
            subtitle = when (activeFilter) {
                AccountListFilter.ARCHIVED -> "Archived accounts"
                AccountListFilter.ACTIVE -> "Active accounts"
                else -> "All accounts"
            },
            onBack = onBack,
        )
        Spacer(Modifier.height(16.dp))

        state.error?.let { message ->
            AccountNoticeCard(message, error = true) { viewModel.clearNotice() }
            Spacer(Modifier.height(12.dp))
        }
        state.notice?.let { message ->
            AccountNoticeCard(message) { viewModel.clearNotice() }
            Spacer(Modifier.height(12.dp))
        }

        SenalButton(
            text = "New account",
            onClick = viewModel::openCreate,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))

        Row(Modifier.fillMaxWidth()) {
            FilterButton(
                text = "All",
                selected = activeFilter == AccountListFilter.ALL,
                onClick = { onFilterChange(AccountListFilter.ALL) },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            FilterButton(
                text = "Active",
                selected = activeFilter == AccountListFilter.ACTIVE,
                onClick = { onFilterChange(AccountListFilter.ACTIVE) },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            FilterButton(
                text = "Archived",
                selected = activeFilter == AccountListFilter.ARCHIVED,
                onClick = { onFilterChange(AccountListFilter.ARCHIVED) },
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(16.dp))

        SenalCard {
            SenalSectionTitle("Accounts")
            Spacer(Modifier.height(4.dp))
            SenalDivider()
            if (visible.isEmpty()) {
                if (state.loading) {
                    SenalLoading("Loading accounts")
                } else {
                    SenalEmptyState(
                        when {
                            activeFilter == AccountListFilter.ARCHIVED -> "No archived accounts"
                            activeFilter == AccountListFilter.ACTIVE -> "No active accounts"
                            else -> "No accounts yet"
                        },
                    )
                }
            } else {
                visible.forEachIndexed { index, item ->
                    if (index > 0) SenalDivider()
                    AccountRow(item, showSyncState) { onOpenAccount(item.account.id) }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        SenalLabel("Account rows stored on this device · fin.db", color = Muted)
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun FilterButton(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SenalButton(
        text = text,
        onClick = onClick,
        variant = if (selected) SenalButtonVariant.Primary else SenalButtonVariant.Secondary,
        modifier = modifier,
    )
}

@Composable
private fun AccountRow(item: AccountItem, showSyncState: Boolean, onClick: () -> Unit) {
    val account = item.account
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = account.name,
                style = MaterialTheme.typography.titleMedium,
                color = Ink,
            )
            Spacer(Modifier.height(2.dp))
            val details = buildList {
                add(accountTypeLabel(account.type))
                add(account.currency)
                account.institution?.let { add(it) }
            }.joinToString(" · ")
            SenalLabel(details, color = Muted)
            if (account.archivedAt != null) {
                Spacer(Modifier.height(4.dp))
                SenalLabel("Archived", color = Warning)
            }
            if (showSyncState) {
                when {
                    item.conflict -> {
                        Spacer(Modifier.height(4.dp))
                        SenalLabel("Conflict · resolve before editing", color = Signal)
                    }
                    item.pending -> {
                        Spacer(Modifier.height(4.dp))
                        SenalLabel("Pending sync", color = Warning)
                    }
                }
            }
        }
    }
}

internal fun normalizeFilter(value: String): String = when (value) {
    AccountListFilter.ACTIVE, AccountListFilter.ARCHIVED -> value
    else -> AccountListFilter.ALL
}
