package com.artur282.fin.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.api.TransferCreateRequest
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.BudgetEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.FxRateEntity
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.OutboxMutationEntity
import com.artur282.fin.data.db.TransactionEntity
import com.artur282.fin.data.sync.SyncGate
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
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
@Config(sdk = [36], application = android.app.Application::class)
class LocalTransfersTest {

    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore
    private lateinit var gate: SyncGate

    private val stamp = "2026-12-29T12:00:00Z"

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = LocalStore(db)
        gate = SyncGate()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun seedAccount(
        id: String,
        name: String,
        currency: String,
        openingBalanceMinor: Long = 0,
        deletedAt: String? = null,
    ) {
        store.putAccount(
            AccountEntity(
                id = id,
                name = name,
                type = "checking",
                currency = currency,
                openingBalanceMinor = openingBalanceMinor,
                deletedAt = deletedAt,
            ),
        )
    }

    private suspend fun insertTransaction(
        id: String,
        accountId: String,
        date: String,
        amountMinor: Long,
        currency: String = "EUR",
        transferId: String? = null,
        source: String = "transfer",
        description: String? = null,
        notes: String? = null,
        deletedAt: String? = null,
    ) {
        store.upsertTransaction(
            TransactionEntity(
                id = id,
                accountId = accountId,
                date = date,
                amountMinor = amountMinor,
                currency = currency,
                description = description,
                notes = notes,
                source = source,
                transferId = transferId,
                version = 0,
                createdAt = stamp,
                updatedAt = stamp,
                deletedAt = deletedAt,
            ),
        )
    }

    private suspend fun failureMessage(block: suspend () -> Unit): String? =
        runCatching { block() }.exceptionOrNull()?.message

    @Test
    fun sameCurrencyTransferCreatesLinkedLegsWithoutOutboxAndReturnsDto() = runTest {
        seedAccount("a1", "BCV", "EUR", openingBalanceMinor = 100_000)
        seedAccount("a2", "Cash", "EUR")
        val dto = LocalTransfers.create(
            store = store,
            gate = gate,
            request = TransferCreateRequest(
                fromAccountId = "a1",
                toAccountId = "a2",
                date = "2026-12-10",
                amountMinor = 10_000,
                description = "Move",
                notes = "N",
            ),
            now = { stamp },
        )

        assertNotNull(dto.id)
        assertEquals("a1", dto.fromAccountId)
        assertEquals("a2", dto.toAccountId)
        assertEquals("2026-12-10", dto.date)
        assertEquals(10_000L, dto.amountMinor)
        assertEquals(10_000L, dto.toAmountMinor)
        assertEquals("EUR", dto.fromCurrency)
        assertEquals("EUR", dto.toCurrency)
        assertEquals(1_000_000L, dto.rateMicros)
        assertTrue(dto.sourceTransactionId != dto.targetTransactionId)

        val legs = store.allTransactions().filter { it.transferId == dto.id }
        assertEquals(2, legs.size)

        val source = store.transaction(dto.sourceTransactionId)!!
        assertNotNull(source)
        assertEquals("a1", source.accountId)
        assertEquals("2026-12-10", source.date)
        assertEquals(-10_000L, source.amountMinor)
        assertEquals("EUR", source.currency)
        assertEquals("Cash", source.counterparty)
        assertEquals("Move", source.description)
        assertNull(source.categoryId)
        assertEquals("N", source.notes)
        assertEquals("transfer", source.source)
        assertNull(source.externalId)
        assertEquals(dto.id, source.transferId)
        assertEquals(0, source.version)
        assertEquals(stamp, source.createdAt)
        assertEquals(stamp, source.updatedAt)
        assertNull(source.deletedAt)

        val target = store.transaction(dto.targetTransactionId)!!
        assertNotNull(target)
        assertEquals("a2", target.accountId)
        assertEquals("2026-12-10", target.date)
        assertEquals(10_000L, target.amountMinor)
        assertEquals("EUR", target.currency)
        assertEquals("BCV", target.counterparty)
        assertEquals("Move", target.description)
        assertNull(target.categoryId)
        assertEquals("N", target.notes)
        assertEquals("transfer", target.source)
        assertNull(target.externalId)
        assertEquals(dto.id, target.transferId)
        assertEquals(0, target.version)
        assertEquals(stamp, target.createdAt)
        assertEquals(stamp, target.updatedAt)
        assertNull(target.deletedAt)

        assertTrue(store.outboxForEntity(dto.sourceTransactionId).isEmpty())
        assertTrue(store.outboxForEntity(dto.targetTransactionId).isEmpty())
        assertTrue(store.pendingMutations(100).isEmpty())

        assertEquals(
            listOf(
                TransferCreateRequest(
                    fromAccountId = "a1",
                    toAccountId = "a2",
                    date = "2026-12-10",
                    amountMinor = 10_000,
                    toAmountMinor = 10_000,
                    description = "Move",
                    notes = "N",
                ),
            ),
            LocalTransfers.pendingUploads(store),
        )
    }

