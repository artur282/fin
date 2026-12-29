package com.artur282.fin.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.data.update.UpdateManager
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.senalContentWidth
import com.artur282.fin.ui.sync.SyncStatusViewModel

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
    onBack: (() -> Unit)? = null,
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
            onBack = onBack,
        )
        Spacer(Modifier.height(16.dp))

        if (localProfile != null) {
            SettingsLocalProfileSection(
                localProfile = localProfile,
                onOpenCurrencyDialog = { showCurrencyDialog = true },
                onOpenLanguageDialog = { showLanguageDialog = true },
                onReplayOnboarding = onReplayOnboarding,
                onConnectServer = onConnectServer,
                onSignOut = onSignOut,
            )
        } else {
            SettingsSessionSection(
                email = email,
                baseUrl = baseUrl,
                onSignOut = onSignOut,
            )
        }
        Spacer(Modifier.height(16.dp))

        if (preferences != null && preferenceState != null && localProfile == null) {
            SettingsPreferencesSection(
                preferences = preferences,
                state = preferenceState,
                onReplayOnboarding = onReplayOnboarding,
            )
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
            SettingsBackupSection(
                backup = backup,
                state = backupState,
                exportPassphrase = exportPassphrase,
                onExportPassphraseChange = { exportPassphrase = it },
                restorePassphrase = restorePassphrase,
                onRestorePassphraseChange = { restorePassphrase = it },
                onExport = exportBackup,
                onRestore = pickBackup,
            )
            Spacer(Modifier.height(16.dp))
        }

        if (syncStatus != null && sync != null) {
            SettingsSyncSection(syncStatus = syncStatus, sync = sync)
            Spacer(Modifier.height(16.dp))
        }

        SettingsUpdatesSection(
            updates = updates,
            update = update,
            canInstallPackages = canInstallPackages,
        )
        Spacer(Modifier.height(16.dp))

        SettingsAboutSection(localProfile = localProfile, update = update)
    }

    val preview = backupState.preview
    if (preview != null && backup != null) {
        BackupRestoreDialog(
            preview = preview,
            busy = backupState.busy,
            onConfirm = backup::restore,
            onDismiss = backup::cancelRestore,
        )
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
