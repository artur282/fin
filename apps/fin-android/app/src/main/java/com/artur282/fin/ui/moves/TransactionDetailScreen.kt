package com.artur282.fin.ui.moves

import com.artur282.fin.ui.components.senalContentWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalEmptyState
import com.artur282.fin.ui.components.SenalField
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalMoney
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionHeader
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.PositiveSoft
import com.artur282.fin.ui.theme.SenalNumberLarge
import com.artur282.fin.ui.theme.Signal
import com.artur282.fin.ui.theme.SignalOnDark
import com.artur282.fin.ui.theme.Warning

/**
 * Move detail (S2): every field, the outbox state, and the two existing
 * actions — Edit drives openEdit and Delete drives requestDelete, so the
 * existing form and confirmation flows stay the only way to change a move.
 */
@Composable
fun TransactionDetailScreen(
    viewModel: MovesViewModel,
    moveId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    showSyncState: Boolean = true,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val move = state.items.firstOrNull { it.id == moveId }

    // A confirmed delete removes the row from Room: leave the detail so the
    // list can show the existing "Move deleted offline" notice.
    LaunchedEffect(state.loading, move) {
        if (!state.loading && move == null) onBack()
    }

    Column(
        modifier = modifier
            .senalContentWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(
            title = if (move?.transferId != null) "Transfer" else "Move",
            subtitle = move?.let {
                if (it.transferId != null) "Linked transfer · ${it.date}" else "Offline move · ${it.date}"
            } ?: "Offline move",
            onBack = onBack,
        )
        Spacer(Modifier.height(16.dp))

        state.error?.let { message ->
            NoticeCard(message, error = true) { viewModel.clearNotice() }
            Spacer(Modifier.height(12.dp))
        }
        state.notice?.let { message ->
            NoticeCard(message) { viewModel.clearNotice() }
            Spacer(Modifier.height(12.dp))
        }

        if (move == null) {
            SenalCard {
                SenalEmptyState(if (state.loading) "Reading move" else "Move not available")
            }
        } else {
            SenalCard(background = Ink, contentColor = Paper) {
                SenalSectionHeader(
                    title = "Signed amount",
                    color = Paper,
                    ruleColor = Paper,
                )
                Spacer(Modifier.height(10.dp))
                SenalMoney(
                    text = Money.signed(move.amountMinor, move.currency),
                    color = if (move.amountMinor < 0) SignalOnDark else PositiveSoft,
                    style = SenalNumberLarge,
                )
            }
            Spacer(Modifier.height(16.dp))
            SenalCard {
                SenalKeyValueRow(label = "Date", value = move.date)
                SenalDivider()
                SenalKeyValueRow(label = "Account", value = move.accountName)
                SenalDivider()
                SenalKeyValueRow(
                    label = "Category",
                    value = if (move.transferId != null) {
                        "Transfer between accounts"
                    } else {
                        move.categoryName ?: "No category"
                    },
                )
                SenalDivider()
                SenalKeyValueRow(
                    label = "State",
                    value = when {
                        move.conflict -> "Conflict · resolve before editing"
                        !showSyncState -> "Stored on this device"
                        move.pending -> "Pending sync"
                        else -> "Synced"
                    },
                    valueColor = when {
                        move.conflict -> Signal
                        showSyncState && move.pending -> Warning
                        else -> Ink
                    },
                )
                SenalDivider()
                SenalField(label = "Counterparty", value = move.counterparty ?: "—")
                SenalDivider()
                SenalField(label = "Description", value = move.description ?: "—")
                SenalDivider()
                SenalField(label = "Notes", value = move.notes ?: "—")
            }
            Spacer(Modifier.height(16.dp))

            if (move.transferId == null) {
                SenalButton(
                    text = "Edit",
                    onClick = { viewModel.openEdit(move) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
            } else {
                SenalLabel(
                    "Linked transfer: delete removes both rows. Edit it from a new transfer.",
                    color = Muted,
                )
                Spacer(Modifier.height(8.dp))
            }
            SenalButton(
                text = if (move.transferId != null) "Delete transfer" else "Delete",
                onClick = { viewModel.requestDelete(move) },
                variant = SenalButtonVariant.Danger,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Close",
                onClick = onBack,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(24.dp))
            SenalLabel(
                if (showSyncState) "Local mirror · syncs with your server"
                else "Local data · no network calls",
                color = Muted,
            )
            Spacer(Modifier.height(32.dp))
        }
    }

    state.form?.let { form ->
        MoveFormDialog(
            form = form,
            accounts = state.accounts,
            categories = state.categories,
            onAccountChange = viewModel::onAccountChange,
            onCurrencyChange = viewModel::onCurrencyChange,
            onDateChange = viewModel::onDateChange,
            onAmountChange = viewModel::onAmountChange,
            onCategoryChange = viewModel::onCategoryChange,
            onCounterpartyChange = viewModel::onCounterpartyChange,
            onDescriptionChange = viewModel::onDescriptionChange,
            onNotesChange = viewModel::onNotesChange,
            onSave = viewModel::save,
            onDismiss = viewModel::dismissForm,
            onDelete = state.items.firstOrNull { it.id == form.id }?.let { item ->
                { viewModel.requestDelete(item) }
            },
        )
    }

    state.deleteCandidate?.let { item ->
        ConfirmDeleteDialog(
            item = item,
            showSync = showSyncState,
            onConfirm = viewModel::confirmDelete,
            onDismiss = viewModel::dismissDelete,
        )
    }
}
