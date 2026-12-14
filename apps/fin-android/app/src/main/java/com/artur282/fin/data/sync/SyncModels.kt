package com.artur282.fin.data.sync

import com.artur282.fin.data.api.BootstrapDto
import com.artur282.fin.data.api.ChangeDto
import com.artur282.fin.data.api.MutationDto
import com.artur282.fin.data.api.PullResponseDto
import com.artur282.fin.data.api.PushResponseDto
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** The sync endpoints, narrow enough to fake in JVM tests. */
interface SyncApi {
    suspend fun bootstrap(): BootstrapDto
    suspend fun push(mutations: List<MutationDto>): PushResponseDto
    suspend fun pull(since: Long, limit: Int): PullResponseDto
}

/** One queued local write as the engine sees it. */
data class PendingMutation(
    val mutationId: String,
    val clientId: String,
    val entity: String,
    val entityId: String,
    val op: String,
    val baseVersion: Int,
    val payloadJson: String,
)

/**
 * Everything the engine needs from local storage. Implemented by Room in the
 * app and by an in-memory fake in tests.
 */
interface SyncStore {
    suspend fun bootstrapDone(): Boolean
    suspend fun lastSeq(): Long

    /** Replaces every mirrored row with [snapshot], then stores its cursor. */
    suspend fun replaceFromBootstrap(snapshot: BootstrapDto)

    /** Oldest pending outbox rows, at most [limit]. */
    suspend fun pendingMutations(limit: Int): List<PendingMutation>

    /** Applies `applied` (local version + outbox removal) and `conflicts` atomically. */
    suspend fun applyPushResult(response: PushResponseDto)

    /** Applies one pull page and advances the cursor last, in one transaction. */
    suspend fun applyPullPage(changes: List<ChangeDto>, nextSeq: Long)

    suspend fun markSyncCompleted(at: String)
}

/** The wire shape of one queued write; every push path sends this. */
fun PendingMutation.toDto(): MutationDto = MutationDto(
    mutationId = mutationId,
    clientId = clientId,
    entity = entity,
    entityId = entityId,
    op = op,
    baseVersion = baseVersion,
    payload = Json.parseToJsonElement(payloadJson).jsonObject,
)

/** Serialises sync runs and local writes so a pull cannot interleave an edit. */
class SyncGate {
    private val mutex = Mutex()

    suspend fun <T> run(block: suspend () -> T): T = mutex.withLock { block() }
}

interface SyncRunner {
    suspend fun sync(): SyncResult
}

sealed interface SyncResult {
    data class Success(
        val pushed: Int = 0,
        val pulled: Int = 0,
        val conflicts: Int = 0,
    ) : SyncResult

    /** The network failed; local state and cursors are untouched. Retry later. */
    data class Offline(val message: String) : SyncResult

    /** A non-retryable failure (bad payload, auth, server bug). */
    data class Failed(val message: String) : SyncResult
}
