package com.artur282.fin.ui.moves

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.MovesRepository
import com.artur282.fin.data.api.TransferCreateRequest
import com.artur282.fin.data.api.TransferDto
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.TransactionEntity
import com.artur282.fin.data.sync.SyncGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class TransferMovesViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore
    private lateinit var repository: MovesRepository
    private lateinit var actions: FakeTransferActions
    private lateinit var viewModel: MovesViewModel
    private var writes = 0

    private class FakeTransferActions : TransferActions {
        val created = mutableListOf<TransferCreateRequest>()
        val deleted = mutableListOf<String>()
        var failWith: Exception? = null

        override suspend fun create(request: TransferCreateRequest): TransferDto {
            failWith?.let { throw it }
            created += request
            return TransferDto(
                id = "transfer-1",
                fromAccountId = request.fromAccountId,
                toAccountId = request.toAccountId,
                date = request.date,
                amountMinor = request.amountMinor,
                toAmountMinor = request.toAmountMinor ?: request.amountMinor,
                fromCurrency = "EUR",
                toCurrency = "EUR",
                rateMicros = 1_000_000,
                sourceTransactionId = "source-tx",
                targetTransactionId = "target-tx",
            )
        }

        override suspend fun delete(transferId: String) {
            failWith?.let { throw it }
            deleted += transferId
        }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = LocalStore(db)
        repository = MovesRepository(
            store = store,
            gate = SyncGate(),
            now = { "2026-12-21T10:00:00Z" },
            nowMillis = { 1_000L },
        )
        actions = FakeTransferActions()
        viewModel = MovesViewModel(
            repository = repository,
            store = store,
            onWritten = { writes += 1 },
            transfers = actions,
        )
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun saveTransferValidatesAccountsDateAndAmounts() = runTest(dispatcher) {
        seedTwoAccounts()
        val collector = collect()
        awaitState { it.accounts.size == 2 }

        viewModel.openTransfer()
        val opened = awaitState { it.transferForm != null }.transferForm!!
        assertEquals("acc-1", opened.fromAccountId)
        assertEquals("acc-2", opened.toAccountId)
        assertEquals(LocalDate.now().toString(), opened.date)

        viewModel.onTransferAmountChange("0")
        viewModel.saveTransfer()
        awaitState { it.transferForm?.error == "Amount must be greater than zero" }

        viewModel.onTransferAmountChange("abc")
        viewModel.saveTransfer()
        awaitState { it.transferForm?.error == "Amount must be a whole number of minor units" }

        viewModel.onTransferAmountChange("-100")
        viewModel.saveTransfer()
        awaitState { it.transferForm?.error == "Amount must be greater than zero" }

        viewModel.onTransferAmountChange("1000")
        viewModel.onTransferToAccountChange("acc-1")
        viewModel.saveTransfer()
        awaitState { it.transferForm?.error == "Choose two different accounts." }

        viewModel.onTransferToAccountChange("acc-2")
        viewModel.onTransferDateChange("2026/12/20")
        viewModel.saveTransfer()
        awaitState { it.transferForm?.error == "Date must be YYYY-MM-DD" }

        viewModel.onTransferDateChange("2026-12-20")
        viewModel.onTransferToAmountChange("0")
        viewModel.saveTransfer()
        awaitState { it.transferForm?.error == "To amount must be greater than zero" }

        viewModel.onTransferToAmountChange("abc")
        viewModel.saveTransfer()
        awaitState { it.transferForm?.error == "To amount must be a whole number of minor units" }

        viewModel.onTransferToAmountChange("")
        viewModel.onTransferDescriptionChange("x".repeat(201))
        viewModel.saveTransfer()
        awaitState { it.transferForm?.error == "Description must be 200 characters or fewer" }

        assertTrue(actions.created.isEmpty())
        assertEquals(0, writes)
        collector.cancel()
    }

    @Test
    fun saveTransferSendsNullToAmountForSameCurrencyAndClosesForm() = runTest(dispatcher) {
        seedTwoAccounts()
        val collector = collect()
        awaitState { it.accounts.size == 2 }

        viewModel.openTransfer()
        awaitState { it.transferForm != null }
        viewModel.onTransferDateChange("2026-12-20")
        viewModel.onTransferAmountChange("1500")
        viewModel.onTransferToAmountChange("999")
        viewModel.onTransferDescriptionChange("  Rent  ")
        viewModel.onTransferNotesChange("  note  ")
        viewModel.saveTransfer()
        awaitState { it.transferForm == null && it.notice == "Transfer created" }

        assertEquals(
            TransferCreateRequest(
                fromAccountId = "acc-1",
                toAccountId = "acc-2",
                date = "2026-12-20",
                amountMinor = 1500,
                toAmountMinor = null,
                description = "Rent",
                notes = "note",
            ),
            actions.created.single(),
        )
        assertEquals("Transfer created", viewModel.state.value.notice)
        assertNull(viewModel.state.value.transferForm)
        assertEquals(1, writes)
        collector.cancel()
    }

    @Test
    fun saveTransferRequiresAndSendsToAmountAcrossCurrencies() = runTest(dispatcher) {
        seedTwoAccounts(secondCurrency = "USD")
        val collector = collect()
        awaitState { it.accounts.size == 2 }

        viewModel.openTransfer()
        awaitState { it.transferForm != null }
        viewModel.onTransferAmountChange("1000")
        viewModel.saveTransfer()
        awaitState { it.transferForm?.error == "To amount is required when currencies differ" }
        assertTrue(actions.created.isEmpty())

        viewModel.onTransferToAmountChange("1100")
        viewModel.saveTransfer()
        awaitState { it.transferForm == null && it.notice == "Transfer created" }

        val request = actions.created.single()
        assertEquals("acc-1", request.fromAccountId)
        assertEquals("acc-2", request.toAccountId)
        assertEquals(1000L, request.amountMinor)
        assertEquals(1100L, request.toAmountMinor)
        assertEquals(1, writes)
        collector.cancel()
    }

    @Test
    fun saveTransferFailureKeepsFormAndShowsError() = runTest(dispatcher) {
        seedTwoAccounts()
        val collector = collect()
        awaitState { it.accounts.size == 2 }

        actions.failWith = IllegalStateException("Server down")
        viewModel.openTransfer()
        awaitState { it.transferForm != null }
        viewModel.onTransferAmountChange("1000")
        viewModel.saveTransfer()
        val state = awaitState { it.transferForm?.error == "Server down" }

        assertFalse(state.transferForm?.saving == true)
        assertNull(state.notice)
        assertEquals(0, writes)
        collector.cancel()
    }

    @Test
    fun saveTransferWithoutActionsShowsError() = runTest(dispatcher) {
        seedTwoAccounts()
        viewModel = MovesViewModel(
            repository = repository,
            store = store,
            onWritten = { writes += 1 },
        )
        val collector = collect()
        awaitState { it.accounts.size == 2 }

        viewModel.openTransfer()
        awaitState { it.transferForm != null }
        viewModel.onTransferAmountChange("1000")
        viewModel.saveTransfer()
        val state = awaitState {
            it.transferForm?.error == "Transfers are not available in this profile."
        }

        assertTrue(state.transferForm != null)
        assertEquals(0, writes)
        collector.cancel()
    }

    @Test
    fun transferRowsMapTransferIdAndDeleteUsesActionsWithoutRepository() = runTest(dispatcher) {
        seedTwoAccounts()
        seedTransferRows()
        val collector = collect()
        val state = awaitState { it.items.size == 2 }
        assertTrue(state.items.all { it.transferId == "tr-1" })

        val leg = state.items.first()
        viewModel.requestDelete(leg)
        awaitState { it.deleteCandidate?.id == leg.id }
        viewModel.confirmDelete()
        val after = awaitState {
            it.deleteCandidate == null && it.notice == "Transfer deleted"
        }

        assertEquals("Transfer deleted", after.notice)
        assertNull(after.error)
        assertEquals(listOf("tr-1"), actions.deleted)
        // The repository delete path is skipped: rows and outbox are untouched.
        assertEquals(2, store.allTransactions().size)
        assertTrue(store.outboxForEntity("leg-out").isEmpty())
        assertEquals(1, writes)
        collector.cancel()
    }

    @Test
    fun deleteTransferWithoutActionsShowsError() = runTest(dispatcher) {
        seedTwoAccounts()
        seedTransferRows()
        viewModel = MovesViewModel(
            repository = repository,
            store = store,
            onWritten = { writes += 1 },
        )
        val collector = collect()
        val state = awaitState { it.items.size == 2 }

        viewModel.requestDelete(state.items.first())
        viewModel.confirmDelete()
        val after = awaitState {
            it.error == "Transfers are not available in this profile." && it.deleteCandidate == null
        }

        assertEquals(2, store.allTransactions().size)
        assertEquals(0, writes)
        collector.cancel()
    }

    @Test
    fun editTransferShowsNoticeAndDoesNotOpenForm() = runTest(dispatcher) {
        seedTwoAccounts()
        seedTransferRows()
        val collector = collect()
        val state = awaitState { it.items.size == 2 }

        viewModel.openEdit(state.items.first())
        val after = awaitState {
            it.notice == "Transfers cannot be edited. Delete and create it again."
        }

        assertNull(after.form)
        collector.cancel()
    }

    private fun TestScope.collect() = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
        viewModel.state.collect()
    }

    private suspend fun seedTwoAccounts(secondCurrency: String = "EUR") {
        store.putAccount(
            AccountEntity(id = "acc-1", name = "Cash", type = "cash", currency = "EUR"),
        )
        store.putAccount(
            AccountEntity(id = "acc-2", name = "Savings", type = "savings", currency = secondCurrency),
        )
    }

    private suspend fun seedTransferRows() {
        store.upsertTransaction(
            TransactionEntity(
                id = "leg-out",
                accountId = "acc-1",
                date = "2026-12-20",
                amountMinor = -1500,
                currency = "EUR",
                counterparty = "Savings",
                source = "transfer",
                transferId = "tr-1",
                version = 1,
            ),
        )
        store.upsertTransaction(
            TransactionEntity(
                id = "leg-in",
                accountId = "acc-2",
                date = "2026-12-20",
                amountMinor = 1500,
                currency = "EUR",
                counterparty = "Cash",
                source = "transfer",
                transferId = "tr-1",
                version = 1,
            ),
        )
    }

    private suspend fun TestScope.awaitState(
        predicate: (MovesUiState) -> Boolean,
    ): MovesUiState {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            advanceUntilIdle()
            val current = viewModel.state.value
            if (predicate(current)) return current
            Thread.sleep(10)
        }
        fail("Timed out waiting for MovesUiState; last value: ${viewModel.state.value}")
        error("unreachable")
    }
}
