package com.artur282.fin.ui.moves

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import com.artur282.fin.ui.components.SenalMonogram
import com.artur282.fin.ui.components.SenalSkeleton
import com.artur282.fin.ui.components.SenalMicroButton
import com.artur282.fin.ui.components.SenalMoney
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.senalContentWidth
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.i18n.translateUiText
import com.artur282.fin.ui.sync.ConflictUi
import com.artur282.fin.ui.sync.SyncStatusUiState
import com.artur282.fin.ui.sync.SyncStatusViewModel
import com.artur282.fin.ui.sync.formatSyncTime
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.PositiveSoft
import com.artur282.fin.ui.theme.Signal
import com.artur282.fin.ui.theme.Warning

@Composable
fun MovesScreen(
    viewModel: MovesViewModel,
    /** Null in local mode: there is no server, so the sync surface is hidden. */
    syncStatus: SyncStatusViewModel?,
    onOpenMove: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val sync = syncStatus?.state?.collectAsStateWithLifecycle()?.value
    var showConflicts by rememberSaveable { mutableStateOf(false) }
    val groupedMoves = remember(state.items) { groupMovesByDate(state.items) }

    Box(modifier = modifier.senalContentWidth()) {
        // The ledger is a LazyColumn: day cards compose only when visible and
        // a new day animates in with animateItem().
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp),
        ) {
            item(key = "header") {
                Spacer(Modifier.height(16.dp))
                SenalPageHeader(
                    title = "Moves",
                    subtitle = if (syncStatus == null) "Local ledger" else "Offline ledger",
                    onRefresh = syncStatus?.let { status -> { status.syncNow() } },
                    refreshing = sync?.busy == true,
                )
                Spacer(Modifier.height(16.dp))
            }

            if (syncStatus != null && sync != null) {
                item(key = "sync-card") {
                    SyncCard(sync) { syncStatus.syncNow() }
                    Spacer(Modifier.height(12.dp))
                }

                if (sync.conflicts.isNotEmpty()) {
                    item(key = "conflict-banner") {
                        ConflictBanner(count = sync.conflicts.size) { showConflicts = true }
                        Spacer(Modifier.height(12.dp))
                    }
                }

                sync.error?.let { message ->
                    item(key = "sync-error") {
                        SenalErrorCard(
                            message = message,
                            onRetry = {
                                syncStatus.clearMessage()
                                syncStatus.syncNow()
                            },
                        )
                        Spacer(Modifier.height(12.dp))
                    }
                }
                sync.message?.let { message ->
                    item(key = "sync-message") {
                        NoticeCard(message) { syncStatus.clearMessage() }
                        Spacer(Modifier.height(12.dp))
                    }
                }
            }
            state.error?.let { message ->
                item(key = "error") {
                    SenalErrorCard(message = message)
                    Spacer(Modifier.height(4.dp))
                    SenalMicroButton(text = "Dismiss", onClick = viewModel::clearNotice)
                    Spacer(Modifier.height(12.dp))
                }
            }
            state.notice?.let { message ->
                item(key = "notice") {
                    NoticeCard(message) { viewModel.clearNotice() }
                    Spacer(Modifier.height(12.dp))
                }
            }

            item(key = "new-transfer") {
                SenalButton(
                    text = "New transfer",
                    onClick = viewModel::openTransfer,
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
            }

            when {
                state.loading && state.items.isEmpty() -> {
                    item(key = "loading") {
                        SenalCard { SenalSkeleton("Loading moves") }
                        Spacer(Modifier.height(16.dp))
                    }
                }
                state.items.isEmpty() -> {
                    item(key = "empty") {
                        SenalCard { SenalEmptyState("No moves yet") }
                        Spacer(Modifier.height(16.dp))
                    }
                }
                else -> {
                    groupedMoves.forEach { group ->
                        item(key = "day-${group.date}") {
                            val net = dayNetMinor(group.items)
                            val currency = group.items.firstOrNull()?.currency.orEmpty()
                            SenalSectionHeader(
                                title = group.date,
                                trailing = Money.signed(net, currency),
                                trailingColor = when {
                                    net < 0 -> Signal
                                    net > 0 -> Positive
                                    else -> Muted
                                },
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                        item(key = "card-${group.date}") {
                            SenalCard(
                                contentPadding = PaddingValues(0.dp),
                                modifier = Modifier.animateItem(),
                            ) {
                                group.items.forEachIndexed { index, item ->
                                    if (index > 0) SenalDivider()
                                    MoveRow(item, showPending = syncStatus != null) {
                                        onOpenMove(item.id)
                                    }
                                }
                            }
                        }
                        item(key = "gap-${group.date}") { Spacer(Modifier.height(16.dp)) }
                    }
                }
            }

            item(key = "footer") {
                SenalLabel("Ledger stored on this device · fin.db", color = Muted)
                Spacer(Modifier.height(112.dp))
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Paper),
        ) {
            Box(Modifier.fillMaxWidth().height(2.dp).background(Ink))
            Box(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                SenalButton(
                    text = "New move",
                    onClick = viewModel::openCreate,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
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

    state.transferForm?.let { form ->
        TransferFormDialog(
            form = form,
            accounts = state.accounts,
            onFromAccountChange = viewModel::onTransferFromAccountChange,
            onToAccountChange = viewModel::onTransferToAccountChange,
            onDateChange = viewModel::onTransferDateChange,
            onAmountChange = viewModel::onTransferAmountChange,
            onToAmountChange = viewModel::onTransferToAmountChange,
            onDescriptionChange = viewModel::onTransferDescriptionChange,
            onNotesChange = viewModel::onTransferNotesChange,
            onSave = viewModel::saveTransfer,
            onDismiss = viewModel::dismissTransfer,
        )
    }

    state.deleteCandidate?.let { item ->
        ConfirmDeleteDialog(
            item = item,
            showSync = syncStatus != null,
            onConfirm = viewModel::confirmDelete,
            onDismiss = viewModel::dismissDelete,
        )
    }

    LaunchedEffect(showConflicts, sync?.conflicts?.size) {
        if (showConflicts && sync?.conflicts.isNullOrEmpty()) showConflicts = false
    }

    if (showConflicts && syncStatus != null) {
        ConflictDialog(
            conflicts = sync?.conflicts.orEmpty(),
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
            SenalLabel(
                if (count == 1) "1 conflict needs a decision" else "$count conflicts need a decision",
                color = Signal,
            )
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
private fun MoveRow(item: MoveItem, showPending: Boolean, onClick: () -> Unit) {
    val isTransfer = item.transferId != null
    val title = item.counterparty ?: item.description ?: if (isTransfer) "Transfer" else "Move"
    val details = buildList {
        add(item.accountName)
        if (!isTransfer) item.categoryName?.let { add(it) }
    }.joinToString(" · ")
    val tone = moveAmountTone(item.amountMinor)
    val amountColor = when (tone) {
        MoveAmountTone.Expense -> Signal
        MoveAmountTone.Income -> Positive
    }
    val badge = moveBadgeText(
        categoryName = item.categoryName?.let { translateUiText(it) },
        counterparty = item.counterparty?.let { translateUiText(it) },
        transfer = isTransfer,
        amountMinor = item.amountMinor,
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .semantics(mergeDescendants = true) {}
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SenalMonogram(
            text = badge,
            background = if (tone == MoveAmountTone.Income) PositiveSoft else LightGray,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = Ink,
                    modifier = Modifier.weight(1f),
                )
                if (isTransfer) {
                    Spacer(Modifier.width(8.dp))
                    TransferBadge()
                }
            }
            Spacer(Modifier.height(2.dp))
            SenalLabel(details, color = Muted)
            when {
                item.conflict -> {
                    Spacer(Modifier.height(4.dp))
                    SenalLabel("Conflict · resolve before editing", color = Signal)
                }
                item.pending && showPending -> {
                    Spacer(Modifier.height(4.dp))
                    SenalLabel("Pending sync", color = Warning)
                }
            }
        }
        SenalMoney(
            text = Money.signed(item.amountMinor, item.currency),
            color = amountColor,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = "›",
            style = MaterialTheme.typography.titleMedium,
            color = Muted,
            modifier = Modifier.clearAndSetSemantics {},
        )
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
