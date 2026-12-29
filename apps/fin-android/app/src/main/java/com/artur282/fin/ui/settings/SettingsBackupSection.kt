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
import com.artur282.fin.data.local.LocalBackupFormat
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.Signal

/** Local-only backup card: optional passphrases, export and restore actions. */
@Composable
internal fun SettingsBackupSection(
    backup: BackupViewModel,
    state: BackupUiState,
    exportPassphrase: String,
    onExportPassphraseChange: (String) -> Unit,
    restorePassphrase: String,
    onRestorePassphraseChange: (String) -> Unit,
    onExport: () -> Unit,
    onRestore: () -> Unit,
) {
    SenalCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SenalSectionTitle("Backup")
            SenalLabel("Local only", color = Muted)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "A backup is a JSON file with this ledger. Leave the passphrase " +
                "empty for a plaintext v1 file, or set one to encrypt it as v2 " +
                "(AES-256-GCM). Android and desktop restore the same file. A lost " +
                "passphrase cannot be recovered.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(8.dp))
        SenalKeyValueRow(label = "Format", value = "fin-local-backup v1 / v2")
        SenalDivider()
        SenalKeyValueRow(label = "File", value = backup.suggestedFileName())
        SenalDivider()
        SenalKeyValueRow(label = "Size limit", value = LocalBackupFormat.MAX_SIZE_LABEL)
        Spacer(Modifier.height(12.dp))
        SenalTextField(
            value = exportPassphrase,
            onValueChange = onExportPassphraseChange,
            label = "Export passphrase (optional)",
            placeholder = "Leave empty for plaintext v1",
            isPassword = true,
            enabled = !state.busy,
        )
        Spacer(Modifier.height(8.dp))
        SenalTextField(
            value = restorePassphrase,
            onValueChange = onRestorePassphraseChange,
            label = "Restore passphrase (optional)",
            placeholder = "Only for encrypted v2 files",
            isPassword = true,
            enabled = !state.busy,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "The passphrase is not stored. Encrypted backups need it to " +
                "restore; if you lose it, the backup cannot be recovered.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SenalButton(
                text = "Export backup",
                onClick = onExport,
                enabled = !state.busy,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.weight(1f),
            )
            SenalButton(
                text = "Restore backup",
                onClick = onRestore,
                enabled = !state.busy,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.weight(1f),
            )
        }
        state.notice?.let { message ->
            Spacer(Modifier.height(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = Positive,
            )
        }
        state.error?.let { message ->
            Spacer(Modifier.height(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = Signal,
            )
        }
    }
}
