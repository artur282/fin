package com.artur282.fin.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.MoveInput
import com.artur282.fin.data.MovesRepository
import com.artur282.fin.data.api.AccountDto
import com.artur282.fin.data.api.BootstrapDto
import com.artur282.fin.data.api.AppliedMutationDto
import com.artur282.fin.data.api.ChangeDto
import com.artur282.fin.data.api.ConflictDto
import com.artur282.fin.data.api.FxRateDto
import com.artur282.fin.data.api.PushResponseDto
import com.artur282.fin.data.sync.SyncGate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
// Plain Application: FinApp would build the encrypted TokenStore, which needs
// the real Android Keystore. These tests only exercise Room.
@Config(sdk = [36], application = android.app.Application::class)
class LocalStoreTest {

    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = LocalStore(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun readsAreNewestFirstAndHideSoftDeletedRows() = runTest {
        store.upsertTransaction(tx("t1", "2026-01-10"))
        store.upsertTransaction(tx("t2", "2026-03-10"))
        store.upsertTransaction(tx("t3", "2026-02-10"))
        store.upsertTransaction(tx("t4", "2026-04-10").copy(deletedAt = "2026-04-11T00:00:00Z"))

        val rows = store.observeTransactions().first()

        assertEquals(listOf("t2", "t3", "t1"), rows.map { it.id })
    }

    @Test
    fun pendingOutboxIgnoresConflictsAndKeepsThePayload() = runTest {
        store.putOutbox(outbox("m1", "t1", OutboxMutationEntity.STATE_PENDING))
        store.putOutbox(
            outbox("m2", "t2", OutboxMutationEntity.STATE_CONFLICT).copy(
                serverVersion = 4,
                conflictReason = "stale_base_version",
            ),
        )

        assertEquals(1, store.observePendingCount().first())
        val pending = store.pendingMutations(10)
        assertEquals(listOf("m1"), pending.map { it.mutationId })
        assertEquals("{}", pending.single().payloadJson)
        assertEquals("stale_base_version", store.observeConflicts().first().single().conflictReason)
    }

    @Test
    fun applyPullPageWritesChangesAndAdvancesTheCursorTogether() = runTest {
        val changes = listOf(
            ChangeDto(
                seq = 10,
                entity = "account",
                entityId = "a1",
                op = "create",
                version = 1,
                payload = accountPayload("a1"),
            ),
            ChangeDto(
                seq = 11,
                entity = "transaction",
                entityId = "t1",
                op = "create",
                version = 1,
                payload = transactionPayload("t1", "a1"),
            ),
        )

        store.applyPullPage(changes, nextSeq = 11)

        assertEquals(11L, store.lastSeq())
        assertEquals(listOf("a1"), store.observeAccounts().first().map { it.id })
        assertEquals(listOf("t1"), store.observeTransactions().first().map { it.id })

        // A broken payload must roll the cursor back with the page.
        val failure = runCatching {
            store.applyPullPage(
                listOf(
                    ChangeDto(
                        seq = 12,
                        entity = "transaction",
                        entityId = "bad",
                        op = "create",
                        version = 1,
                        payload = buildJsonObject { put("id", "bad") },
                    ),
                ),
                nextSeq = 12,
            )
        }
        assertTrue(failure.isFailure)
        assertEquals(11L, store.lastSeq())
        assertEquals(1, store.observeTransactions().first().size)
    }

    @Test
    fun bootstrapReplacesTheMirrorAndSeedsTheCursor() = runTest {
        store.upsertTransaction(tx("stale", "2026-01-01"))

        store.replaceFromBootstrap(
            BootstrapDto(
                accounts = listOf(
                    AccountDto(id = "a1", name = "Checking", type = "checking", currency = "EUR"),
                ),
                lastSeq = 8,
            ),
        )

        assertTrue(store.bootstrapDone())
        assertEquals(8L, store.lastSeq())
        assertEquals(listOf("a1"), store.observeAccounts().first().map { it.id })
        assertTrue(store.observeTransactions().first().isEmpty())
    }

    @Test
    fun applyPushResultBumpsAppliedVersionsAndStoresConflicts() = runTest {
        store.upsertTransaction(tx("t1", "2026-01-01"))
        store.putOutbox(outbox("m1", "t1", OutboxMutationEntity.STATE_PENDING).copy(createdAt = 1))
        store.putOutbox(outbox("m2", "t2", OutboxMutationEntity.STATE_PENDING).copy(createdAt = 2))

        store.applyPushResult(
            PushResponseDto(
                applied = listOf(
                    // duplicate = the server already had this mutation: still a success.
                    AppliedMutationDto("m1", "t1", version = 2, seq = 10, duplicate = true),
                ),
                conflicts = listOf(
                    ConflictDto(
                        mutationId = "m2",
                        entity = "transaction",
                        entityId = "t2",
                        serverVersion = 7,
                        serverPayload = transactionPayload("t2", "a1", amountMinor = -42),
                        reason = "stale_base_version",
                    ),
                ),
            ),
        )

        assertEquals(2, store.transaction("t1")?.version)
        assertTrue(store.outboxForEntity("t1").isEmpty())
        val conflict = store.outboxForEntity("t2").single()
        assertEquals(OutboxMutationEntity.STATE_CONFLICT, conflict.state)
        assertEquals(7, conflict.serverVersion)
        assertEquals("stale_base_version", conflict.conflictReason)
        assertTrue(conflict.serverPayloadJson!!.contains("-42"))
    }

    @Test
    fun useServerOverwritesTheLocalRowAndDropsTheMutation() = runTest {
        store.upsertTransaction(tx("t1", "2026-01-01"))
        store.putOutbox(
            outbox("m1", "t1", OutboxMutationEntity.STATE_CONFLICT).copy(
                serverVersion = 3,
                serverPayloadJson = transactionPayload(
                    id = "t1",
                    accountId = "a1",
                    amountMinor = -777,
                    counterparty = "Server row",
                ).toString(),
                conflictReason = "stale_base_version",
            ),
        )

        store.useServer("m1")

        val row = store.transaction("t1")
        assertEquals(-777L, row?.amountMinor)
        assertEquals("Server row", row?.counterparty)
        assertEquals(1, row?.version) // payload version in the fixture
        assertTrue(store.observeConflicts().first().isEmpty())
    }

    @Test
    fun retryConflictRebasesAndKeepsTheLocalPayload() = runTest {
        val payload = """{"account_id":"a1","amount_minor":-500}"""
        store.putOutbox(
            outbox("m1", "t1", OutboxMutationEntity.STATE_CONFLICT).copy(
                payloadJson = payload,
                serverVersion = 5,
                serverPayloadJson = "{}",
                conflictReason = "stale_base_version",
            ),
        )

        store.retryConflict("m1")

        val row = store.pendingMutations(10).single()
        assertEquals(5, row.baseVersion)
        assertEquals(payload, row.payloadJson)
    }

    @Test
    fun retryingACreateConflictReappliesTheLocalPayloadAsAnUpdate() = runTest {
        store.putOutbox(
            outbox("m1", "t1", OutboxMutationEntity.STATE_CONFLICT).copy(
                op = "create",
                baseVersion = 0,
                payloadJson = """{"account_id":"a1","date":"2026-05-01","amount_minor":-500,"currency":"EUR","source":"android","external_id":null}""",
                serverVersion = 4,
                serverPayloadJson = "{}",
                conflictReason = "entity_exists",
            ),
        )

        store.retryConflict("m1")

        val retried = store.outboxForEntity("t1").single()
        assertEquals("update", retried.op)
        assertEquals(4, retried.baseVersion)
        assertEquals(OutboxMutationEntity.STATE_PENDING, retried.state)
        assertTrue(retried.payloadJson.contains("amount_minor"))
        assertTrue(!retried.payloadJson.contains("source"))
    }

    @Test
    fun createEditDeleteCoalesceIntoOneMutationUntilTheServerKnewTheRow() = runTest {
        store.replaceFromBootstrap(
            BootstrapDto(
                accounts = listOf(
                    AccountDto(id = "a1", name = "Checking", type = "checking", currency = "EUR"),
                ),
            ),
        )
        val repo = MovesRepository(store, SyncGate())

        val id = repo.create(
            MoveInput(accountId = "a1", date = "2026-05-01", amountMinor = -1250, description = "Coffee"),
        )
        var row = store.transaction(id)
        assertEquals(0, row?.version)
        var outbox = store.outboxForEntity(id)
        assertEquals(1, outbox.size)
        assertEquals("create", outbox.single().op)
        assertEquals(0, outbox.single().baseVersion)
        assertEquals(store.clientId(), store.pendingMutations(1).single().clientId)

        repo.update(id, MoveInput(accountId = "a1", date = "2026-05-02", amountMinor = -1500))
        outbox = store.outboxForEntity(id)
        assertEquals(1, outbox.size)
        assertEquals("create", outbox.single().op)
        assertTrue(outbox.single().payloadJson.contains("-1500"))
        assertTrue(outbox.single().payloadJson.contains("\"source\":\"android\""))
        assertEquals("2026-05-02", store.transaction(id)?.date)

        repo.delete(id)
        assertNull(store.transaction(id))
        assertTrue(store.outboxForEntity(id).isEmpty())

        // Now prove the post-push path: after the server applies the create,
        // edits queue as update with the server version and delete soft-deletes.
        val id2 = repo.create(MoveInput(accountId = "a1", date = "2026-06-01", amountMinor = -900))
        val createMutation = store.outboxForEntity(id2).single()
        store.applyPushResult(
            PushResponseDto(
                applied = listOf(
                    AppliedMutationDto(createMutation.mutationId, id2, version = 1, seq = 1),
                ),
            ),
        )
        assertEquals(1, store.transaction(id2)?.version)
        assertTrue(store.outboxForEntity(id2).isEmpty())

        repo.update(id2, MoveInput(accountId = "a1", date = "2026-06-02", amountMinor = -950))
        val update = store.outboxForEntity(id2).single()
        assertEquals("update", update.op)
        assertEquals(1, update.baseVersion)

        repo.delete(id2)
        val delete = store.outboxForEntity(id2).single()
        assertEquals("delete", delete.op)
        assertEquals(1, delete.baseVersion)
        assertNotNull(store.transaction(id2)?.deletedAt)
        assertTrue(store.observeTransactions().first().none { it.id == id2 })
    }

    @Test
    fun outboxPayloadsMatchTheTransactionSchemas() = runTest {
        store.replaceFromBootstrap(
            BootstrapDto(
                accounts = listOf(
                    AccountDto(id = "a1", name = "Checking", type = "checking", currency = "EUR"),
                ),
            ),
        )
        val repo = MovesRepository(store, SyncGate())
        val id = repo.create(
            MoveInput(
                accountId = "a1",
                date = "2026-05-01",
                amountMinor = -1250,
                counterparty = "Cafe",
            ),
        )
        val create = Json.parseToJsonElement(
            store.outboxForEntity(id).single().payloadJson,
        ) as JsonObject

        assertEquals(
            setOf(
                "account_id", "date", "amount_minor", "currency", "counterparty",
                "description", "category_id", "notes", "source", "external_id",
            ),
            create.keys,
        )
        assertEquals("android", create["source"]?.toString()?.trim('"'))
        assertEquals(JsonNull, create["description"])
        assertEquals(JsonNull, create["external_id"])

        val mutationId = store.outboxForEntity(id).single().mutationId
        store.applyPushResult(
            PushResponseDto(
                applied = listOf(AppliedMutationDto(mutationId, id, version = 1, seq = 1)),
            ),
        )
        repo.update(
            id,
            MoveInput(accountId = "a1", date = "2026-05-02", amountMinor = 250),
        )
        val update = Json.parseToJsonElement(
            store.outboxForEntity(id).single().payloadJson,
        ) as JsonObject

        // TransactionUpdate forbids extra fields: source must not be sent.
        assertEquals(
            setOf(
                "account_id", "date", "amount_minor", "currency", "counterparty",
                "description", "category_id", "notes", "external_id",
            ),
            update.keys,
        )
        assertEquals(JsonNull, update["counterparty"])
    }

    @Test
    fun bootstrapAndPullIncludeFxRates() = runTest {
        store.replaceFromBootstrap(
            BootstrapDto(
                fxRates = listOf(
                    FxRateDto(
                        id = "r1",
                        fromCurrency = "USD",
                        toCurrency = "EUR",
                        rateDate = "2026-05-01",
                        rateMicros = 800_000,
                        version = 2,
                        createdAt = "2026-05-01T00:00:00Z",
                        updatedAt = "2026-05-01T00:00:00Z",
                    ),
                ),
                lastSeq = 12,
            ),
        )

        val bootstrapped = store.allFxRates().single()
        assertEquals("r1", bootstrapped.id)
        assertEquals("USD", bootstrapped.fromCurrency)
        assertEquals("EUR", bootstrapped.toCurrency)
        assertEquals("2026-05-01", bootstrapped.rateDate)
        assertEquals(800_000L, bootstrapped.rateMicros)
        assertEquals(2, bootstrapped.version)
        assertEquals(listOf("r1"), store.observeFxRates().first().map { it.id })
        assertEquals(12L, store.lastSeq())

        store.applyPullPage(
            listOf(
                ChangeDto(
                    seq = 13,
                    entity = "fx_rate",
                    entityId = "r1",
                    op = "update",
                    version = 3,
                    payload = fxRatePayload("r1", rateMicros = 850_000, version = 3),
                ),
            ),
            nextSeq = 13,
        )

        val pulled = store.fxRate("r1")
        assertEquals(850_000L, pulled?.rateMicros)
        assertEquals(3, pulled?.version)
        assertEquals(13L, store.lastSeq())
    }

    @Test
    fun pushConflictsAndRetriesHandleFxRates() = runTest {
        store.upsertFxRate(
            FxRateEntity(
                id = "r1",
                fromCurrency = "USD",
                toCurrency = "EUR",
                rateDate = "2026-05-01",
                rateMicros = 800_000,
                version = 1,
            ),
        )
        store.putOutbox(
            OutboxMutationEntity(
                mutationId = "m1",
                clientId = "client-1",
                entity = "fx_rate",
                entityId = "r1",
                op = "update",
                baseVersion = 1,
                payloadJson = "{\"rate_micros\":850000}",
                createdAt = 1,
            ),
        )
        store.putOutbox(
            OutboxMutationEntity(
                mutationId = "m2",
                clientId = "client-1",
                entity = "fx_rate",
                entityId = "r2",
                op = "create",
                baseVersion = 0,
                payloadJson = "{\"from_currency\":\"USD\",\"to_currency\":\"EUR\",\"rate_date\":\"2026-05-01\",\"rate_micros\":800000}",
                createdAt = 2,
                state = OutboxMutationEntity.STATE_CONFLICT,
                serverVersion = 4,
                serverPayloadJson = fxRatePayload("r2", rateMicros = 900_000, version = 4).toString(),
                conflictReason = "duplicate_fx_rate",
            ),
        )

        store.applyPushResult(
            PushResponseDto(
                applied = listOf(AppliedMutationDto("m1", "r1", version = 2, seq = 10)),
            ),
        )
        assertEquals(2, store.fxRate("r1")?.version)
        assertTrue(store.outboxForEntity("r1").isEmpty())
        assertEquals(1, store.observeFxRateOutbox().first().size)

        store.retryConflict("m2")
        val retried = store.outboxForEntity("r2").single()
        assertEquals("update", retried.op)
        assertEquals(4, retried.baseVersion)
        assertEquals(OutboxMutationEntity.STATE_PENDING, retried.state)

        store.putOutbox(
            OutboxMutationEntity(
                mutationId = "m3",
                clientId = "client-1",
                entity = "fx_rate",
                entityId = "r2",
                op = "update",
                baseVersion = 4,
                payloadJson = "{\"rate_micros\":910000}",
                createdAt = 3,
                state = OutboxMutationEntity.STATE_CONFLICT,
                serverVersion = 4,
                serverPayloadJson = fxRatePayload("r2", rateMicros = 900_000, version = 4).toString(),
                conflictReason = "stale_base_version",
            ),
        )
        store.useServer("m3")
        val serverRow = store.fxRate("r2")
        assertEquals(900_000L, serverRow?.rateMicros)
        assertEquals(4, serverRow?.version)
        assertTrue(store.observeConflicts().first().isEmpty())
    }

    @Test
    fun useServerWithoutPayloadDropsTheLocalFxRate() = runTest {
        store.upsertFxRate(
            FxRateEntity(
                id = "r1",
                fromCurrency = "USD",
                toCurrency = "EUR",
                rateDate = "2026-05-01",
                rateMicros = 800_000,
                version = 1,
            ),
        )
        store.putOutbox(
            OutboxMutationEntity(
                mutationId = "m1",
                clientId = "client-1",
                entity = "fx_rate",
                entityId = "r1",
                op = "create",
                baseVersion = 0,
                payloadJson = "{}",
                createdAt = 1,
                state = OutboxMutationEntity.STATE_CONFLICT,
                conflictReason = "duplicate_fx_rate",
            ),
        )

        store.useServer("m1")

        assertNull(store.fxRate("r1"))
        assertTrue(store.allFxRates().isEmpty())
    }

    private fun tx(id: String, date: String) = TransactionEntity(
        id = id,
        accountId = "a1",
        date = date,
        amountMinor = -100,
        currency = "EUR",
        version = 1,
        createdAt = date + "T00:00:00Z",
    )

    private fun outbox(
        mutationId: String,
        entityId: String,
        state: String,
    ) = OutboxMutationEntity(
        mutationId = mutationId,
        clientId = "client-1",
        entity = "transaction",
        entityId = entityId,
        op = "update",
        baseVersion = 1,
        payloadJson = "{}",
        createdAt = 1,
        state = state,
    )

    private fun accountPayload(id: String): JsonObject = buildJsonObject {
        put("id", id)
        put("name", "Checking")
        put("type", "checking")
        put("currency", "EUR")
        put("opening_balance_minor", 0)
        put("version", 1)
        put("created_at", "2026-01-01T00:00:00Z")
        put("updated_at", "2026-01-01T00:00:00Z")
        put("deleted_at", JsonNull)
    }

    private fun fxRatePayload(
        id: String,
        rateMicros: Long = 800_000,
        version: Int = 1,
    ): JsonObject = buildJsonObject {
        put("id", id)
        put("from_currency", "USD")
        put("to_currency", "EUR")
        put("rate_date", "2026-05-01")
        put("rate_micros", rateMicros)
        put("version", version)
        put("created_at", "2026-05-01T00:00:00Z")
        put("updated_at", "2026-05-01T00:00:00Z")
        put("deleted_at", JsonNull)
    }

    private fun transactionPayload(
        id: String,
        accountId: String,
        amountMinor: Long = -100,
        counterparty: String? = null,
    ): JsonObject = buildJsonObject {
        put("id", id)
        put("account_id", accountId)
        put("date", "2026-01-01")
        put("amount_minor", amountMinor)
        put("currency", "EUR")
        counterparty?.let { put("counterparty", it) }
        put("source", "manual")
        put("version", 1)
        put("created_at", "2026-01-01T00:00:00Z")
        put("updated_at", "2026-01-01T00:00:00Z")
    }
}