    @Test
    fun sameCurrencyDefaultsDescriptionAndAcceptsEqualToAmount() = runTest {
        seedAccount("a1", "BCV", "EUR")
        seedAccount("a2", "Cash", "EUR")
        val defaulted = LocalTransfers.create(
            store = store,
            gate = gate,
            request = TransferCreateRequest(
                fromAccountId = "a1",
                toAccountId = "a2",
                date = "2026-12-10",
                amountMinor = 5_000,
                toAmountMinor = 5_000,
            ),
            now = { stamp },
        )
        assertEquals(5_000L, defaulted.toAmountMinor)
        assertEquals(1_000_000L, defaulted.rateMicros)
        assertEquals("Transfer to Cash", store.transaction(defaulted.sourceTransactionId)!!.description)
        assertEquals("Transfer to Cash", store.transaction(defaulted.targetTransactionId)!!.description)

        val blank = LocalTransfers.create(
            store = store,
            gate = gate,
            request = TransferCreateRequest(
                fromAccountId = "a1",
                toAccountId = "a2",
                date = "2026-12-11",
                amountMinor = 1_000,
                description = "",
            ),
            now = { stamp },
        )
        assertEquals("Transfer to Cash", store.transaction(blank.sourceTransactionId)!!.description)
    }

    @Test
    fun crossCurrencyWithExplicitToAmountComputesRateWithHalfAwayRounding() = runTest {
        seedAccount("eur", "BCV", "EUR")
        seedAccount("usd", "USDT", "USD")
        val dto = LocalTransfers.create(
            store = store,
            gate = gate,
            request = TransferCreateRequest(
                fromAccountId = "eur",
                toAccountId = "usd",
                date = "2026-12-10",
                amountMinor = 10_000,
                toAmountMinor = 12_500,
                description = "Pase a USDT",
            ),
            now = { stamp },
        )
        assertEquals(12_500L, dto.toAmountMinor)
        assertEquals("EUR", dto.fromCurrency)
        assertEquals("USD", dto.toCurrency)
        assertEquals(1_250_000L, dto.rateMicros)
        assertEquals(-10_000L, store.transaction(dto.sourceTransactionId)!!.amountMinor)
        assertEquals("EUR", store.transaction(dto.sourceTransactionId)!!.currency)
        assertEquals(12_500L, store.transaction(dto.targetTransactionId)!!.amountMinor)
        assertEquals("USD", store.transaction(dto.targetTransactionId)!!.currency)

        val rounded = LocalTransfers.create(
            store = store,
            gate = gate,
            request = TransferCreateRequest(
                fromAccountId = "eur",
                toAccountId = "usd",
                date = "2026-12-10",
                amountMinor = 3,
                toAmountMinor = 2,
            ),
            now = { stamp },
        )
        assertEquals(2L, rounded.toAmountMinor)
        assertEquals(666_667L, rounded.rateMicros)
    }

    @Test
    fun crossCurrencyWithoutToAmountUsesStoredFxOnOrBeforeDate() = runTest {
        seedAccount("eur", "BCV", "EUR")
        seedAccount("usd", "USDT", "USD")
        seedAccount("gbp", "London", "GBP")
        store.upsertFxRate(
            FxRateEntity(
                id = "fx-old",
                fromCurrency = "EUR",
                toCurrency = "USD",
                rateDate = "2026-11-01",
                rateMicros = 1_000_000,
            ),
        )
        store.upsertFxRate(
            FxRateEntity(
                id = "fx-used",
                fromCurrency = "EUR",
                toCurrency = "USD",
                rateDate = "2026-12-01",
                rateMicros = 1_250_000,
            ),
        )
        store.upsertFxRate(
            FxRateEntity(
                id = "fx-future",
                fromCurrency = "EUR",
                toCurrency = "USD",
                rateDate = "2026-12-20",
                rateMicros = 2_000_000,
            ),
        )
        // Stored opposite direction: GBP -> EUR 0.8 resolves EUR -> GBP reciprocally.
        store.upsertFxRate(
            FxRateEntity(
                id = "fx-reverse",
                fromCurrency = "GBP",
                toCurrency = "EUR",
                rateDate = "2026-12-01",
                rateMicros = 800_000,
            ),
        )

        val dto = LocalTransfers.create(
            store = store,
            gate = gate,
            request = TransferCreateRequest(
                fromAccountId = "eur",
                toAccountId = "usd",
                date = "2026-12-10",
                amountMinor = 10_000,
                description = "Pase a USDT",
            ),
            now = { stamp },
        )
        assertEquals(12_500L, dto.toAmountMinor)
        assertEquals(1_250_000L, dto.rateMicros)
        assertEquals(12_500L, store.transaction(dto.targetTransactionId)!!.amountMinor)

        val reciprocal = LocalTransfers.create(
            store = store,
            gate = gate,
            request = TransferCreateRequest(
                fromAccountId = "eur",
                toAccountId = "gbp",
                date = "2026-12-10",
                amountMinor = 10_000,
            ),
            now = { stamp },
        )
        assertEquals(12_500L, reciprocal.toAmountMinor)
        assertEquals(1_250_000L, reciprocal.rateMicros)
        assertEquals("GBP", reciprocal.toCurrency)
        assertEquals(12_500L, store.transaction(reciprocal.targetTransactionId)!!.amountMinor)
    }

