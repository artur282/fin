package com.artur282.fin.ui.settings

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalField
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.sync.SyncStatusViewModel
import com.artur282.fin.ui.sync.formatSyncTime
import com.artur282.fin.ui.theme.Gray
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Signal

@Composable
fun SettingsScreen(
    email: String?,
    baseUrl: String,
    versionName: String,
    onSignOut: () -> Unit,
    syncStatus: SyncStatusViewModel,
    modifier: Modifier = Modifier,
) {
    val sync by syncStatus.state.collectAsStateWithLifecycle()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(title = "Settings", subtitle = "Account and app")
        Spacer(Modifier.height(16.dp))

        SenalCard {
            SenalSectionTitle("Session")
            Spacer(Modifier.height(4.dp))
            SenalField(label = "Email", value = email ?: "Not stored on this device")
            SenalDivider()
            SenalField(label = "API base URL", value = baseUrl)
            Spacer(Modifier.height(16.dp))
            SenalButton(
                text = "Sign out",
                onClick = onSignOut,
                variant = SenalButtonVariant.Danger,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(16.dp))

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
        Spacer(Modifier.height(16.dp))

        SenalCard(background = LightGray) {
            SenalSectionTitle("About")
            Spacer(Modifier.height(4.dp))
            SenalKeyValueRow(label = "App", value = "Fin Android $versionName")
            SenalDivider()
            SenalKeyValueRow(label = "Tokens", value = "Encrypted prefs")
            SenalDivider()
            SenalKeyValueRow(label = "Ledger", value = "Room · fin.db")
            SenalDivider()
            SenalKeyValueRow(label = "Offline", value = "Outbox + background sync")
            SenalDivider()
            SenalField(
                label = "Design",
                value = "Señal: paper, ink and one signal red. Zero radius, 2 dp borders, no shadows.",
            )
        }
        Spacer(Modifier.height(16.dp))

        Text(
            text = "Moves read and write the on-device ledger. Background and manual sync exchange changes with the server; unresolved conflicts stay visible until you choose a side.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(24.dp))
        SenalLabel("Archivo · SIL Open Font License", color = Gray)
        Spacer(Modifier.height(32.dp))
    }
}
