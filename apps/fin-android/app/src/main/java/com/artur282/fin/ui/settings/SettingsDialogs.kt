package com.artur282.fin.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artur282.fin.data.local.summary
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalDialog
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Signal

/** Destructive confirmation shown after a backup file has been validated. */
@Composable
internal fun BackupRestoreDialog(
    preview: BackupPreview,
    busy: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    SenalDialog(title = "Replace this ledger?", onDismiss = onDismiss) {
        Text(
            text = "This file holds ${preview.counts.summary()}. Restoring replaces the " +
                "ledger on this device, clears pending changes and conflicts and queues " +
                "every restored row for upload. This cannot be undone.",
            style = MaterialTheme.typography.bodyMedium,
            color = Ink,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = "Exported ${preview.exportedAt} with Fin ${preview.appVersion}. " +
                (if (preview.encrypted) "The file is encrypted." else "The file is plaintext."),
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(20.dp))
        SenalButton(
            text = "Replace ledger",
            onClick = onConfirm,
            enabled = !busy,
            variant = SenalButtonVariant.Danger,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        SenalButton(
            text = "Cancel",
            onClick = onDismiss,
            enabled = !busy,
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun LanguageDialog(
    current: String,
    onDismiss: () -> Unit,
    onSave: (String) -> String?,
) {
    var draft by remember(current) { mutableStateOf(if (current == "es") "es" else "en") }
    var error by remember(current) { mutableStateOf<String?>(null) }

    SenalDialog(title = "Preferred language", onDismiss = onDismiss) {
        Text(
            text = "Used for the whole interface and AI answers.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(12.dp))
        SettingsChoiceField(
            label = "Preferred language",
            value = if (draft == "es") "Español" else "English",
            options = listOf("en" to "English", "es" to "Español"),
            onSelect = { value ->
                if (value != null) {
                    draft = value
                    error = null
                }
            },
            enabled = true,
        )
        error?.let { message ->
            Spacer(Modifier.height(8.dp))
            Text(text = message, style = MaterialTheme.typography.bodyMedium, color = Signal)
        }
        Spacer(Modifier.height(16.dp))
        SenalButton(
            text = "Save",
            onClick = { error = onSave(draft) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        SenalButton(
            text = "Cancel",
            onClick = onDismiss,
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun BaseCurrencyDialog(
    current: String,
    onDismiss: () -> Unit,
    onSave: (String) -> String?,
) {
    var draft by remember(current) { mutableStateOf(current) }
    var error by remember(current) { mutableStateOf<String?>(null) }

    SenalDialog(title = "Default currency", onDismiss = onDismiss) {
        Text(
            text = "Used for reports and new accounts. It is never fixed: each account or expense can use " +
                "another currency; add FX rates below to convert foreign rows into it.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(12.dp))
        SenalTextField(
            value = draft,
            onValueChange = {
                draft = it
                error = null
            },
            label = "Default currency",
            placeholder = "USD, EUR or USDC",
        )
        error?.let { message ->
            Spacer(Modifier.height(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = Signal,
            )
        }
        Spacer(Modifier.height(16.dp))
        SenalButton(
            text = "Save",
            onClick = { error = onSave(draft) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        SenalButton(
            text = "Cancel",
            onClick = onDismiss,
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
