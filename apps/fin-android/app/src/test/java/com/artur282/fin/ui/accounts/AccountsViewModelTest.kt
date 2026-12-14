package com.artur282.fin.ui.accounts

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.AccountsRepository
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.LocalStore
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
class AccountsViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore
    private lateinit var viewModel: AccountsViewModel
    private var writes = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = LocalStore(db)
        viewModel = AccountsViewModel(
            repository = AccountsRepository(
                store = store,
                gate = SyncGate(),
                now = { "2026-12-14T10:00:00Z" },
                nowMillis = { 1_000L },
            ),
            store = store,
            defaultCurrency = { "EUR" },
            onWritten = { writes += 1 },
        )
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun createEditArchiveUpdateTheMirrorAndCallTheSyncHook() = runTest(dispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.state.collect()
        }
        advanceUntilIdle()

        viewModel.openCreate()
        awaitState { it.form?.currency == "EUR" }
        viewModel.onNameChange("Savings")
        viewModel.onTypeChange("savings")
        viewModel.onCurrencyChange("usd")
        viewModel.onInstitutionChange("Bank")
        viewModel.onOpeningBalanceChange("500")
        viewModel.save()
        val created = awaitState { it.form == null && it.items.isNotEmpty() }.items.single()
        assertEquals("Savings", created.account.name)
        assertEquals("savings", created.account.type)
        assertEquals("USD", created.account.currency)
        assertEquals("Bank", created.account.institution)
        assertEquals(500L, created.account.openingBalanceMinor)
        assertTrue(created.pending)
        assertNull(viewModel.state.value.form)
        assertEquals(1, writes)
        assertEquals("Account created", viewModel.state.value.notice)

        viewModel.clearNotice()
        viewModel.openEdit(created.account)
        viewModel.onNameChange("Savings 2")
        viewModel.save()
        val edited = awaitState {
            it.items.singleOrNull()?.account?.name == "Savings 2"
        }.items.single()
        assertEquals("Savings 2", edited.account.name)
        assertEquals(2, writes)
        assertEquals("Account updated", viewModel.state.value.notice)

        viewModel.clearNotice()
        viewModel.setArchived(edited.account, archived = true)
        val archived = awaitState {
            it.items.single().account.archivedAt != null
        }.items.single()
        assertNotNull(archived.account.archivedAt)
        assertEquals(3, writes)
        assertEquals("Account archived", viewModel.state.value.notice)
        // The account was never synced: create stays plus a follow-up archive update.
        assertEquals(
            listOf("create", "update"),
            store.outboxForEntity(archived.account.id).map { it.op },
        )

        viewModel.clearNotice()
        viewModel.setArchived(archived.account, archived = false)
        awaitState { it.items.single().account.archivedAt == null }
        assertEquals(4, writes)
        // Unarchiving before the first sync drops the redundant update.
        assertEquals(
            listOf("create"),
            store.outboxForEntity(archived.account.id).map { it.op },
        )
        collector.cancel()
    }

    @Test
    fun anInvalidOpeningBalanceStaysInTheFormWithoutWriting() = runTest(dispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.state.collect()
        }
        advanceUntilIdle()

        viewModel.openCreate()
        viewModel.onNameChange("Cash")
        viewModel.onOpeningBalanceChange("not a number")
        viewModel.save()
        val state = awaitState { it.form?.error != null }

        assertEquals(
            "Opening balance must be a whole number of minor units",
            state.form!!.error,
        )
        assertTrue(state.items.isEmpty())
        assertEquals(0, writes)
        collector.cancel()
    }

    private suspend fun TestScope.awaitState(
        predicate: (AccountsUiState) -> Boolean,
    ): AccountsUiState {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            advanceUntilIdle()
            val current = viewModel.state.value
            if (predicate(current)) return current
            Thread.sleep(10)
        }
        fail("Timed out waiting for AccountsUiState; last value: ${viewModel.state.value}")
        error("unreachable")
    }
}
