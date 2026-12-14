package com.artur282.fin.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.local.BackupCounts
import com.artur282.fin.data.local.BackupExport
import com.artur282.fin.data.local.BackupInspection
import com.artur282.fin.data.local.BackupLedger
import com.artur282.fin.data.local.BackupRestore
import com.artur282.fin.data.local.LocalBackupRepository
import com.artur282.fin.data.local.summary
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the user is about to replace, before the destructive confirmation (S6). */
data class BackupPreview(
    val counts: BackupCounts,
    val exportedAt: String,
    val appVersion: String,
    /** True when the inspected file was a v2 encrypted envelope. */
    val encrypted: Boolean = false,
)

data class BackupUiState(
    val busy: Boolean = false,
    /** Success copy, already formatted; null when there is nothing to say. */
    val notice: String? = null,
    /** Typed refusal or I/O failure, shown verbatim. */
    val error: String? = null,
    /** Set after a file was validated; the dialog asks for confirmation. */
    val preview: BackupPreview? = null,
)

/**
 * S6: the Settings > Backup card. The screen supplies the streams (the system
 * document picker owns the file access); this class validates, writes, and
 * replaces the ledger off the main thread.
 */
class BackupViewModel(private val repository: LocalBackupRepository) : ViewModel() {

    private val _state = MutableStateFlow(BackupUiState())
    val state: StateFlow<BackupUiState> = _state.asStateFlow()

    /** The validated document waiting for the destructive confirmation. */
    private var pending: BackupLedger? = null

    fun suggestedFileName(): String = repository.suggestedFileName()

    fun export(passphrase: String = "", open: suspend () -> OutputStream) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, notice = null, error = null) }
            val encrypted = passphrase.isNotEmpty()
            val outcome = try {
                withContext(Dispatchers.IO) {
                    when (val exported = repository.export(passphrase)) {
                        is BackupExport.Exported -> {
                            open().use { stream ->
                                stream.write(exported.document.toByteArray(Charsets.UTF_8))
                            }
                            exported
                        }
                        is BackupExport.Refused -> exported
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                BackupExport.Refused(e.message ?: EXPORT_FAILED)
            }
            _state.update {
                when (outcome) {
                    is BackupExport.Exported -> it.copy(
                        busy = false,
                        notice = if (encrypted) {
                            "Backup written: ${outcome.counts.summary()}. The file is " +
                                "encrypted; if you lose the passphrase it cannot be recovered."
                        } else {
                            "Backup written: ${outcome.counts.summary()}. " +
                                "The file is plaintext; keep it somewhere safe."
                        },
                    )
                    is BackupExport.Refused -> it.copy(busy = false, error = outcome.message)
                }
            }
        }
    }

    fun inspect(passphrase: String = "", open: suspend () -> InputStream) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, notice = null, error = null, preview = null) }
            val inspection = try {
                withContext(Dispatchers.IO) { repository.inspect(open(), passphrase) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                BackupInspection.Invalid(e.message ?: READ_FAILED)
            }
            when (inspection) {
                is BackupInspection.Ready -> {
                    pending = inspection.ledger
                    _state.update {
                        it.copy(
                            busy = false,
                            preview = BackupPreview(
                                counts = inspection.ledger.counts,
                                exportedAt = inspection.ledger.exportedAt,
                                appVersion = inspection.ledger.appVersion,
                                encrypted = inspection.ledger.encrypted,
                            ),
                        )
                    }
                }
                is BackupInspection.Invalid -> {
                    pending = null
                    _state.update { it.copy(busy = false, error = inspection.message) }
                }
                is BackupInspection.WrongPassphrase -> {
                    pending = null
                    _state.update { it.copy(busy = false, error = inspection.message) }
                }
            }
        }
    }

    /** The explicit destructive confirmation. */
    fun restore() {
        val ledger = pending ?: return
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null) }
            val outcome = try {
                withContext(Dispatchers.IO) { repository.restore(ledger) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                BackupRestore.Refused(e.message ?: RESTORE_FAILED)
            }
            pending = null
            _state.update {
                when (outcome) {
                    BackupRestore.Restored -> it.copy(
                        busy = false,
                        preview = null,
                        notice = "Ledger restored: ${ledger.counts.summary()}. " +
                            "Every restored row is queued for upload.",
                    )
                    is BackupRestore.Refused -> it.copy(
                        busy = false,
                        preview = null,
                        error = outcome.message,
                    )
                }
            }
        }
    }

    fun cancelRestore() {
        pending = null
        _state.update { it.copy(preview = null) }
    }

    fun dismissMessages() {
        _state.update { it.copy(notice = null, error = null) }
    }

    /** The system picker is missing or refused the intent. */
    fun reportFailure(message: String?) {
        _state.update { it.copy(error = message ?: PICKER_FAILED) }
    }

    companion object {
        const val EXPORT_FAILED = "The backup could not be written"
        const val READ_FAILED = "The backup could not be read"
        const val RESTORE_FAILED = "The ledger could not be restored"
        const val PICKER_FAILED = "No file manager is available on this device"

        fun factory(repository: LocalBackupRepository): ViewModelProvider.Factory =
            viewModelFactory {
                initializer { BackupViewModel(repository) }
            }
    }
}
