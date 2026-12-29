package com.artur282.fin.ui.settings

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artur282.fin.data.update.UpdateManager
import com.artur282.fin.data.update.UpdatePhase
import com.artur282.fin.data.update.UpdateUiState
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.Signal

/** Updates card: release check, download progress and the system installer handoff. */
@Composable
internal fun SettingsUpdatesSection(
    updates: UpdateManager,
    update: UpdateUiState,
    canInstallPackages: Boolean,
) {
    val context = LocalContext.current
    SenalCard(background = LightGray) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SenalSectionTitle("Updates")
            SenalLabel(
                updatePhaseLabel(update.phase),
                color = if (update.phase == UpdatePhase.ERROR) Signal else Muted,
            )
        }
        Spacer(Modifier.height(4.dp))
        SenalKeyValueRow(label = "Current", value = update.currentVersion)
        update.availableVersion?.let { version ->
            SenalDivider()
            SenalKeyValueRow(
                label = "Available",
                value = "v$version",
                valueColor = Signal,
            )
        }
        if (update.phase == UpdatePhase.DOWNLOADING) {
            Spacer(Modifier.height(8.dp))
            UpdateProgressBar(update)
        }
        update.error?.let { message ->
            Spacer(Modifier.height(4.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = Signal,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SenalButton(
                text = "Check now",
                onClick = updates::checkNow,
                enabled = update.phase != UpdatePhase.CHECKING &&
                    update.phase != UpdatePhase.DOWNLOADING,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.weight(1f),
            )
            when {
                update.phase == UpdatePhase.READY && !canInstallPackages -> SenalButton(
                    text = "Allow installs",
                    onClick = { openUnknownSourcesSettings(context, updates) },
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.weight(1f),
                )

                update.phase == UpdatePhase.READY -> SenalButton(
                    text = "Install",
                    onClick = { launchInstaller(context, updates) },
                    modifier = Modifier.weight(1f),
                )

                // A failed download keeps the available version so it can
                // be retried without checking GitHub again.
                update.availableVersion != null &&
                    (update.phase == UpdatePhase.AVAILABLE ||
                        update.phase == UpdatePhase.ERROR) -> SenalButton(
                    text = "Download",
                    onClick = updates::downloadAndVerify,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Updates come from the public GitHub release, are checked against its SHA-256 and are handed to Android's package installer. Fin never installs silently; Android asks you to allow installs from Fin.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
    }
}

@Composable
private fun UpdateProgressBar(update: UpdateUiState) {
    val fraction = update.totalBytes
        ?.takeIf { it > 0 }
        ?.let { (update.downloadedBytes.toFloat() / it).coerceIn(0f, 1f) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(Paper)
            .semantics {
                if (fraction != null) {
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                }
            },
    ) {
        if (fraction != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(2.dp)
                    .background(Signal),
            )
        }
    }
    Spacer(Modifier.height(4.dp))
    SenalLabel(
        if (fraction != null) {
            "${(fraction * 100).toInt()}% · ${formatBytes(update.downloadedBytes)} of " +
                formatBytes(update.totalBytes)
        } else {
            "Downloading ${formatBytes(update.downloadedBytes)}"
        },
    )
}

/**
 * Hands the verified APK to the system installer. The user still confirms the
 * install and Android still enforces the unknown-sources permission.
 */
private fun launchInstaller(context: Context, updates: UpdateManager) {
    val apkPath = updates.state.value.apkPath
    val intent = apkPath?.let(updates::installIntent)
    if (intent == null) {
        updates.reportInstallFailure("The downloaded update is missing. Download it again.")
        return
    }
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        updates.reportInstallFailure("No package installer is available on this device.")
    } catch (e: Exception) {
        updates.reportInstallFailure(e.message ?: "Cannot open the package installer")
    }
}

private fun openUnknownSourcesSettings(context: Context, updates: UpdateManager) {
    try {
        context.startActivity(updates.unknownSourcesIntent())
    } catch (e: ActivityNotFoundException) {
        updates.reportInstallFailure("Android settings are not available on this device.")
    }
}
