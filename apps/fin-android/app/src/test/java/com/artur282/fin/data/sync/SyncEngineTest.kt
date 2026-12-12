package com.artur282.fin.data.sync

import com.artur282.fin.data.api.AccountDto
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.AppliedMutationDto
import com.artur282.fin.data.api.BootstrapDto
import com.artur282.fin.data.api.ChangeDto
import com.artur282.fin.data.api.ConflictDto
import com.artur282.fin.data.api.MutationDto
import com.artur282.fin.data.api.PullResponseDto
import com.artur282.fin.data.api.PushResponseDto
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncEngineTest {

    @Test
    fun bootstrapSeedsTheMirrorBeforePulling() = runTest {
        val account = AccountDto(
            id = "a1",
            name = "Checking",
            type = "checking",
            currency = "EUR",
        )
        val api = FakeSyncApi(bootstrapSnapshot = BootstrapDto(accounts = listOf(account), lastSeq = 7))
        val store = FakeSyncStore(isBootstrapDone = false, lastSeq = 0)

        val result = SyncEngine(api, store).sync()

        assertTrue(result is SyncResult.Success)
        assertEquals("bootstrap", api.calls.first())
        assertEquals(listOf(account), store.bootstrapSnapshot?.accounts)
        assertEquals(7L, store.lastSeq)
        assertTrue(store.isBootstrapDone)
        // Pull still runs after bootstrap: last_seq was read before the snapshot.
        assertEquals(listOf(7L), api.pullSince)
    }

    @Test
    fun pushesOutboxInStableBatchesAndAppliesTheVersion() = runTest {
        val api = FakeSyncApi()
        val store = FakeSyncStore(lastSeq = 3)
        val mutation = mutation("m-1", "t-1", baseVersion = 0)
        store.pending += mutation
        api.pushHandler = { mutations ->
            PushResponseDto(
                applied = mutations.map {
                    AppliedMutationDto(it.mutationId, it.entityId, version = 1, seq = 11)
                },
                nextSeq = 11,
            )
        }

        val result = SyncEngine(api, store).sync()

        assertTrue(result is SyncResult.Success)
        assertEquals(listOf("push", "pull"), api.calls)
        assertEquals("m-1", api.pushed.single().single().mutationId)
        assertEquals(0, api.pushed.single().single().baseVersion)
        assertEquals("android", api.pushed.single().single().clientId)
        assertEquals(1, store.localVersions["t-1"])
        assertTrue(store.pending.isEmpty())
        // Push next_seq is informational: the pull cursor only moves on apply.
        assertEquals(listOf(3L), api.pullSince)
    }

    @Test
    fun batchesAtMostOneHundredMutationsPerPush() = runTest {
        val api = FakeSyncApi()
        val store = FakeSyncStore(lastSeq = 0)
        repeat(150) { index -> store.pending += mutation("m-$index", "t-$index", 0) }
        api.pushHandler = { mutations ->
            PushResponseDto(
                applied = mutations.map {
                    AppliedMutationDto(it.mutationId, it.entityId, version = 1, seq = 1)
                },
                nextSeq = 1,
            )
        }

        SyncEngine(api, store).sync()

        assertEquals(listOf(100, 50), api.pushed.map { it.size })
        assertTrue(store.pending.isEmpty())
    }

    @Test
    fun conflictIsStoredWithoutOverwritingTheLocalRowOrRetrying() = runTest {
        val api = FakeSyncApi()
        val store = FakeSyncStore(lastSeq = 2)
        store.pending += mutation("m-1", "t-1", baseVersion = 1)
        store.localVersions["t-1"] = 1
        val serverPayload = JsonObject(mapOf())
        api.pushHandler = {
            PushResponseDto(
                conflicts = listOf(
                    ConflictDto(
                        mutationId = "m-1",
                        entity = "transaction",
                        entityId = "t-1",
                        serverVersion = 4,
                        serverPayload = serverPayload,
                        reason = "stale_base_version",
                    ),
                ),
                nextSeq = 9,
            )
        }

        val result = SyncEngine(api, store).sync()

        assertTrue(result is SyncResult.Success)
        assertEquals(1, (result as SyncResult.Success).conflicts)
        assertEquals(4, store.conflicts.single().serverVersion)
        assertEquals("stale_base_version", store.conflicts.single().reason)
        assertTrue(store.applied.isEmpty())
        assertEquals(1, store.localVersions["t-1"])
        assertEquals(listOf("push", "pull"), api.calls)
    }

    @Test
    fun pullsEveryPageAndAdvancesTheCursorToServerSeq() = runTest {
        val api = FakeSyncApi()
        val store = FakeSyncStore(lastSeq = 5)
        api.pullHandler = { since, _ ->
            when (since) {
                5L -> PullResponseDto(
                    changes = listOf(change(seq = 6, id = "t-1")),
                    nextSeq = 6,
                    hasMore = true,
                )
                // Gaps are normal: the server owns seq, the client never adds one.
                6L -> PullResponseDto(
                    changes = listOf(change(seq = 9, id = "t-2")),
                    nextSeq = 9,
                    hasMore = false,
                )
                else -> error("unexpected since=$since")
            }
        }

        val result = SyncEngine(api, store).sync()

        assertTrue(result is SyncResult.Success)
        assertEquals(listOf(5L, 6L), api.pullSince)
        assertEquals(listOf(1 to 6L, 1 to 9L), store.pullPages)
        assertEquals(9L, store.lastSeq)
        assertEquals(2, (result as SyncResult.Success).pulled)
    }

    @Test
    fun offlineFailureKeepsCursorOutboxAndLastSync() = runTest {
        val api = FakeSyncApi()
        val store = FakeSyncStore(lastSeq = 4)
        store.pending += mutation("m-1", "t-1", baseVersion = 0)
        api.pushHandler = { throw ApiException.offline() }

        val result = SyncEngine(api, store).sync()

        assertTrue(result is SyncResult.Offline)
        assertEquals(4L, store.lastSeq)
        assertEquals(1, store.pending.size)
        assertTrue(store.applied.isEmpty())
        assertNull(store.completedAt)
        assertTrue(api.pullSince.isEmpty())
    }

    @Test
    fun replayReusesTheMutationIdAndClearsTheOutboxOnDuplicate() = runTest {
        val api = FakeSyncApi()
        val store = FakeSyncStore(lastSeq = 0)
        store.pending += mutation("m-1", "t-1", baseVersion = 0)
        var attempt = 0
        api.pushHandler = { mutations ->
            attempt += 1
            if (attempt == 1) {
                // The server applied it but the response never arrived.
                throw ApiException.offline()
            }
            PushResponseDto(
                applied = mutations.map {
                    AppliedMutationDto(it.mutationId, it.entityId, version = 1, seq = 5, duplicate = true)
                },
                nextSeq = 5,
            )
        }

        val first = SyncEngine(api, store).sync()
        assertTrue(first is SyncResult.Offline)
        assertEquals(1, store.pending.size)

        val second = SyncEngine(api, store).sync()

        assertTrue(second is SyncResult.Success)
        assertEquals(listOf("m-1", "m-1"), api.pushed.map { it.single().mutationId })
        assertTrue(store.pending.isEmpty())
        assertEquals(1, store.localVersions["t-1"])
    }

    @Test
    fun serverErrorIsAFailureNotAnOfflineRetry() = runTest {
        val api = FakeSyncApi()
        val store = FakeSyncStore(lastSeq = 1)
        store.pending += mutation("m-1", "t-1", baseVersion = 0)
        api.pushHandler = { throw ApiException(500, "internal_error", "boom") }

        val result = SyncEngine(api, store).sync()

        assertTrue(result is SyncResult.Failed)
        assertEquals(1, store.pending.size)
        assertEquals(1L, store.lastSeq)
    }

    private fun mutation(id: String, entityId: String, baseVersion: Int) = PendingMutation(
        mutationId = id,
        clientId = "android",
        entity = "transaction",
        entityId = entityId,
        op = "create",
        baseVersion = baseVersion,
        payloadJson = "{}",
    )

    private fun change(seq: Long, id: String) = ChangeDto(
        seq = seq,
        entity = "transaction",
        entityId = id,
        op = "create",
        version = 1,
        payload = JsonObject(mapOf()),
    )

    private class FakeSyncApi(
        var bootstrapSnapshot: BootstrapDto = BootstrapDto(lastSeq = 0),
        var pushHandler: (List<MutationDto>) -> PushResponseDto = { PushResponseDto() },
        var pullHandler: (Long, Int) -> PullResponseDto = { since, _ ->
            PullResponseDto(nextSeq = since)
        },
    ) : SyncApi {
        val calls = mutableListOf<String>()
        val pushed = mutableListOf<List<MutationDto>>()
        val pullSince = mutableListOf<Long>()

        override suspend fun bootstrap(): BootstrapDto {
            calls += "bootstrap"
            return bootstrapSnapshot
        }

        override suspend fun push(mutations: List<MutationDto>): PushResponseDto {
            calls += "push"
            pushed += mutations
            return pushHandler(mutations)
        }

        override suspend fun pull(since: Long, limit: Int): PullResponseDto {
            calls += "pull"
            pullSince += since
            return pullHandler(since, limit)
        }
    }

    private class FakeSyncStore(
        var isBootstrapDone: Boolean = true,
        var lastSeq: Long = 0,
    ) : SyncStore {
        val pending = mutableListOf<PendingMutation>()
        val localVersions = mutableMapOf<String, Int>()
        val applied = mutableListOf<AppliedMutationDto>()
        val conflicts = mutableListOf<ConflictDto>()
        val pullPages = mutableListOf<Pair<Int, Long>>()
        var bootstrapSnapshot: BootstrapDto? = null
        var completedAt: String? = null

        override suspend fun bootstrapDone(): Boolean = isBootstrapDone

        override suspend fun lastSeq(): Long = lastSeq

        override suspend fun replaceFromBootstrap(snapshot: BootstrapDto) {
            bootstrapSnapshot = snapshot
            isBootstrapDone = true
            lastSeq = snapshot.lastSeq
        }

        override suspend fun pendingMutations(limit: Int): List<PendingMutation> =
            pending.take(limit)

        override suspend fun applyPushResult(response: PushResponseDto) {
            response.applied.forEach { item ->
                applied += item
                pending.removeAll { it.mutationId == item.mutationId }
                localVersions[item.entityId] = item.version
            }
            conflicts += response.conflicts
            val conflicted = response.conflicts.map { it.mutationId }.toSet()
            pending.removeAll { it.mutationId in conflicted }
        }

        override suspend fun applyPullPage(changes: List<ChangeDto>, nextSeq: Long) {
            pullPages += changes.size to nextSeq
            lastSeq = nextSeq
        }

        override suspend fun markSyncCompleted(at: String) {
            completedAt = at
        }
    }
}