    @Test
    fun crossCurrencyMissingFxAndZeroConvertedAmountThrowServerMessages() = runTest {
        seedAccount("eur", "BCV", "EUR")
        seedAccount("usd", "USDT", "USD")
        store.upsertFxRate(
            FxRateEntity(
                id = "fx-future",
                fromCurrency = "EUR",
                toCurrency = "USD",
                rateDate = "2026-12-20",
                rateMicros = 1_250_000,
            ),
        )
        assertEquals(
            "no FX rate applies on this date; provide to_amount_minor",
            failureMessage {
                LocalTransfers.create(
                    store,
                    gate,
                    TransferCreateRequest("eur", "usd", "2026-12-10", 10_000),
                )
            },
        )
        assertTrue(store.allTransactions().isEmpty())

        store.upsertFxRate(
            FxRateEntity(
                id = "fx-tiny",
                fromCurrency = "EUR",
                toCurrency = "USD",
                rateDate = "2026-12-01",
                rateMicros = 1,
            ),
        )
        assertEquals(
            "converted amount must be positive",
            failureMessage {
                LocalTransfers.create(
                    store,
                    gate,
                    TransferCreateRequest("eur", "usd", "2026-12-10", 1),
                )
            },
        )
        assertTrue(store.allTransactions().isEmpty())
    }

    @Test
    fun validationErrorsMatchServerMessages() = runTest {
        seedAccount("a1", "BCV", "EUR")
        seedAccount("a2", "Cash", "EUR")
        seedAccount("deleted", "Old", "EUR", deletedAt = stamp)
        val base = TransferCreateRequest("a1", "a2", "2026-12-10", 1_000)

        assertEquals(
            "from and to accounts must differ",
            failureMessage {
                LocalTransfers.create(store, gate, base.copy(toAccountId = "a1"))
            },
        )
        assertEquals(
            "source account not found",
            failureMessage {
                LocalTransfers.create(store, gate, base.copy(fromAccountId = "missing"))
            },
        )
        assertEquals(
            "target account not found",
            failureMessage {
                LocalTransfers.create(store, gate, base.copy(toAccountId = "missing"))
            },
        )
        assertEquals(
            "source account not found",
            failureMessage {
                LocalTransfers.create(store, gate, base.copy(fromAccountId = "deleted"))
            },
        )
        assertEquals(
            "target account not found",
            failureMessage {
                LocalTransfers.create(store, gate, base.copy(toAccountId = "deleted"))
            },
        )
        assertEquals(
            "Date must be YYYY-MM-DD",
            failureMessage {
                LocalTransfers.create(store, gate, base.copy(date = "2026-13-40"))
            },
        )
        assertEquals(
            "Amount must be greater than zero",
            failureMessage {
                LocalTransfers.create(store, gate, base.copy(amountMinor = 0))
            },
        )
        assertEquals(
            "Amount must be greater than zero",
            failureMessage {
                LocalTransfers.create(store, gate, base.copy(amountMinor = -10))
            },
        )
        assertEquals(
            "To amount must be greater than zero",
            failureMessage {
                LocalTransfers.create(store, gate, base.copy(toAmountMinor = 0))
            },
        )
        assertEquals(
            "Description must be at most 200 characters",
            failureMessage {
                LocalTransfers.create(store, gate, base.copy(description = "x".repeat(201)))
            },
        )
        assertEquals(
            "same-currency transfers require equal amounts",
            failureMessage {
                LocalTransfers.create(store, gate, base.copy(toAmountMinor = 1_200))
            },
        )
        assertTrue(store.allTransactions().isEmpty())

        val accepted = LocalTransfers.create(
            store,
            gate,
            base.copy(description = "x".repeat(200)),
            now = { stamp },
        )
        assertEquals("x".repeat(200), store.transaction(accepted.sourceTransactionId)!!.description)
    }

