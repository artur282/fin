package com.artur282.fin.ui.settings

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.FxRateInput
import com.artur282.fin.data.FxRatesRepository
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.sync.SyncGate
import java.time.LocalDate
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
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

/** S4: the Settings FX rates card view model: list, exact decimal add, delete. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class FxRatesViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore
    private lateinit var repository: FxRatesRepository
    private lateinit var viewModel: FxRatesViewModel
    private var writes = 0
    private var ids = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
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
        viewModel = FxRatesViewModel(
            repository = repository,
            store = store,
            baseCurrency = { "EUR" },
            today = { LocalDate.parse("2026-12-14") },
            onWritten = { writes += 1 },
        )
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun openSaveListAndDeleteUpdateTheMirrorAndOutbox() = runTest(dispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.state.collect()
        }
        advanceUntilIdle()

        viewModel.openCreate()
        awaitState { it.form != null }
        val form = viewModel.state.value.form!!
        assertEquals("EUR", viewModel.state.value.baseCurrency)
        assertEquals("EUR", form.fromCurrency)
        assertEquals("", form.toCurrency)
        assertEquals("2026-12-14", form.rateDate)

        viewModel.onFromChange("usd")
        viewModel.onToChange("eur")
        viewModel.onRateDateChange("2026-05-01")
        viewModel.onRateChange("0.8")
        viewModel.save()
        val saved = awaitState { it.form == null && it.items.isNotEmpty() }
        val item = saved.items.single()
        assertEquals("USD", item.fromCurrency)
        assertEquals("EUR", item.toCurrency)
        assertEquals("2026-05-01", item.rateDate)
        assertEquals(800_000L, item.rateMicros)
        assertEquals("0.8", item.displayRate)
        assertTrue(item.pending)
        assertFalse(item.conflict)
        assertEquals("FX rate saved", saved.notice)
        assertEquals(1, writes)
        val payload = Json.parseToJsonElement(
            store.pendingMutations(10).single().payloadJson,
        ).jsonObject
        assertEquals(setOf("from_currency", "to_currency", "rate_date", "rate_micros"), payload.keys)

        viewModel.clearNotice()
        viewModel.requestDelete(item)
        awaitState { it.deleteCandidate?.id == item.id }
        viewModel.confirmDelete()
        val deleted = awaitState { it.items.isEmpty() && it.deleteCandidate == null }
        assertEquals("FX rate deleted", deleted.notice)
        assertEquals(2, writes)
        assertTrue(store.pendingMutations(10).isEmpty())
        collector.cancel()
    }

    @Test
    fun malformedRateStaysInTheFormWithoutWriting() = runTest(dispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.state.collect()
        }
        advanceUntilIdle()
        viewModel.openCreate()
        viewModel.onFromChange("USD")
        viewModel.onToChange("EUR")
        viewModel.onRateDateChange("2026-05-01")
        viewModel.onRateChange("1.2345678")
        viewModel.save()

        val state = awaitState { it.form?.error != null }
        assertEquals("Rate can have at most 6 decimal places", state.form!!.error)
        assertTrue(state.items.isEmpty())
        assertEquals(0, writes)
        assertTrue(store.pendingMutations(10).isEmpty())
        collector.cancel()
    }

    @Test
    fun repositoryValidationErrorsStayInTheForm() = runTest(dispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.state.collect()
        }
        advanceUntilIdle()
        viewModel.openCreate()
        viewModel.onFromChange("EUR")
        viewModel.onToChange("eur")
        viewModel.onRateDateChange("2026-05-01")
        viewModel.onRateChange("1")
        viewModel.save()

        val state = awaitState { it.form?.error != null }
        assertEquals("From and to currencies must differ", state.form!!.error)
        assertTrue(state.items.isEmpty())
        assertEquals(0, writes)
        collector.cancel()
    }

    @Test
    fun existingRatesAppearWithPendingAndConflictFlags() = runTest(dispatcher) {
        val id = repository.create(FxRateInput("USD", "EUR", "2026-05-01", 800_000))
        val mutation = store.outboxForEntity(id).single()
        store.putOutbox(
            mutation.copy(
                state = "conflict",
                conflictReason = "duplicate_fx_rate",
            ),
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.state.collect()
        }
        advanceUntilIdle()

        val item = awaitState { it.items.isNotEmpty() }.items.single()
        assertEquals(id, item.id)
        assertFalse(item.pending)
        assertTrue(item.conflict)
        collector.cancel()
    }

    @Test
    fun openEditPrefillsAndSavesAnUpdateThroughTheSyncHook() = runTest(dispatcher) {
        val id = repository.create(FxRateInput("USD", "EUR", "2026-05-01", 800_000))
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.state.collect()
        }
        advanceUntilIdle()

        val item = awaitState { it.items.isNotEmpty() }.items.single()
        viewModel.openEdit(item)
        val form = awaitState { it.form != null }.form!!
        assertEquals(id, form.id)
        assertEquals("USD", form.fromCurrency)
        assertEquals("EUR", form.toCurrency)
        assertEquals("2026-05-01", form.rateDate)
        assertEquals("0.8", form.rate)

        viewModel.onFromChange("EUR")
        viewModel.onToChange("USD")
        viewModel.onRateDateChange("2026-05-02")
        viewModel.onRateChange("1.25")
        viewModel.save()

        val updated = awaitState {
            it.form == null && it.items.singleOrNull()?.fromCurrency == "EUR"
        }
        val row = updated.items.single()
        assertEquals("USD", row.toCurrency)
        assertEquals("2026-05-02", row.rateDate)
        assertEquals("1.25", row.displayRate)
        assertEquals("FX rate updated", updated.notice)
        assertEquals(1, writes)
        assertEquals(1, store.outboxForEntity(id).size)
        collector.cancel()
    }

    private suspend fun TestScope.awaitState(
        predicate: (FxRatesUiState) -> Boolean,
    ): FxRatesUiState {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            advanceUntilIdle()
            val current = viewModel.state.value
            if (predicate(current)) return current
            Thread.sleep(10)
        }
        fail("Timed out waiting for FxRatesUiState; last value: ${viewModel.state.value}")
        error("unreachable")
    }
}
