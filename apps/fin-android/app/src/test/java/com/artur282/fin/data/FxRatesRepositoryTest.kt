package com.artur282.fin.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.api.AppliedMutationDto
import com.artur282.fin.data.api.PushResponseDto
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.OutboxMutationEntity
import com.artur282.fin.data.sync.SyncGate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** S4: local FX rate management writes the mirror and outbox like moves/accounts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class FxRatesRepositoryTest {

    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore
    private lateinit var repository: FxRatesRepository
    private var ids = 0

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = LocalStore(db)
        repository = FxRatesRepository(
            store = store,
            gate = SyncGate(),
            now = { "2026-12-14T10:00:00Z" },
            nowMillis = { 1_000L },
            newId = { "00000000-0000-4000-8000-" + (++ids).toString().padStart(12, '0') },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun createWritesTheRowAndTheExactCreateMutation() = runTest {
        val id = repository.create(
            FxRateInput(
                fromCurrency = " usd ",
                toCurrency = "eur",
                rateDate = "2026-05-01",
                rateMicros = 800_000,
            ),
        )

        val row = store.fxRate(id)!!
        assertEquals("USD", row.fromCurrency)
        assertEquals("EUR", row.toCurrency)
        assertEquals("2026-05-01", row.rateDate)
        assertEquals(800_000L, row.rateMicros)
        assertEquals(0, row.version)
        assertEquals("2026-12-14T10:00:00Z", row.createdAt)
        assertEquals("2026-12-14T10:00:00Z", row.updatedAt)
        assertNull(row.deletedAt)
        assertEquals(listOf(id), store.observeFxRates().first().map { it.id })

        val mutation = store.outboxForEntity(id).single()
        assertEquals("fx_rate", mutation.entity)
        assertEquals("create", mutation.op)
        assertEquals(0, mutation.baseVersion)
        assertEquals(store.clientId(), mutation.clientId)
        val payload = Json.parseToJsonElement(mutation.payloadJson).jsonObject
        assertEquals(
            setOf("from_currency", "to_currency", "rate_date", "rate_micros"),
            payload.keys,
        )
        assertEquals("USD", payload.getValue("from_currency").jsonPrimitive.content)
        assertEquals("EUR", payload.getValue("to_currency").jsonPrimitive.content)
        assertEquals("2026-05-01", payload.getValue("rate_date").jsonPrimitive.content)
        assertEquals("800000", payload.getValue("rate_micros").jsonPrimitive.content)
    }

    @Test
    fun invalidRatesAndPairsAreRejectedWithoutWriting() = runTest {
        val cases = listOf(
            FxRateInput("US", "EUR", "2026-05-01", 800_000) to
                "From currency must be a 3-10 character code",
            FxRateInput("USD", "TOOLONGCODE1", "2026-05-01", 800_000) to
                "To currency must be a 3-10 character code",
            FxRateInput("usd", "USD", "2026-05-01", 800_000) to
                "From and to currencies must differ",
            FxRateInput("USD", "EUR", "2026-02-30", 800_000) to
                "Date must be YYYY-MM-DD",
            FxRateInput("USD", "EUR", "2026-05-01", 0) to
                "Rate must be greater than zero",
            FxRateInput("USD", "EUR", "2026-05-01", -1) to
                "Rate must be greater than zero",
        )

        cases.forEach { (input, expected) ->
            val failure = runCatching { repository.create(input) }.exceptionOrNull()
            assertTrue("expected failure for $input, got $failure", failure is IllegalArgumentException)
            assertEquals(expected, failure?.message)
        }
        assertTrue(store.allFxRates().isEmpty())
        assertTrue(store.pendingMutations(20).isEmpty())
    }

    @Test
    fun duplicateActivePairAndDateIsRejected() = runTest {
        repository.create(FxRateInput("USD", "EUR", "2026-05-01", 800_000))

        val failure = runCatching {
            repository.create(FxRateInput("usd", "eur", "2026-05-01", 900_000))
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertEquals(
            "An active FX rate already exists for this pair and date",
            failure?.message,
        )
        assertEquals(1, store.allFxRates().size)
        assertEquals(1, store.pendingMutations(20).size)
    }

    @Test
    fun deletingAPendingCreateDropsBothSides() = runTest {
        val id = repository.create(FxRateInput("USD", "EUR", "2026-05-01", 800_000))

        repository.delete(id)

        assertNull(store.fxRate(id))
        assertTrue(store.allFxRates().isEmpty())
        assertTrue(store.outboxForEntity(id).isEmpty())

        // The freed pair/date can be created again.
        val again = repository.create(FxRateInput("USD", "EUR", "2026-05-01", 900_000))
        assertNotEquals(id, again)
        assertEquals(1, store.allFxRates().size)
    }

    @Test
    fun deletingASyncedRateSoftDeletesAndQueuesADeleteMutation() = runTest {
        val id = repository.create(FxRateInput("USD", "EUR", "2026-05-01", 800_000))
        val create = store.outboxForEntity(id).single()
        store.applyPushResult(
            PushResponseDto(
                applied = listOf(AppliedMutationDto(create.mutationId, id, version = 1, seq = 2)),
            ),
        )
        assertEquals(1, store.fxRate(id)?.version)
        assertTrue(store.outboxForEntity(id).isEmpty())

        repository.delete(id)

        val row = store.fxRate(id)
        assertNotNull(row?.deletedAt)
        assertEquals("2026-12-14T10:00:00Z", row?.updatedAt)
        assertTrue(store.observeFxRates().first().isEmpty())
        val delete = store.outboxForEntity(id).single()
        assertEquals("fx_rate", delete.entity)
        assertEquals("delete", delete.op)
        assertEquals(1, delete.baseVersion)
        assertEquals("{}", delete.payloadJson)
    }

    @Test
    fun deletingAConflictedRateRefusesBeforeTouchingTheRow() = runTest {
        val id = repository.create(FxRateInput("USD", "EUR", "2026-05-01", 800_000))
        val mutation = store.outboxForEntity(id).single()
        store.putOutbox(
            mutation.copy(
                state = OutboxMutationEntity.STATE_CONFLICT,
                conflictReason = "duplicate_fx_rate",
            ),
        )

        val failure = runCatching { repository.delete(id) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertEquals("Resolve the conflict on this FX rate first", failure?.message)
        assertNull(store.fxRate(id)?.deletedAt)
        assertEquals(1, store.observeFxRates().first().size)
    }

    @Test
    fun deletingAMissingRateFails() = runTest {
        val failure = runCatching { repository.delete("missing") }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertEquals("FX rate not found", failure?.message)
    }

    @Test
    fun updatingAPendingCreateCoalescesIntoTheSameCreateMutation() = runTest {
        val id = repository.create(FxRateInput("USD", "EUR", "2026-05-01", 800_000))

        repository.update(id, FxRateInput("EUR", "USD", "2026-05-02", 1_250_000))

        val row = store.fxRate(id)!!
        assertEquals("EUR", row.fromCurrency)
        assertEquals("USD", row.toCurrency)
        assertEquals("2026-05-02", row.rateDate)
        assertEquals(1_250_000L, row.rateMicros)
        val mutation = store.outboxForEntity(id).single()
        assertEquals("create", mutation.op)
        val payload = Json.parseToJsonElement(mutation.payloadJson).jsonObject
        assertEquals("EUR", payload["from_currency"]?.jsonPrimitive?.content)
        assertEquals("1250000", payload["rate_micros"]?.jsonPrimitive?.content)
    }

    @Test
    fun updatingASyncedRateQueuesOneUpdateAtItsServerVersion() = runTest {
        val id = repository.create(FxRateInput("USD", "EUR", "2026-05-01", 800_000))
        val create = store.outboxForEntity(id).single()
        store.applyPushResult(
            PushResponseDto(
                applied = listOf(AppliedMutationDto(create.mutationId, id, version = 1, seq = 2)),
            ),
        )

        repository.update(id, FxRateInput("USD", "EUR", "2026-05-01", 900_000))
        repository.update(id, FxRateInput("USD", "EUR", "2026-05-01", 950_000))

        val mutation = store.outboxForEntity(id).single()
        assertEquals("update", mutation.op)
        assertEquals(1, mutation.baseVersion)
        val payload = Json.parseToJsonElement(mutation.payloadJson).jsonObject
        assertEquals("950000", payload["rate_micros"]?.jsonPrimitive?.content)
        assertEquals(950_000L, store.fxRate(id)?.rateMicros)
    }

    @Test
    fun updatingOntoAnotherActivePairAndDateIsRejected() = runTest {
        repository.create(FxRateInput("USD", "EUR", "2026-05-01", 800_000))
        val id = repository.create(FxRateInput("GBP", "EUR", "2026-05-01", 900_000))
        val before = store.fxRate(id)

        val failure = runCatching {
            repository.update(id, FxRateInput("USD", "EUR", "2026-05-01", 950_000))
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertEquals("An active FX rate already exists for this pair and date", failure?.message)
        assertEquals(before, store.fxRate(id))
    }
}