    @Test
    fun deleteSoftDeletesBothLegsRemovesOutboxAndFailsWhenMissing() = runTest {
        seedAccount("a1", "BCV", "EUR")
        seedAccount("a2", "Cash", "EUR")
        val dto = LocalTransfers.create(
            store,
            gate,
            TransferCreateRequest("a1", "a2", "2026-12-10", 10_000, description = "Move"),
            now = { stamp },
        )
        val before = store.transaction(dto.sourceTransactionId)!!
        store.putOutbox(
            OutboxMutationEntity(
                mutationId = "m-source",
                clientId = "client",
                entity = "transaction",
                entityId = dto.sourceTransactionId,
                op = "create",
                baseVersion = 0,
                payloadJson = "{}",
                createdAt = 1,
            ),
        )
        store.putOutbox(
            OutboxMutationEntity(
                mutationId = "m-target",
                clientId = "client",
                entity = "transaction",
                entityId = dto.targetTransactionId,
                op = "create",
                baseVersion = 0,
                payloadJson = "{}",
                createdAt = 2,
            ),
        )

        val deletedAt = "2026-12-30T08:00:00Z"
        LocalTransfers.delete(store, gate, dto.id, now = { deletedAt })

        val source = store.transaction(dto.sourceTransactionId)!!
        val target = store.transaction(dto.targetTransactionId)!!
        assertEquals(deletedAt, source.deletedAt)
        assertEquals(deletedAt, source.updatedAt)
        assertEquals(before.version, source.version)
        assertEquals(deletedAt, target.deletedAt)
        assertEquals(deletedAt, target.updatedAt)
        assertTrue(store.allTransactions().isEmpty())
        assertTrue(store.outboxForEntity(dto.sourceTransactionId).isEmpty())
        assertTrue(store.outboxForEntity(dto.targetTransactionId).isEmpty())
        assertTrue(LocalTransfers.pendingUploads(store).isEmpty())

        assertEquals(
            "transfer not found",
            failureMessage { LocalTransfers.delete(store, gate, "missing", now = { deletedAt }) },
        )
        assertEquals(
            "transfer not found",
            failureMessage { LocalTransfers.delete(store, gate, dto.id, now = { deletedAt }) },
        )
        assertEquals(deletedAt, store.transaction(dto.sourceTransactionId)!!.deletedAt)
    }

