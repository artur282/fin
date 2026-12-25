package com.artur282.fin.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.TransactionEntity
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class LocalSeedRepositoryTest {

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
    fun seedsOneCashAccountAndTheSevenStarterCategories() = runTest {
        assertTrue(LocalSeedRepository(store).seedIfEmpty("EUR"))

        val accounts = store.allAccounts()
        assertEquals(1, accounts.size)
        val cash = accounts.single()
        assertEquals("Cash", cash.name)
        assertEquals("cash", cash.type)
        assertEquals("EUR", cash.currency)
        assertEquals(0L, cash.openingBalanceMinor)
        assertEquals(null, cash.archivedAt)

        val categories = store.activeCategories()
        assertEquals(
            listOf(
                "Entertainment",
                "Groceries",
                "Rent",
                "Salary",
                "Transfer",
                "Transport",
                "Utilities",
            ),
            categories.map { it.name }.sorted(),
        )
        assertEquals("income", categories.single { it.name == "Salary" }.kind)
        assertEquals("transfer", categories.single { it.name == "Transfer" }.kind)
        assertEquals(5, categories.count { it.kind == "expense" })
        assertEquals(1, categories.count { it.kind == "income" })
        assertTrue(categories.all { it.parentId == null })
    }

    @Test
    fun seedRowsAreNormalLocalCreatesQueuedOnceEach() = runTest {
        LocalSeedRepository(store).seedIfEmpty("EUR")

        val outbox = store.pendingMutations(50)
        assertEquals(8, outbox.size)
        assertTrue(outbox.all { it.op == "create" && it.baseVersion == 0 })
        assertEquals(1, outbox.count { it.entity == "account" })
        assertEquals(7, outbox.count { it.entity == "category" })
        assertEquals(outbox.size, outbox.map { it.entityId }.toSet().size)
        assertTrue(outbox.all { it.clientId == store.clientId() })
        // The local rows are readable before any server answers.
        assertEquals(1, store.allAccounts().size)
        assertEquals(7, store.activeCategories().size)
    }

    @Test
    fun syncStarterCurrencyUpdatesThePristineCashAccountAndItsOutboxPayload() = runTest {
        val seed = LocalSeedRepository(store)
        seed.seedIfEmpty("EUR")

        assertTrue(seed.syncStarterCurrency("usdc"))

        assertEquals("USDC", store.allAccounts().single().currency)
        val accountMutation = store.pendingMutations(50).single { it.entity == "account" }
        assertTrue(accountMutation.payloadJson.contains("\"currency\":\"USDC\""))
    }

    @Test
    fun syncStarterCurrencyLeavesAnAccountWithTransactionsAlone() = runTest {
        val seed = LocalSeedRepository(store)
        seed.seedIfEmpty("EUR")
        val account = store.allAccounts().single()
        store.upsertTransaction(
            TransactionEntity(
                id = "tx-1",
                accountId = account.id,
                date = "2026-12-25",
                amountMinor = -1200,
                currency = "EUR",
                counterparty = "Shop",
                description = null,
                categoryId = null,
                notes = null,
                source = "android",
                externalId = null,
                version = 0,
                createdAt = "2026-12-25T00:00:00Z",
                updatedAt = "2026-12-25T00:00:00Z",
                deletedAt = null,
            ),
        )

        assertFalse(seed.syncStarterCurrency("USDC"))
        assertEquals("EUR", store.allAccounts().single().currency)
    }

    @Test
    fun seedPayloadsMatchTheCreateSchemas() = runTest {
        LocalSeedRepository(store).seedIfEmpty("ARS")

        val outbox = store.pendingMutations(50)
        val account = Json.parseToJsonElement(
            outbox.single { it.entity == "account" }.payloadJson,
        ).jsonObject
        assertEquals(
            setOf(
                "name",
                "type",
                "currency",
                "institution",
                "opening_balance_minor",
                "archived",
            ),
            account.keys,
        )
        assertEquals("\"Cash\"", account["name"].toString())
        assertEquals("\"cash\"", account["type"].toString())
        assertEquals("\"ARS\"", account["currency"].toString())
        assertEquals("0", account["opening_balance_minor"].toString())
        assertEquals("false", account["archived"].toString())

        val salary = Json.parseToJsonElement(
            outbox.single { it.entityId == store.activeCategories().single { it.name == "Salary" }.id }
                .payloadJson,
        ).jsonObject
        assertEquals(setOf("name", "kind", "parent_id", "color"), salary.keys)
        assertEquals("\"income\"", salary["kind"].toString())
    }

    @Test
    fun aSecondInitIsANoOp() = runTest {
        val seed = LocalSeedRepository(store)
        assertTrue(seed.seedIfEmpty("EUR"))
        val before = store.pendingMutations(50).map { it.mutationId }.toSet()

        assertFalse(seed.seedIfEmpty("EUR"))

        assertEquals(1, store.allAccounts().size)
        assertEquals(7, store.activeCategories().size)
        assertEquals(8, store.pendingMutations(50).size)
        assertEquals(before, store.pendingMutations(50).map { it.mutationId }.toSet())
    }

    @Test
    fun aLedgerWithRowsIsNeverSeeded() = runTest {
        store.upsertTransaction(
            TransactionEntity(
                id = "t1",
                accountId = "a1",
                date = "2026-01-01",
                amountMinor = -100,
                currency = "EUR",
            ),
        )

        assertFalse(LocalSeedRepository(store).seedIfEmpty("EUR"))

        assertTrue(store.allAccounts().isEmpty())
        assertTrue(store.activeCategories().isEmpty())
        assertTrue(store.pendingMutations(10).isEmpty())
    }
}
