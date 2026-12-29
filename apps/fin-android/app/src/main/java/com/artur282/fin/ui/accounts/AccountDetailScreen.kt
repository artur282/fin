package com.artur282.fin.ui.accounts

import com.artur282.fin.ui.components.senalContentWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import com.artur282.fin.ui.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalEmptyState
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalLoading
import com.artur282.fin.ui.components.SenalMoney
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.theme.Gray
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.SenalNumberLarge
import com.artur282.fin.ui.theme.Signal
import com.artur282.fin.ui.theme.SignalOnDark
import com.artur282.fin.ui.theme.Warning

/**
 * Offline account detail (S1): identity, local balance computed from the
 * opening balance plus live Room transactions, and those transactions newest
 * first. Nothing here calls the network.
 */
@Composable
fun AccountDetailScreen(
    viewModel: AccountDetailViewModel,
    accountsViewModel: AccountsViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    showSyncState: Boolean = true,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val accountActions by accountsViewModel.state.collectAsStateWithLifecycle()
    val account = state.account

    Column(
        modifier = modifier
            .senalContentWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(
            title = account?.name ?: "Account",
            subtitle = "Account",
            onBack = onBack,
        )
        Spacer(Modifier.height(16.dp))

        accountActions.error?.let { message ->
            AccountNoticeCard(message, error = true) { accountsViewModel.clearNotice() }
            Spacer(Modifier.height(12.dp))
        }
        accountActions.notice?.let { message ->
            AccountNoticeCard(message) { accountsViewModel.clearNotice() }
            Spacer(Modifier.height(12.dp))
        }

        if (account == null) {
            SenalCard {
                if (state.loading) {
                    SenalLoading("Reading account")
                } else {
                    SenalEmptyState("Account not available")
                    Spacer(Modifier.height(4.dp))
                    SenalLabel("Run a sync to load this account on the device", color = Muted)
                }
            }
            Spacer(Modifier.height(24.dp))
        } else {
            SenalCard(background = Ink, contentColor = Paper) {
                SenalSectionHeader(
                    title = "Local balance",
                    color = Paper,
                    ruleColor = Paper,
                    trailing = account.currency,
                    trailingColor = Gray,
                )
                Spacer(Modifier.height(10.dp))
                SenalMoney(
                    text = Money.format(state.balanceMinor, account.currency),
                    color = if (state.balanceMinor < 0) SignalOnDark else Paper,
                    style = SenalNumberLarge,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Opening balance plus live moves",
                    style = MaterialTheme.typography.labelSmall,
                    color = Gray,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            SenalCard {
                SenalKeyValueRow(label = "Type", value = accountTypeLabel(account.type))
                SenalDivider()
                SenalKeyValueRow(label = "Institution", value = account.institution ?: "—")
                SenalDivider()
                SenalKeyValueRow(label = "Currency", value = account.currency)
                SenalDivider()
                SenalKeyValueRow(
                    label = "Opening balance",
                    value = Money.format(account.openingBalanceMinor, account.currency),
                )
                if (account.archivedAt != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Archived account",
                        style = MaterialTheme.typography.labelSmall,
                        color = Warning,
                    )
                }
                if (showSyncState) {
                    when {
                        state.accountConflict -> {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "Conflict · resolve before editing",
                                style = MaterialTheme.typography.labelSmall,
                                color = Signal,
                            )
                        }
                        state.accountPending -> {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "Pending sync",
                                style = MaterialTheme.typography.labelSmall,
                                color = Warning,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))

            SenalButton(
                text = "Edit account",
                onClick = { accountsViewModel.openEdit(account) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            if (account.archivedAt == null) {
                SenalButton(
                    text = "Archive account",
                    onClick = { accountsViewModel.setArchived(account, archived = true) },
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                SenalButton(
                    text = "Unarchive account",
                    onClick = { accountsViewModel.setArchived(account, archived = false) },
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(16.dp))

            SenalCard {
                SenalSectionTitle("Transactions")
                Spacer(Modifier.height(4.dp))
                SenalDivider()
                if (state.moves.isEmpty()) {
                    SenalEmptyState("No moves on this account")
                } else {
                    state.moves.forEachIndexed { index, move ->
                        if (index > 0) SenalDivider()
                        AccountMoveRow(move, showSyncState)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            SenalLabel("Local data · reads from this device", color = Muted)
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun AccountMoveRow(move: AccountMoveItem, showSyncState: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = move.counterparty ?: move.description ?: "Move",
                style = MaterialTheme.typography.titleMedium,
                color = Ink,
            )
            Spacer(Modifier.height(2.dp))
            val details = buildList {
                add(move.date)
                move.categoryName?.let { add(it) }
            }.joinToString(" · ")
            SenalLabel(details, color = Muted)
            if (showSyncState) {
                when {
                    move.conflict -> {
                        Spacer(Modifier.height(4.dp))
                        SenalLabel("Conflict · resolve before editing", color = Signal)
                    }
                    move.pending -> {
                        Spacer(Modifier.height(4.dp))
                        SenalLabel("Pending sync", color = Warning)
                    }
                }
            }
        }
        SenalMoney(
            text = Money.signed(move.amountMinor, move.currency),
            color = if (move.amountMinor < 0) Signal else Positive,
        )
    }
}
