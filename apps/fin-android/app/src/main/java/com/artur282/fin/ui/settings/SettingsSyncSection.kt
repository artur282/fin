package com.artur282.fin.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.sync.SyncStatusUiState
import com.artur282.fin.ui.sync.SyncStatusViewModel
import com.artur282.fin.ui.sync.formatSyncTime
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Signal

/** Server-mode sync card: status summary and manual sync action. */
@Composable
internal fun SettingsSyncSection(
    syncStatus: SyncStatusViewModel,
    sync: SyncStatusUiState,
) {
    SenalCard(background = LightGray) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SenalSectionTitle("Sync")
            SenalLabel(
                when {
                    sync.busy -> "Syncing"
                    !sync.bootstrapDone -> "First sync pending"
                    else -> "Idle"
                },
                color = Muted,
            )
        }
        Spacer(Modifier.height(4.dp))
        SenalKeyValueRow(label = "Last sync", value = formatSyncTime(sync.lastSyncAt))
        SenalDivider()
        SenalKeyValueRow(label = "Pending", value = sync.pendingCount.toString())
        SenalDivider()
        SenalKeyValueRow(
            label = "Conflicts",
            value = sync.conflicts.size.toString(),
            valueColor = if (sync.conflicts.isEmpty()) Ink else Signal,
        )
        // The persisted error outlives the process; a fresh transient
        // message from this session wins so it is never shown twice.
        (sync.error ?: sync.lastError)?.let { message ->
            Spacer(Modifier.height(4.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = Signal,
            )
        }
        Spacer(Modifier.height(12.dp))
        SenalButton(
            text = if (sync.busy) "Syncing" else "Sync now",
            onClick = syncStatus::syncNow,
            enabled = !sync.busy,
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
