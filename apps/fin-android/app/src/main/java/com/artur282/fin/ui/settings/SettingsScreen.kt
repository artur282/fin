package com.artur282.fin.ui.settings

import com.artur282.fin.ui.components.senalContentWidth
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import com.artur282.fin.ui.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.data.local.LocalBackupFormat
import com.artur282.fin.data.local.summary
import com.artur282.fin.data.update.UpdateManager
import com.artur282.fin.data.update.UpdatePhase
import com.artur282.fin.data.update.UpdateUiState
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDialog
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalField
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.sync.SyncStatusViewModel
import com.artur282.fin.ui.sync.formatSyncTime
import com.artur282.fin.ui.theme.Gray
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.Signal
import java.util.Locale

@Composable
fun SettingsScreen(
    email: String?,
    baseUrl: String,
    onSignOut: () -> Unit,
    syncStatus: SyncStatusViewModel?,
    updates: UpdateManager,
    backup: BackupViewModel? = null,
    fxRates: FxRatesViewModel? = null,
    modifier: Modifier = Modifier,
    localProfile: LocalProfile? = null,
    onChangeBaseCurrency: (String) -> String? = { null },
    onChangeLanguage: (String) -> String? = { null },
    onReplayOnboarding: () -> Unit = {},
    preferences: PreferencesViewModel? = null,
    onConnectServer: () -> Unit = {},
    serverToolsContent: (@Composable () -> Unit)? = null,
) {
    val syncState = syncStatus?.state?.collectAsStateWithLifecycle()
    val sync = syncState?.value
    val update by updates.state.collectAsStateWithLifecycle()
    val backupState = if (backup != null) {
        backup.state.collectAsStateWithLifecycle().value
    } else {
        BackupUiState()
    }
    var exportPassphrase by remember { mutableStateOf("") }
    var restorePassphrase by remember { mutableStateOf("") }
    val exportBackup = rememberBackupExportAction(backup, exportPassphrase)
    val pickBackup = rememberBackupRestoreAction(backup, restorePassphrase)
    val context = LocalContext.current
    val preferenceState = preferences?.state?.collectAsStateWithLifecycle()?.value
    var showCurrencyDialog by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }

    // Do not keep a typed passphrase in the fields after the flow succeeds.
    LaunchedEffect(backupState.notice) {
        val notice = backupState.notice ?: return@LaunchedEffect
        if (notice.startsWith("Backup written")) exportPassphrase = ""
        if (notice.startsWith("Ledger restored")) restorePassphrase = ""
    }

    // The unknown-sources grant happens in system Settings, so re-read it when
    // the user comes back instead of trusting the value captured at compose time.
    val lifecycleOwner = LocalLifecycleOwner.current
    var canInstallPackages by remember { mutableStateOf(updates.canInstallPackages()) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canInstallPackages = updates.canInstallPackages()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = modifier
            .senalContentWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(
            title = "Settings",
            subtitle = if (localProfile != null) "Local profile and app" else "Account and app",
        )
        Spacer(Modifier.height(16.dp))

        if (localProfile != null) {
            SenalCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SenalSectionTitle("Local profile")
                    SenalLabel("On this device", color = Muted)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "No server and no tokens. The ledger lives in Room on this device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
                Spacer(Modifier.height(8.dp))
                SenalField(label = "Profile id", value = localProfile.profileId)
                SenalDivider()
                SenalKeyValueRow(
                    label = "Preferred language",
                    value = if (localProfile.preferredLanguage == "es") "Español" else "English",
                )
                SenalDivider()
                SenalKeyValueRow(label = "Default currency", value = localProfile.baseCurrency)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Default currency is used for reports and new accounts. It is never fixed: " +
                        "each account or expense can use another currency.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
                Spacer(Modifier.height(12.dp))
                SenalButton(
                    text = "Change default currency",
                    onClick = { showCurrencyDialog = true },
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                SenalButton(
                    text = "Change preferred language",
                    onClick = { showLanguageDialog = true },
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                SenalButton(
                    text = "Run setup tour",
                    onClick = onReplayOnboarding,
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
                SenalButton(
                    text = "Connect to a server",
                    onClick = onConnectServer,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Uploads this ledger to an empty server account. A server that " +
                        "already has data is never overwritten.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
                Spacer(Modifier.height(16.dp))
                SenalButton(
                    text = "Sign out",
                    onClick = onSignOut,
                    variant = SenalButtonVariant.Danger,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Signing out keeps the ledger on this device. Use on this device " +
                        "opens it again.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
            }
        } else {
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
        }
        Spacer(Modifier.height(16.dp))

        if (preferences != null && preferenceState != null && localProfile == null) {
            SenalCard {
                SenalSectionTitle("Preferences")
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Language is used for AI answers; default currency is used for reports and " +
                        "new accounts. It is never fixed: each account or expense can use another currency.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
                Spacer(Modifier.height(12.dp))
                ChoiceFieldForSettings(
                    label = "Preferred language",
                    value = if (preferenceState.language == "es") "Español" else "English",
                    options = listOf("en" to "English", "es" to "Español"),
                    onSelect = { value -> if (value != null) preferences.onLanguageChange(value) },
                    enabled = !preferenceState.saving,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Used for the whole interface and AI answers.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
                Spacer(Modifier.height(12.dp))
                SenalTextField(
                    value = preferenceState.currency,
                    onValueChange = preferences::onCurrencyChange,
                    label = "Default currency",
                    placeholder = "USD, EUR or USDC",
                    enabled = !preferenceState.saving,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "3-10 character code. Only a default; each expense can use another currency.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
                preferenceState.error?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(text = message, style = MaterialTheme.typography.bodyMedium, color = Signal)
                }
                preferenceState.notice?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(text = message, style = MaterialTheme.typography.bodyMedium, color = Positive)
                }
                Spacer(Modifier.height(12.dp))
                SenalButton(
                    text = if (preferenceState.saving) "Saving" else "Save preferences",
                    onClick = preferences::save,
                    enabled = !preferenceState.saving,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                SenalButton(
                    text = "Run setup tour",
                    onClick = onReplayOnboarding,
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(16.dp))
        }

        if (fxRates != null) {
            FxRatesCard(fxRates, showPending = localProfile == null)
            Spacer(Modifier.height(16.dp))
        }

        if (localProfile == null && serverToolsContent != null) {
            serverToolsContent()
            Spacer(Modifier.height(16.dp))
        }

        if (localProfile != null && backup != null) {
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
                    onValueChange = { exportPassphrase = it },
                    label = "Export passphrase (optional)",
                    placeholder = "Leave empty for plaintext v1",
                    isPassword = true,
                    enabled = !backupState.busy,
                )
                Spacer(Modifier.height(8.dp))
                SenalTextField(
                    value = restorePassphrase,
                    onValueChange = { restorePassphrase = it },
                    label = "Restore passphrase (optional)",
                    placeholder = "Only for encrypted v2 files",
                    isPassword = true,
                    enabled = !backupState.busy,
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
                        onClick = exportBackup,
                        enabled = !backupState.busy,
                        variant = SenalButtonVariant.Secondary,
                        modifier = Modifier.weight(1f),
                    )
                    SenalButton(
                        text = "Restore backup",
                        onClick = pickBackup,
                        enabled = !backupState.busy,
                        variant = SenalButtonVariant.Secondary,
                        modifier = Modifier.weight(1f),
                    )
                }
                backupState.notice?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = Positive,
                    )
                }
                backupState.error?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = Signal,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        if (syncStatus != null && sync != null) {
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
        }

        SenalCard(background = LightGray) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SenalSectionTitle("Updates")
                SenalLabel(
                    updatePhaseLabel(update),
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
        Spacer(Modifier.height(16.dp))

        SenalCard(background = LightGray) {
            SenalSectionTitle("About")
            Spacer(Modifier.height(4.dp))
            SenalKeyValueRow(label = "App", value = "Fin Android ${update.currentVersion}")
            SenalDivider()
            SenalKeyValueRow(
                label = "Tokens",
                value = if (localProfile != null) "None in local mode" else "Encrypted prefs",
            )
            SenalDivider()
            SenalKeyValueRow(label = "Ledger", value = "Room · fin.db")
            SenalDivider()
            SenalKeyValueRow(
                label = "Offline",
                value = if (localProfile != null) "Room + outbox" else "Outbox + background sync",
            )
            SenalDivider()
            SenalField(
                label = "Design",
                value = "Señal: paper, ink and one signal red. Zero radius, 2 dp borders, no shadows.",
            )
        }
        Spacer(Modifier.height(16.dp))

        Text(
            text = if (localProfile != null) {
                "Everything on these screens comes from the ledger on this device. Connect a " +
                    "server to back it up or to share it with another device."
            } else {
                "Moves read and write the on-device ledger. Background and manual sync exchange " +
                    "changes with the server; unresolved conflicts stay visible until you choose " +
                    "a side."
            },
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(24.dp))
        SenalLabel("Archivo · SIL Open Font License", color = Gray)
        Spacer(Modifier.height(32.dp))
    }

    val preview = backupState.preview
    if (preview != null && backup != null) {
        SenalDialog(title = "Replace this ledger?", onDismiss = backup::cancelRestore) {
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
                onClick = backup::restore,
                enabled = !backupState.busy,
                variant = SenalButtonVariant.Danger,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Cancel",
                onClick = backup::cancelRestore,
                enabled = !backupState.busy,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (showCurrencyDialog && localProfile != null) {
        BaseCurrencyDialog(
            current = localProfile.baseCurrency,
            onDismiss = { showCurrencyDialog = false },
            onSave = { raw ->
                val failure = onChangeBaseCurrency(raw)
                if (failure == null) showCurrencyDialog = false
                failure
            },
        )
    }

    if (showLanguageDialog && localProfile != null) {
        LanguageDialog(
            current = localProfile.preferredLanguage,
            onDismiss = { showLanguageDialog = false },
            onSave = { raw ->
                val failure = onChangeLanguage(raw)
                if (failure == null) showLanguageDialog = false
                failure
            },
        )
    }
}

@Composable
private fun LanguageDialog(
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
        ChoiceFieldForSettings(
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
private fun ChoiceFieldForSettings(
    label: String,
    value: String,
    options: List<Pair<String?, String>>,
    onSelect: (String?) -> Unit,
    enabled: Boolean,
) {
    com.artur282.fin.ui.moves.ChoiceField(
        label = label,
        value = value,
        options = options,
        onSelect = onSelect,
        enabled = enabled,
    )
}

@Composable
private fun BaseCurrencyDialog(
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

@Composable
private fun UpdateProgressBar(update: UpdateUiState) {
    val fraction = update.totalBytes
        ?.takeIf { it > 0 }
        ?.let { (update.downloadedBytes.toFloat() / it).coerceIn(0f, 1f) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(Paper),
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
                formatBytes(update.totalBytes ?: 0)
        } else {
            "Downloading ${formatBytes(update.downloadedBytes)}"
        },
    )
}

private fun updatePhaseLabel(update: UpdateUiState): String = when (update.phase) {
    UpdatePhase.IDLE -> "Not checked"
    UpdatePhase.CHECKING -> "Checking"
    UpdatePhase.UP_TO_DATE -> "Up to date"
    UpdatePhase.AVAILABLE -> "Update available"
    UpdatePhase.DOWNLOADING -> "Downloading"
    UpdatePhase.READY -> "Ready to install"
    UpdatePhase.ERROR -> "Error"
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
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