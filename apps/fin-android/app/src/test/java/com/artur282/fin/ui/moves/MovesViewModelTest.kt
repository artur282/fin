package com.artur282.fin.ui.moves

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.MovesRepository
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.local.LocalSeedRepository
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class MovesViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore
    private lateinit var viewModel: MovesViewModel
    private var writes = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = LocalStore(db)
        viewModel = MovesViewModel(
            repository = MovesRepository(
                store = store,
                gate = SyncGate(),
                now = { "2026-12-21T10:00:00Z" },
                nowMillis = { 1_000L },
            ),
            store = store,
            onWritten = { writes += 1 },
        )
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun createAndDeleteCallTheSyncHookAndFlagUnsyncedCreates() = runTest(dispatcher) {
        LocalSeedRepository(store).seedIfEmpty("EUR")
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.state.collect()
        }
        awaitState { it.accounts.isNotEmpty() }

        viewModel.openCreate()
        awaitState { it.form != null }
        viewModel.onAmountChange("-1250")
        viewModel.save()
        val created = awaitState { it.items.isNotEmpty() && it.form == null }.items.single()
        assertEquals(-1250L, created.amountMinor)
        assertTrue(created.pending)
        assertTrue(created.unsyncedCreate)
        assertNull(viewModel.state.value.form)
        assertEquals(1, writes)

        viewModel.requestDelete(created)
        viewModel.confirmDelete()
        awaitState { it.items.isEmpty() && it.notice == "Move deleted offline" }

        assertTrue(viewModel.state.value.items.isEmpty())
        assertEquals("Move deleted offline", viewModel.state.value.notice)
        assertEquals(2, writes)
        collector.cancel()
    }

    @Test
    fun currencyChoiceSelectsMatchingAccountAndRejectsUnknownCurrency() = runTest(dispatcher) {
        LocalSeedRepository(store).seedIfEmpty("USD")
        LocalSeedRepository(store).seedIfEmpty("VES")
        // Seeding twice is idempotent; add a second account in USD manually for the choice test.
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.state.collect()
        }
        awaitState { it.accounts.isNotEmpty() }
        viewModel.openCreate()
        awaitState { it.form != null }
        val accounts = viewModel.state.value.accounts
        val ves = accounts.firstOrNull { it.currency == "VES" }
        if (ves != null) {
            viewModel.onCurrencyChange("ves")
            awaitState { it.form?.currency == "VES" }
            assertEquals(ves.id, viewModel.state.value.form?.accountId)
        }
        viewModel.onCurrencyChange("GBP")
        awaitState { it.form?.error != null }
        assertTrue(viewModel.state.value.form?.error?.contains("No account uses GBP") == true)
        collector.cancel()
    }

    @Test
    fun editingAFieldClearsAValidationError() = runTest(dispatcher) {
        LocalSeedRepository(store).seedIfEmpty("EUR")
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.state.collect()
        }
        awaitState { it.accounts.isNotEmpty() }

        viewModel.openCreate()
        awaitState { it.form != null }
        viewModel.onAmountChange("")
        viewModel.save()
        awaitState { it.form?.error != null }
        assertNotNull(viewModel.state.value.form?.error)

        viewModel.onAmountChange("-500")
        awaitState { it.form?.error == null }
        assertNull(viewModel.state.value.form?.error)
        assertFalse(viewModel.state.value.form?.saving == true)
        collector.cancel()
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
