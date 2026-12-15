package com.artur282.fin.ui.home

import com.artur282.fin.data.LedgerReader
import com.artur282.fin.data.SessionApi
import com.artur282.fin.data.SessionRepository
import com.artur282.fin.data.SessionState
import com.artur282.fin.data.api.AccountBalanceDto
import com.artur282.fin.data.api.MonthlyReportDto
import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.testing.FakeProfileStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * Home renders whatever [LedgerReader] it is given: the API in server mode and
 * Room in local mode (S9). Local mode must not require a server session.
 */
class HomeViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun homeReadsBalancesAndTheReportThroughTheReader() = runTest(dispatcher) {
        val reader = FakeLedgerReader()
        val viewModel = HomeViewModel(reader, localSession(this))

        viewModel.load()
        advanceUntilIdle()

        assertEquals(1, reader.balanceCalls)
        assertEquals(1, reader.reportCalls)
        val state = viewModel.state.value
        assertEquals(listOf("a1"), state.balances.map { it.accountId })
        assertEquals("2026-12", state.report?.month)
        assertNull(state.error)
        assertEquals(false, state.loading)
    }

    @Test
    fun aLocalReadFailureIsAnErrorAndNeverEndsTheLocalSession() = runTest(dispatcher) {
        val reader = FakeLedgerReader(failure = IllegalStateException("Room is locked"))
        val session = localSession(this)
        val viewModel = HomeViewModel(reader, session)

        viewModel.load()
        advanceUntilIdle()

        assertNotNull(viewModel.state.value.error)
        assertEquals("Room is locked", viewModel.state.value.error)
        // A local profile has no tokens to expire.
        assertEquals(SessionState.Local, session.state.value)
    }

    private fun localSession(scope: CoroutineScope): SessionRepository = SessionRepository(
        FakeProfileStore(local = LocalProfile("profile-1", "EUR")),
        FakeSessionApi(),
        scope = scope,
    )

    private class FakeLedgerReader(
        private val failure: Exception? = null,
    ) : LedgerReader {
        var balanceCalls = 0
        var reportCalls = 0

        override suspend fun accountBalances(): List<AccountBalanceDto> {
            balanceCalls += 1
            failure?.let { throw it }
            return listOf(
                AccountBalanceDto("a1", "Cash", "EUR", 12345),
            )
        }

        override suspend fun monthlyReport(month: String?, currency: String?): MonthlyReportDto {
            reportCalls += 1
            failure?.let { throw it }
            return MonthlyReportDto(
                month = "2026-12",
                currency = "EUR",
                incomeMinor = 100,
                expensesMinor = 40,
                netMinor = 60,
            )
        }
    }

    private class FakeSessionApi : SessionApi {
        override suspend fun logout() = Unit
    }
}