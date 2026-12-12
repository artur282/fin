package com.artur282.fin.ui.moves

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDialog
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalEmptyState
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalMicroButton
import com.artur282.fin.ui.components.SenalMoney
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.sync.ConflictUi
import com.artur282.fin.ui.sync.SyncStatusUiState
import com.artur282.fin.ui.sync.SyncStatusViewModel
import com.artur282.fin.ui.sync.formatSyncTime
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.Signal
import com.artur282.fin.ui.theme.Warning

@Composable
fun MovesScreen(
    viewModel: MovesViewModel,
    syncStatus: SyncStatusViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val sync by syncStatus.state.collectAsStateWithLifecycle()
    var showConflicts by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(
            title = "Moves",
            subtitle = "Offline ledger",
            onRefresh = syncStatus::syncNow,
            refreshing = sync.busy,
        )
        Spacer(Modifier.height(16.dp))

        SyncCard(sync) { syncStatus.syncNow() }
        Spacer(Modifier.height(12.dp))

        if (sync.conflicts.isNotEmpty()) {
            ConflictBanner(count = sync.conflicts.size) { showConflicts = true }
            Spacer(Modifier.height(12.dp))
        }

        sync.error?.let { message ->
            SenalErrorCard(
                message = message,
                onRetry = {
                    syncStatus.clearMessage()
                    syncStatus.syncNow()
                },
            )
            Spacer(Modifier.height(12.dp))
        }
        sync.message?.let { message ->
            NoticeCard(message) { syncStatus.clearMessage() }
            Spacer(Modifier.height(12.dp))
        }
        state.error?.let { message ->
            NoticeCard(message, error = true) { viewModel.clearNotice() }
            Spacer(Modifier.height(12.dp))
        }
        state.notice?.let { message ->
            NoticeCard(message) { viewModel.clearNotice() }
            Spacer(Modifier.height(12.dp))
        }

        SenalButton(
            text = "New move",
            onClick = viewModel::openCreate,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))

        SenalCard {
            SenalSectionTitle("Transactions")
            Spacer(Modifier.height(4.dp))
            SenalDivider()
            if (state.items.isEmpty()) {
                SenalEmptyState(if (state.loading) "Loading moves" else "No moves yet")
            } else {
                state.items.forEachIndexed { index, item ->
                    if (index > 0) SenalDivider()
                    MoveRow(item) { viewModel.openEdit(item) }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        SenalLabel("Ledger stored on this device · fin.db", color = Muted)
        Spacer(Modifier.height(32.dp))
    }

    state.form?.let { form ->
        MoveFormDialog(
            form = form,
            accounts = state.accounts,
            categories = state.categories,
            onAccountChange = viewModel::onAccountChange,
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
            onConfirm = viewModel::confirmDelete,
            onDismiss = viewModel::dismissDelete,
        )
    }

    if (showConflicts) {
        ConflictDialog(
            conflicts = sync.conflicts,
            onUseServer = syncStatus::useServer,
            onRetry = syncStatus::retry,
            onDismiss = { showConflicts = false },
        )
    }
}

@Composable
private fun SyncCard(state: SyncStatusUiState, onSyncNow: () -> Unit) {
    SenalCard(background = LightGray) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SenalSectionTitle("Sync")
            SenalLabel(
                when {
                    state.busy -> "Syncing"
                    !state.bootstrapDone -> "First sync pending"
                    else -> "Idle"
                },
                color = Muted,
            )
        }
        Spacer(Modifier.height(4.dp))
        SenalKeyValueRow(label = "Last sync", value = formatSyncTime(state.lastSyncAt))
        SenalDivider()
        SenalKeyValueRow(label = "Pending", value = state.pendingCount.toString())
        SenalDivider()
        SenalKeyValueRow(
            label = "Conflicts",
            value = state.conflicts.size.toString(),
            valueColor = if (state.conflicts.isEmpty()) Ink else Signal,
        )
        Spacer(Modifier.height(12.dp))
        SenalButton(
            text = if (state.busy) "Syncing" else "Sync now",
            onClick = onSyncNow,
            enabled = !state.busy,
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ConflictBanner(count: Int, onReview: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RectangleShape,
        color = Paper,
        contentColor = Ink,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = BorderStroke(2.dp, Signal),
    ) {
        Column(Modifier.padding(16.dp)) {
            SenalLabel("$count conflicts need a decision", color = Signal)
            Spacer(Modifier.height(6.dp))
            Text(
                text = "The server rejected these offline changes. Nothing is merged automatically.",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink,
            )
            Spacer(Modifier.height(12.dp))
            SenalButton(
                text = "Review conflicts",
                onClick = onReview,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun NoticeCard(text: String, error: Boolean = false, onDismiss: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RectangleShape,
        color = Paper,
        contentColor = Ink,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = BorderStroke(2.dp, if (error) Signal else Ink),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (error) Signal else Ink,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            SenalMicroButton(text = "Dismiss", onClick = onDismiss)
        }
    }
}

@Composable
private fun MoveRow(item: MoveItem, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = item.counterparty ?: item.description ?: "Move",
                style = MaterialTheme.typography.titleMedium,
                color = Ink,
            )
            Spacer(Modifier.height(2.dp))
            val details = buildList {
                add(item.date)
                add(item.accountName)
                item.categoryName?.let { add(it) }
            }.joinToString(" · ")
            SenalLabel(details, color = Muted)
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
        SenalMoney(
            text = Money.signed(item.amountMinor, item.currency),
            color = if (item.amountMinor < 0) Signal else Positive,
        )
    }
}

@Composable
private fun MoveFormDialog(
    form: MoveFormState,
    accounts: List<AccountEntity>,
    categories: List<CategoryEntity>,
    onAccountChange: (String) -> Unit,
    onDateChange: (String) -> Unit,
    onAmountChange: (String) -> Unit,
    onCategoryChange: (String?) -> Unit,
    onCounterpartyChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onNotesChange: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    val selectableAccounts = accounts.filter { it.archivedAt == null || it.id == form.accountId }
    val accountName = selectableAccounts.firstOrNull { it.id == form.accountId }
        ?.let { "${it.name} · ${it.currency}" }
        ?: "Select account"
    val categoryName = form.categoryId
        ?.let { id -> categories.firstOrNull { it.id == id }?.name }
        ?: "No category"

    SenalDialog(
        title = if (form.id == null) "New move" else "Edit move",
        onDismiss = onDismiss,
    ) {
        ChoiceField(
            label = "Account",
            value = accountName,
            options = selectableAccounts.map { it.id to "${it.name} · ${it.currency}" },
            onSelect = { id -> id?.let(onAccountChange) },
            enabled = !form.saving,
        )
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.date,
            onValueChange = onDateChange,
            label = "Date (YYYY-MM-DD)",
            placeholder = "2026-12-12",
            enabled = !form.saving,
        )
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.amount,
            onValueChange = onAmountChange,
            label = "Amount (minor units, signed)",
            placeholder = "-1250",
            keyboardType = KeyboardType.Text,
            enabled = !form.saving,
        )
        Spacer(Modifier.height(12.dp))

        ChoiceField(
            label = "Category",
            value = categoryName,
            options = listOf(null to "No category") + categories.map { it.id to it.name },
            onSelect = onCategoryChange,
            enabled = !form.saving,
        )
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.counterparty,
            onValueChange = onCounterpartyChange,
            label = "Counterparty",
            placeholder = "Merchant or person",
            enabled = !form.saving,
        )
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.description,
            onValueChange = onDescriptionChange,
            label = "Description",
            placeholder = "What is this move?",
            enabled = !form.saving,
        )
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.notes,
            onValueChange = onNotesChange,
            label = "Notes",
            placeholder = "Optional",
            enabled = !form.saving,
        )

        form.error?.let { message ->
            Spacer(Modifier.height(12.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = Signal,
            )
        }

        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth()) {
            SenalButton(
                text = if (form.saving) "Saving" else "Save",
                onClick = onSave,
                enabled = !form.saving,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            SenalButton(
                text = "Cancel",
                onClick = onDismiss,
                enabled = !form.saving,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.weight(1f),
            )
        }
        if (onDelete != null) {
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Delete move",
                onClick = onDelete,
                enabled = !form.saving,
                variant = SenalButtonVariant.Danger,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ChoiceField(
    label: String,
    value: String,
    options: List<Pair<String?, String>>,
    onSelect: (String?) -> Unit,
    enabled: Boolean,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        SenalLabel(label)
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (enabled) Paper else LightGray)
                .border(2.dp, Ink)
                .clickable(enabled = enabled) { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 14.dp),
        ) {
            Text(value, style = MaterialTheme.typography.bodyLarge, color = Ink)
        }
        if (expanded && enabled) {
            Spacer(Modifier.height(4.dp))
            Column(Modifier.fillMaxWidth().border(2.dp, Ink)) {
                options.forEach { (id, text) ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                expanded = false
                                onSelect(id)
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(text, style = MaterialTheme.typography.bodyMedium, color = Ink)
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfirmDeleteDialog(
    item: MoveItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    SenalDialog(title = "Delete move", onDismiss = onDismiss) {
        Text(
            text = "Delete ${item.counterparty ?: item.description ?: "this move"}? " +
                "It stays in the outbox until the server confirms the delete.",
            style = MaterialTheme.typography.bodyMedium,
            color = Ink,
        )
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth()) {
            SenalButton(
                text = "Delete",
                onClick = onConfirm,
                variant = SenalButtonVariant.Danger,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            SenalButton(
                text = "Cancel",
                onClick = onDismiss,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ConflictDialog(
    conflicts: List<ConflictUi>,
    onUseServer: (ConflictUi) -> Unit,
    onRetry: (ConflictUi) -> Unit,
    onDismiss: () -> Unit,
) {
    SenalDialog(title = "Conflicts", onDismiss = onDismiss) {
        Text(
            text = "Choose per change: keep the server row, or rebase the local row and retry. Nothing is merged automatically.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(12.dp))
        conflicts.forEach { conflict ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(2.dp, Signal)
                    .padding(12.dp),
            ) {
                Text(
                    text = "${conflict.entity} · ${conflict.entityId}",
                    style = MaterialTheme.typography.titleMedium,
                    color = Ink,
                )
                Spacer(Modifier.height(2.dp))
                SenalLabel(
                    "Server version ${conflict.serverVersion ?: "—"} · ${conflict.reason}",
                    color = Muted,
                )
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth()) {
                    SenalButton(
                        text = "Use server",
                        onClick = { onUseServer(conflict) },
                        variant = SenalButtonVariant.Secondary,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    SenalButton(
                        text = "Retry",
                        onClick = { onRetry(conflict) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        SenalButton(
            text = "Close",
            onClick = onDismiss,
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
