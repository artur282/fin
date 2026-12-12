package com.artur282.fin.ui.sync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.OutboxMutationEntity
import com.artur282.fin.data.sync.SyncEngine
import com.artur282.fin.data.sync.SyncResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class ConflictUi(
    val mutationId: String,
    val entity: String,
    val entityId: String,
    val serverVersion: Int?,
    val reason: String,
)

data class SyncStatusUiState(
    val bootstrapDone: Boolean = false,
    val lastSyncAt: String? = null,
    val pendingCount: Int = 0,
    val conflicts: List<ConflictUi> = emptyList(),
    val busy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
    /** Persisted in sync_state: survives process death, unlike [error]. */
    val lastError: String? = null,
)

/**
 * The sync surface shared by Moves and Settings: last sync, pending count,
 * conflicts, manual sync and the two explicit conflict actions.
 */
class SyncStatusViewModel(
    private val store: LocalStore,
    private val engine: SyncEngine,
) : ViewModel() {

    private data class Transient(
        val busy: Boolean = false,
        val message: String? = null,
        val error: String? = null,
    )

    private val transient = MutableStateFlow(Transient())
    private var syncJob: Job? = null

    val state: StateFlow<SyncStatusUiState> = combine(
        store.observeSyncState(),
        store.observePendingCount(),
        store.observeConflicts(),
        transient,
    ) { sync, pending, conflicts, local ->
        SyncStatusUiState(
            bootstrapDone = sync?.bootstrapDone ?: false,
            lastSyncAt = sync?.lastSyncAt,
            pendingCount = pending,
            conflicts = conflicts.map { it.toUi() },
            busy = local.busy,
            message = local.message,
            error = local.error,
            lastError = sync?.lastError,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SyncStatusUiState())

    fun syncNow() {
        if (syncJob?.isActive == true) return
        syncJob = viewModelScope.launch {
            transient.update { it.copy(busy = true, message = null, error = null) }
            try {
                when (val result = engine.sync()) {
                    is SyncResult.Success -> {
                        persistError(null)
                        transient.update {
                            it.copy(
                                busy = false,
                                message = "Synced: ${result.pushed} pushed, ${result.pulled} pulled",
                            )
                        }
                    }
                    is SyncResult.Offline -> {
                        persistError(result.message)
                        transient.update { it.copy(busy = false, error = result.message) }
                    }
                    is SyncResult.Failed -> {
                        persistError(result.message)
                        transient.update { it.copy(busy = false, error = result.message) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message ?: "Sync failed"
                persistError(message)
                transient.update { it.copy(busy = false, error = message) }
            }
        }
    }

    /** Use server: overwrite or drop the local row, then remove the mutation. */
    fun useServer(conflict: ConflictUi) {
        viewModelScope.launch {
            try {
                store.useServer(conflict.mutationId)
                transient.update { it.copy(message = "Server version applied", error = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                transient.update { it.copy(error = e.message ?: "Could not apply the server row") }
            }
        }
    }

    /** Retry: rebase on the server version and push the local payload again. */
    fun retry(conflict: ConflictUi) {
        viewModelScope.launch {
            try {
                store.retryConflict(conflict.mutationId)
                transient.update { it.copy(message = "Retrying with the local row") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                transient.update { it.copy(error = e.message ?: "Could not retry") }
            }
            syncNow()
        }
    }

    fun clearMessage() {
        transient.update { it.copy(message = null, error = null) }
    }

    /** The transient state already shows the message; a failed write must not hide it. */
    private suspend fun persistError(message: String?) {
        try {
            store.setLastSyncError(message)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Settings still shows the transient error from this run.
        }
    }

    companion object {
        fun factory(store: LocalStore, engine: SyncEngine): ViewModelProvider.Factory =
            viewModelFactory {
                initializer { SyncStatusViewModel(store, engine) }
            }
    }
}

private fun OutboxMutationEntity.toUi() = ConflictUi(
    mutationId = mutationId,
    entity = entity,
    entityId = entityId,
    serverVersion = serverVersion,
    reason = conflictReason ?: "conflict",
)

private val syncTimeFormat: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd MMM yyyy · HH:mm", Locale.US)

fun formatSyncTime(value: String?): String {
    if (value.isNullOrBlank()) return "Never"
    return try {
        Instant.parse(value)
            .let { syncTimeFormat.withZone(ZoneId.systemDefault()).format(it) }
    } catch (_: Exception) {
        value
    }
}
