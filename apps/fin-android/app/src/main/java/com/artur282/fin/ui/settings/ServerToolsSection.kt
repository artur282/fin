package com.artur282.fin.ui.settings

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.data.api.DeviceDto
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDialog
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalEmptyState
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalMicroButton
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.Signal
import java.io.IOException

/**
 * S5/S6: server-only Settings cards. Export downloads the full server account
 * document through the system file picker; Devices lists sessions and revokes
 * them after confirmation.
 */
@Composable
fun ServerToolsSection(
    exportViewModel: ServerExportViewModel,
    devicesViewModel: DevicesViewModel,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        ServerExportCard(exportViewModel)
        Spacer(Modifier.height(16.dp))
        DevicesCard(devicesViewModel)
    }
}

@Composable
private fun ServerExportCard(viewModel: ServerExportViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val fileName = viewModel.suggestedFileName()
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        viewModel.exportTo {
            context.contentResolver.openOutputStream(uri, "wt")
                ?: throw IOException(ServerExportViewModel.EXPORT_FAILED)
        }
    }
    val launchExport = {
        try {
            launcher.launch(fileName)
        } catch (e: ActivityNotFoundException) {
            viewModel.reportFailure(e.message)
        }
    }

    SenalCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SenalSectionTitle("Server data")
            SenalLabel("JSON", color = Muted)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Download a full copy of the data stored on this server as a JSON file.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(8.dp))
        SenalKeyValueRow(label = "File", value = fileName)
        Spacer(Modifier.height(12.dp))
        SenalButton(
            text = if (state.busy) "Exporting" else "Export server data",
            onClick = launchExport,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        )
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

@Composable
private fun DevicesCard(viewModel: DevicesViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var pendingRevoke by remember { mutableStateOf<DeviceDto?>(null) }

    LaunchedEffect(viewModel) { viewModel.load() }

    SenalCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SenalSectionTitle("Devices")
            SenalLabel(
                when {
                    state.loading -> "Loading"
                    state.devices.size == 1 -> "1 device"
                    else -> "${state.devices.size} devices"
                },
                color = Muted,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Devices signed in to this account. Revoking a device signs it out and " +
                "invalidates its session.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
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
        Spacer(Modifier.height(10.dp))
        SenalDivider()
        if (state.devices.isEmpty()) {
            SenalEmptyState(if (state.loading) "Loading devices" else "No devices")
        } else {
            state.devices.forEachIndexed { index, device ->
                if (index > 0) SenalDivider()
                DeviceRow(
                    device = device,
                    isCurrent = viewModel.isCurrent(device),
                    revoking = state.busyId == device.id,
                    enabled = state.busyId == null && device.revokedAt == null,
                    onRevoke = { pendingRevoke = device },
                )
            }
        }
    }

    val target = pendingRevoke
    if (target != null) {
        val isCurrent = viewModel.isCurrent(target)
        SenalDialog(
            title = "Revoke device?",
            onDismiss = { if (state.busyId == null) pendingRevoke = null },
        ) {
            Text(
                text = if (isCurrent) {
                    "Revoke \"${target.name}\"? This is the device you are using. " +
                        "You will be signed out and the stored server session will be cleared."
                } else {
                    "Revoke \"${target.name}\"? That device will be signed out and must " +
                        "sign in again."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = Ink,
            )
            Spacer(Modifier.height(20.dp))
            SenalButton(
                text = "Revoke device",
                onClick = {
                    pendingRevoke = null
                    viewModel.revokeDevice(target)
                },
                enabled = state.busyId == null,
                variant = SenalButtonVariant.Danger,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Cancel",
                onClick = { pendingRevoke = null },
                enabled = state.busyId == null,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun DeviceRow(
    device: DeviceDto,
    isCurrent: Boolean,
    revoking: Boolean,
    enabled: Boolean,
    onRevoke: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = device.name.ifBlank { "Unnamed device" },
                style = MaterialTheme.typography.titleMedium,
                color = if (device.revokedAt != null) Muted else Ink,
            )
            if (isCurrent || device.revokedAt != null) {
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isCurrent) SenalLabel("Current device", color = Positive)
                    if (device.revokedAt != null) SenalLabel("Revoked", color = Signal)
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = device.platform.ifBlank { "unknown" },
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
            Spacer(Modifier.height(2.dp))
            SenalLabel("Created ${formatDeviceDate(device.createdAt)}", color = Muted)
            SenalLabel("Last seen ${formatDeviceDate(device.lastSeenAt)}", color = Muted)
        }
        SenalMicroButton(
            text = if (revoking) "Revoking" else "Revoke",
            onClick = onRevoke,
            enabled = enabled,
        )
    }
}

private fun formatDeviceDate(raw: String?): String {
    if (raw.isNullOrBlank()) return "unknown"
    return raw.replace("T", " ")
        .substringBefore(".")
        .removeSuffix("Z")
        .removeSuffix("+00:00")
}
