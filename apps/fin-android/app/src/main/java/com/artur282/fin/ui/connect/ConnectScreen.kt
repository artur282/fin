package com.artur282.fin.ui.connect

import com.artur282.fin.ui.components.senalContentWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import com.artur282.fin.ui.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDialog
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.rememberLocalNetworkAccess
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.settings.BackupUiState
import com.artur282.fin.ui.settings.BackupViewModel
import com.artur282.fin.ui.settings.rememberBackupExportAction
import com.artur282.fin.ui.theme.Gray
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.Signal

/** Settings > Connect to a server (S10), with the backup guard (S8). */
@Composable
fun ConnectScreen(
    viewModel: ConnectViewModel,
    onBack: () -> Unit,
    backup: BackupViewModel? = null,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val backupState = if (backup != null) {
        backup.state.collectAsStateWithLifecycle().value
    } else {
        BackupUiState()
    }
    val exportBackup = rememberBackupExportAction(backup)
    val requireLocalNetwork = rememberLocalNetworkAccess()
    val submit = {
        requireLocalNetwork(
            state.baseUrl,
            { viewModel.submit() },
            { viewModel.onLocalNetworkDenied() },
        )
    }

    Column(
        modifier = modifier
            .senalContentWidth()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(
            title = "Connect to a server",
            subtitle = "Upload this ledger, then sync",
            onBack = onBack,
        )
        Spacer(Modifier.height(16.dp))

        SenalCard {
            Text(
                text = "Fin signs in first, then checks the server account is empty. Only then " +
                    "does it upload the ledger on this device. A failure leaves everything here " +
                    "untouched.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
            Spacer(Modifier.height(16.dp))

            SenalTextField(
                value = state.baseUrl,
                onValueChange = viewModel::onBaseUrlChange,
                label = "API base URL",
                placeholder = "https://fin.example.com",
                keyboardType = KeyboardType.Uri,
                enabled = !state.submitting,
            )
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = state.email,
                onValueChange = viewModel::onEmailChange,
                label = "Email",
                placeholder = "you@example.com",
                keyboardType = KeyboardType.Email,
                enabled = !state.submitting,
            )
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = state.password,
                onValueChange = viewModel::onPasswordChange,
                label = "Password",
                isPassword = true,
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
                enabled = !state.submitting,
                onSubmit = submit,
            )

            state.error?.let { message ->
                Spacer(Modifier.height(12.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Signal,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (!state.requestId.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    SenalLabel("Ref ${state.requestId}", color = Gray)
                }
            }

            Spacer(Modifier.height(20.dp))
            SenalButton(
                text = if (state.submitting) "Connecting" else "Connect",
                onClick = submit,
                enabled = !state.submitting,
                modifier = Modifier.fillMaxWidth().busyLiveRegion(state.submitting),
            )
        }
    }

    if (state.serverHasData) {
        SenalDialog(title = "Server has data", onDismiss = viewModel::cancelServerData) {
            Text(
                text = "This account already has financial data. Fin never uploads the ledger " +
                    "from this device into a non-empty account.",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Use server data deletes the ledger on this device and replaces it with " +
                    "the server's. This cannot be undone.",
                style = MaterialTheme.typography.bodyMedium,
                color = Signal,
            )
            Spacer(Modifier.height(16.dp))
            if (backup != null) {
                Text(
                    text = "Export the ledger on this device first if you want a copy. " +
                        "The backup file is plaintext.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
                backupState.notice?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = Positive,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                backupState.error?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = Signal,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                Spacer(Modifier.height(8.dp))
                SenalButton(
                    text = "Export backup",
                    onClick = exportBackup,
                    enabled = !state.submitting && !backupState.busy,
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(20.dp))
            SenalButton(
                text = "Use server data",
                onClick = viewModel::useServerData,
                enabled = !state.submitting,
                variant = SenalButtonVariant.Danger,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Cancel",
                onClick = viewModel::cancelServerData,
                enabled = !state.submitting,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private fun Modifier.busyLiveRegion(busy: Boolean): Modifier =
    if (busy) semantics { liveRegion = LiveRegionMode.Polite } else this