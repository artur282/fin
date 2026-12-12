package com.artur282.fin.data.sync

import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.MutationDto
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.time.Instant

/**
 * Orchestrates one sync run: bootstrap when the mirror is empty, push the
 * outbox in batches, then pull every page.
 *
 * Invariants:
 * - A mutation_id is generated once and reused on every retry, so a lost
 *   response becomes a server-side duplicate, never a second row.
 * - Push responses are applied before the pull starts; the pull cursor is
 *   advanced only inside [SyncStore.applyPullPage], after that page's changes
 *   are written. Nothing here ever does `last_seq + 1`.
 * - Any failure leaves the outbox and the cursor untouched.
 */
class SyncEngine(
    private val api: SyncApi,
    private val store: SyncStore,
    private val gate: SyncGate = SyncGate(),
    private val now: () -> String = { Instant.now().toString() },
) : SyncRunner {

    override suspend fun sync(): SyncResult = gate.run {
        try {
            if (!store.bootstrapDone()) {
                store.replaceFromBootstrap(api.bootstrap())
            }

            var pushed = 0
            var conflicts = 0
            while (true) {
                val batch = store.pendingMutations(MAX_PUSH_BATCH)
                if (batch.isEmpty()) break
                val response = api.push(batch.map { it.toWire() })
                store.applyPushResult(response)
                pushed += response.applied.size
                conflicts += response.conflicts.size
                // Conflicts leave the pending queue, so the next loop sees only
                // new work. Guard against a server that answers with nothing.
                if (response.applied.isEmpty() && response.conflicts.isEmpty()) break
            }

            var pulled = 0
            while (true) {
                val since = store.lastSeq()
                val page = api.pull(since, PULL_PAGE_SIZE)
                store.applyPullPage(page.changes, page.nextSeq)
                pulled += page.changes.size
                // Normal termination, plus a guard against a server that
                // reports has_more without moving next_seq (would loop forever).
                if (!page.hasMore || page.nextSeq <= since) break
            }

            store.markSyncCompleted(now())
            SyncResult.Success(pushed = pushed, pulled = pulled, conflicts = conflicts)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (e.isOffline) SyncResult.Offline(e.message) else SyncResult.Failed(e.message)
        } catch (e: Exception) {
            SyncResult.Failed(e.message ?: "Sync failed")
        }
    }

    private fun PendingMutation.toWire(): MutationDto = MutationDto(
        mutationId = mutationId,
        clientId = clientId,
        entity = entity,
        entityId = entityId,
        op = op,
        baseVersion = baseVersion,
        payload = Json.parseToJsonElement(payloadJson).jsonObject,
    )

    companion object {
        const val MAX_PUSH_BATCH = 100
        const val PULL_PAGE_SIZE = 200
    }
}