    @Test
    fun pendingUploadsOrdersByDateThenTransferIdAndSkipsMalformedGroups() = runTest {
        seedAccount("a1", "BCV", "EUR")
        seedAccount("a2", "USDT", "USD")
        seedAccount("a3", "Cash", "EUR")
        seedAccount("gone", "Closed", "EUR", deletedAt = stamp)

        // Valid "transfer-z", earlier date (2026-12-01).
        insertTransaction("z-neg", "a1", "2026-12-01", -50_000, "EUR", "transfer-z", description = "Wire", notes = "N1")
        insertTransaction("z-pos", "a2", "2026-12-01", 60_000, "USD", "transfer-z", description = "Wire", notes = "N1")

        // Valid "transfer-b" and "transfer-a" share date 2026-12-10; order by transferId.
        insertTransaction("b-neg", "a3", "2026-12-10", -7_000, "EUR", "transfer-b", description = "Inner")
        insertTransaction("b-pos", "a1", "2026-12-10", 7_000, "EUR", "transfer-b", description = "Inner")
        insertTransaction("a-neg", "a1", "2026-12-10", -1_000, "EUR", "transfer-a")
        insertTransaction("a-pos", "a2", "2026-12-10", 1_250, "USD", "transfer-a")

        // Deleted pair and half-deleted pair are excluded.
        insertTransaction("del-neg", "a1", "2026-12-05", -100, "EUR", "transfer-deleted", deletedAt = stamp)
        insertTransaction("del-pos", "a2", "2026-12-05", 100, "EUR", "transfer-deleted", deletedAt = stamp)
        insertTransaction("half-neg", "a1", "2026-12-06", -100, "EUR", "transfer-half-deleted", deletedAt = stamp)
        insertTransaction("half-pos", "a2", "2026-12-06", 100, "EUR", "transfer-half-deleted")

        // Non-transfer source is excluded even with a transferId.
        insertTransaction("src-neg", "a1", "2026-12-07", -100, "EUR", "transfer-source", source = "android")
        insertTransaction("src-pos", "a2", "2026-12-07", 100, "EUR", "transfer-source", source = "android")

        // Malformed groups: missing account, deleted account, unequal dates, both same sign,
        // same account on both legs, and three legs.
        insertTransaction("miss-neg", "missing", "2026-12-08", -100, "EUR", "transfer-missing")
        insertTransaction("miss-pos", "a2", "2026-12-08", 100, "EUR", "transfer-missing")
        insertTransaction("gone-neg", "a1", "2026-12-08", -100, "EUR", "transfer-gone")
        insertTransaction("gone-pos", "gone", "2026-12-08", 100, "EUR", "transfer-gone")
        insertTransaction("date-neg", "a1", "2026-12-08", -100, "EUR", "transfer-dates")
        insertTransaction("date-pos", "a2", "2026-12-09", 100, "EUR", "transfer-dates")
        insertTransaction("neg1", "a1", "2026-12-08", -100, "EUR", "transfer-negative")
        insertTransaction("neg2", "a2", "2026-12-08", -100, "EUR", "transfer-negative")
        insertTransaction("same-neg", "a1", "2026-12-08", -100, "EUR", "transfer-same")
        insertTransaction("same-pos", "a1", "2026-12-08", 100, "EUR", "transfer-same")
        insertTransaction("three-neg", "a1", "2026-12-08", -100, "EUR", "transfer-three")
        insertTransaction("three-pos1", "a2", "2026-12-08", 100, "EUR", "transfer-three")
        insertTransaction("three-pos2", "a2", "2026-12-08", 50, "EUR", "transfer-three")

        val uploads = LocalTransfers.pendingUploads(store)
        assertEquals(
            listOf(
                TransferCreateRequest(
                    fromAccountId = "a1",
                    toAccountId = "a2",
                    date = "2026-12-01",
                    amountMinor = 50_000,
                    toAmountMinor = 60_000,
                    description = "Wire",
                    notes = "N1",
                ),
                TransferCreateRequest(
                    fromAccountId = "a1",
                    toAccountId = "a2",
                    date = "2026-12-10",
                    amountMinor = 1_000,
                    toAmountMinor = 1_250,
                    description = null,
                    notes = null,
                ),
                TransferCreateRequest(
                    fromAccountId = "a3",
                    toAccountId = "a1",
                    date = "2026-12-10",
                    amountMinor = 7_000,
                    toAmountMinor = 7_000,
                    description = "Inner",
                    notes = null,
                ),
            ),
            uploads,
        )
    }

    @Test
    fun ledgerReportsAndBudgetStatusExcludeTransferLegs() = runTest {
        seedAccount("a1", "Cash", "EUR", openingBalanceMinor = 100_000)
        seedAccount("a2", "Savings", "EUR")
        store.putCategory(CategoryEntity(id = "food", name = "Food", kind = "expense"))
        store.putBudget(
            BudgetEntity(
                id = "b1",
                categoryId = null,
                period = "month",
                amountMinor = 100_000,
                currency = "EUR",
            ),
        )
        store.upsertTransaction(
            TransactionEntity(
                id = "normal",
                accountId = "a1",
                date = "2026-12-05",
                amountMinor = -20_000,
                currency = "EUR",
                categoryId = "food",
                source = "android",
                version = 0,
            ),
        )
        LocalTransfers.create(
            store,
            gate,
            TransferCreateRequest("a1", "a2", "2026-12-10", 30_000, description = "Save"),
            now = { stamp },
        )

        val ledger = LocalLedgerRepository(
            store = store,
            baseCurrency = { "EUR" },
            today = { LocalDate.of(2026, 12, 29) },
        )
        val balances = ledger.balances().associateBy { it.accountId }
        assertEquals(50_000L, balances.getValue("a1").balanceMinor)
        assertEquals(30_000L, balances.getValue("a2").balanceMinor)

        val report = ledger.report("2026-12")
        assertEquals(0L, report.incomeMinor)
        assertEquals(20_000L, report.expensesMinor)
        assertEquals(-20_000L, report.netMinor)
        assertEquals(20_000L, report.topCategories.single().amountMinor)
        assertEquals("Food", report.topCategories.single().name)
        assertEquals(0, report.excludedTransactions)

        val status = ledger.budgetStatus("2026-12").single()
        assertEquals(20_000L, status.spentMinor)
        assertEquals(80_000L, status.remainingMinor)
        assertEquals("ok", status.alert)
    }
}
