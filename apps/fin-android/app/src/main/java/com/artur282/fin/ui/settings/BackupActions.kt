package com.artur282.fin.ui.settings

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.artur282.fin.data.local.LocalBackupFormat
import java.io.IOException

/**
 * S6: the two system document flows, shared by Settings and the connect
 * confirmation so both offer the same export action.
 *
 * The picker owns the file access; the ViewModel receives an opened stream and
 * caps the read at [LocalBackupFormat.MAX_SIZE_LABEL] before parsing.
 */
@Composable
fun rememberBackupExportAction(
    backup: BackupViewModel?,
    passphrase: String = "",
): () -> Unit {
    val context = LocalContext.current
    val currentPassphrase = rememberUpdatedState(passphrase)
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(LocalBackupFormat.OFFERED_MIME_TYPE),
    ) { uri ->
        if (uri == null || backup == null) return@rememberLauncherForActivityResult
        backup.export(currentPassphrase.value) {
            context.contentResolver.openOutputStream(uri, "wt")
                ?: throw IOException(BackupViewModel.EXPORT_FAILED)
        }
    }
    return remember(backup, launcher) {
        {
            if (backup != null) {
                try {
                    launcher.launch(backup.suggestedFileName())
                } catch (e: ActivityNotFoundException) {
                    backup.reportFailure(e.message)
                }
            }
        }
    }
}

@Composable
fun rememberBackupRestoreAction(
    backup: BackupViewModel?,
    passphrase: String = "",
): () -> Unit {
    val context = LocalContext.current
    val currentPassphrase = rememberUpdatedState(passphrase)
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null || backup == null) return@rememberLauncherForActivityResult
        backup.inspect(currentPassphrase.value) {
            context.contentResolver.openInputStream(uri)
                ?: throw IOException(BackupViewModel.READ_FAILED)
        }
    }
    return remember(backup, launcher) {
        {
            if (backup != null) {
                try {
                    // The document is validated after the read, so any file the
                    // provider exposes can be picked; the cap applies first.
                    launcher.launch(arrayOf("*/*"))
                } catch (e: ActivityNotFoundException) {
                    backup.reportFailure(e.message)
                }
            }
        }
    }
}
