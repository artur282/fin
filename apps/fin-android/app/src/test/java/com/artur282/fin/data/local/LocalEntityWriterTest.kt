package com.artur282.fin.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.TransactionEntity
import com.artur282.fin.data.sync.SyncGate
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class LocalEntityWriterTest {

    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore
    private lateinit var writer: LocalEntityWriter

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = LocalStore(db)
        writer = LocalEntityWriter(
            store = store,
            gate = SyncGate(),
            today = { LocalDate.of(2026, 12, 29) },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun categoryCreateUpdateDeleteQueueCoalescedOutboxMutations() = runTest {
        val created = writer.createCategory("  Food  ", "expense", "needs")
        assertEquals("Food", created.name)
        assertEquals("needs", created.bucket)
        var outbox = store.outboxForEntity(created.id).single()
        assertEquals("create", outbox.op)
        assertEquals(0, outbox.baseVersion)
        val createPayload = Json.parseToJsonElement(outbox.payloadJson).jsonObject
        assertEquals("needs", createPayload["bucket"]?.toString()?.trim('"'))

        val updated = writer.updateCategory(created.id, "Dining", "expense", "wants")
        assertEquals("wants", store.category(created.id)?.bucket)
        assertEquals("Dining", updated.name)
        outbox = store.outboxForEntity(created.id).single()
        assertEquals("create", outbox.op)
        assertEquals("wants", Json.parseToJsonElement(outbox.payloadJson).jsonObject["bucket"]?.toString()?.trim('"'))

        writer.deleteCategory(created.id)
        assertEquals(null, store.category(created.id))
        assertTrue(store.outboxForEntity(created.id).isEmpty())
    }

    @Test
    fun categoryInUseCannotBeDeleted() = runTest {
        val category = writer.createCategory("Food", "expense", null)
        store.putAccount(AccountEntity(id = "a1", name = "Cash", type = "cash", currency = "EUR"))
        store.upsertTransaction(
            TransactionEntity(
                id = "t1",
                accountId = "a1",
                date = "2026-12-01",
                amountMinor = -100,
                currency = "EUR",
                categoryId = category.id,
            ),
        )
        val failure = runCatching { writer.deleteCategory(category.id) }
        assertTrue(failure.isFailure)
        assertEquals("category is in use", failure.exceptionOrNull()?.message)
        assertNotNull(store.category(category.id))
    }

    @Test
    fun categoryRejectsInvalidBucketAndKind() = runTest {
        val invalidBucket = runCatching { writer.createCategory("Food", "expense", "luxury") }
        assertEquals("bucket must be needs, wants or savings", invalidBucket.exceptionOrNull()?.message)
        val blankName = runCatching { writer.createCategory("   ", "expense", null) }
        assertEquals("Name must be 1 to 80 characters", blankName.exceptionOrNull()?.message)
    }

    @Test
    fun budgetCrudValidatesCategoryPeriodAndAmount() = runTest {
        val category = writer.createCategory("Food", "expense", null)
        val budget = writer.createBudget(category.id, "week", 5000, "eur", false)
        assertEquals("EUR", budget.currency)
        assertEquals("week", budget.period)
        val payload = Json.parseToJsonElement(store.outboxForEntity(budget.id).single().payloadJson).jsonObject
        assertEquals("week", payload["period"]?.toString()?.trim('"'))

        val updated = writer.updateBudget(budget.id, null, "month", 6000, "EUR", true)
        assertEquals(null, updated.categoryId)
        assertEquals(6000L, store.budget(budget.id)?.amountMinor)
        assertEquals("create", store.outboxForEntity(budget.id).single().op)

        writer.deleteBudget(budget.id)
        assertEquals(null, store.budget(budget.id))
        assertTrue(store.outboxForEntity(budget.id).isEmpty())

        assertEquals(
            "category not found",
            runCatching { writer.createBudget("missing", "month", 100, "EUR", false) }
                .exceptionOrNull()?.message,
        )
        assertEquals(
            "Amount must be greater than zero",
            runCatching { writer.createBudget(null, "month", 0, "EUR", false) }
                .exceptionOrNull()?.message,
        )
        assertEquals(
            "period must be week, month, quarter or year",
            runCatching { writer.createBudget(null, "day", 100, "EUR", false) }
                .exceptionOrNull()?.message,
        )
    }

    @Test
    fun goalValidatesLinkedAccountCurrencyAndPastDates() = runTest {
        store.putAccount(
            AccountEntity(id = "a1", name = "Cash", type = "cash", currency = "USD"),
        )
        val goal = writer.createGoal("Trip", 100000, "usd", "2027-06-01", "a1", 10)
        assertEquals("USD", goal.currency)
        assertEquals(10, goal.priority)
        val payload = Json.parseToJsonElement(store.outboxForEntity(goal.id).single().payloadJson).jsonObject
        assertEquals("10", payload["priority"]?.toString())
        assertEquals("a1", payload["account_id"]?.toString()?.trim('"'))

        val mismatch = runCatching {
            writer.createGoal("Trip", 100000, "EUR", "2027-06-01", "a1")
        }
        assertEquals(
            "goal currency must match the linked account currency",
            mismatch.exceptionOrNull()?.message,
        )
        val past = runCatching {
            writer.createGoal("Trip", 100000, "USD", "2026-01-01", null)
        }
        assertEquals("Target date must not be in the past", past.exceptionOrNull()?.message)
        val unchangedPast = writer.createGoal("Old", 5000, "USD", "2026-12-29", null)
        val updated = writer.updateGoal(unchangedPast.id, "Old", 6000, "USD", "2026-12-29", null)
        assertEquals(6000L, updated.targetMinor)
        assertEquals("create", store.outboxForEntity(goal.id).single().op)
    }

    @Test
    fun subscriptionCrudCarriesDirectionAndCoalescesUpdates() = runTest {
        val created = writer.createSubscription(
            merchant = "Salary",
            amountMinor = 500000,
            currency = "eur",
            cadence = "monthly",
            nextRenewal = "2027-01-01",
            status = "confirmed",
            confidence = 100,
            direction = "income",
        )
        assertEquals("income", created.direction)
        val payload = Json.parseToJsonElement(store.outboxForEntity(created.id).single().payloadJson).jsonObject
        assertEquals("income", payload["direction"]?.toString()?.trim('"'))
        assertEquals("confirmed", payload["status"]?.toString()?.trim('"'))

        val updated = writer.updateSubscription(
            id = created.id,
            merchant = "Salary Inc",
            amountMinor = 550000,
            status = "confirmed",
            direction = "income",
        )
        assertEquals("Salary Inc", updated.merchant)
        assertEquals(550000L, store.subscription(created.id)?.amountMinor)
        assertEquals("create", store.outboxForEntity(created.id).single().op)
        assertEquals(
            "direction must be expense or income",
            runCatching {
                writer.createSubscription("Bad", 100, "EUR", "monthly", "2027-01-01", direction = "other")
            }.exceptionOrNull()?.message,
        )
        assertEquals(
            "Merchant must be 1 to 160 characters",
            runCatching {
                writer.createSubscription(" ", 100, "EUR", "monthly", "2027-01-01")
            }.exceptionOrNull()?.message,
        )
    }

    @Test
    fun syncedRowCoalescesUpdateThenDeleteIntoOutboxMutation() = runTest {
        val category = writer.createCategory("Food", "expense", null)
        val mutationId = store.outboxForEntity(category.id).single().mutationId
        store.applyPushResult(
            com.artur282.fin.data.api.PushResponseDto(
                applied = listOf(
                    com.artur282.fin.data.api.AppliedMutationDto(
                        mutationId,
                        category.id,
                        version = 1,
                        seq = 1,
                    ),
                ),
            ),
        )
        val updated = writer.updateCategory(category.id, "Food 2", "expense", null)
        assertEquals(1, updated.version)
        val update = store.outboxForEntity(category.id).single()
        assertEquals("update", update.op)
        assertEquals(1, update.baseVersion)

        writer.deleteCategory(category.id)
        val delete = store.outboxForEntity(category.id).single()
        assertEquals("delete", delete.op)
        assertEquals("{}", delete.payloadJson)
        assertNotNull(store.category(category.id)?.deletedAt)
    }
}
