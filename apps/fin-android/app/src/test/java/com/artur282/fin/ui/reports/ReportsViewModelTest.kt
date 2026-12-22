package com.artur282.fin.ui.reports

import com.artur282.fin.data.LedgerReader
import com.artur282.fin.data.SessionApi
import com.artur282.fin.data.SessionRepository
import com.artur282.fin.data.api.AccountBalanceDto
import com.artur282.fin.data.api.AppliedFxRateDto
import com.artur282.fin.data.api.MonthlyReportDto
import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.testing.FakeProfileStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

/** S4: Reports currency selector passes the requested currency to the reader. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReportsViewModelTest {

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
    fun loadUsesTheBaseCurrencyAndExposesConversionMetadata() = runTest(dispatcher) {
        val reader = FakeLedgerReader()
        val viewModel = ReportsViewModel(reader, localSession(this))

        viewModel.load()
        advanceUntilIdle()

        assertEquals(listOf<Pair<String?, String?>>(null to null), reader.calls)
        val report = viewModel.state.value.report!!
        assertEquals("EUR", report.currency)
        assertEquals(1, report.convertedTransactions)
        assertEquals(1, report.excludedTransactions)
        assertEquals(listOf("USD"), report.appliedRates.map { it.fromCurrency })
        assertNull(viewModel.state.value.error)
    }

    @Test
    fun applyCurrencyNormalizesAValidCurrencyAndReloads() = runTest(dispatcher) {
        val reader = FakeLedgerReader()
        val viewModel = ReportsViewModel(reader, localSession(this))
        viewModel.load()
        advanceUntilIdle()

        viewModel.onCurrencyChange(" usd ")
        viewModel.applyCurrency()
        advanceUntilIdle()

        assertEquals(
            listOf<Pair<String?, String?>>(null to null, null to "USD"),
            reader.calls,
        )
        assertEquals("USD", viewModel.state.value.currencyInput)
        assertEquals("USD", viewModel.state.value.report?.currency)
        assertNull(viewModel.state.value.error)
    }

    @Test
    fun invalidCurrencyStaysLocalAndNeverCallsTheReader() = runTest(dispatcher) {
        val reader = FakeLedgerReader()
        val viewModel = ReportsViewModel(reader, localSession(this))

        viewModel.onCurrencyChange("TOOLONGCODE1")
        viewModel.applyCurrency()
        advanceUntilIdle()

        assertEquals(emptyList<Pair<String?, String?>>(), reader.calls)
        assertNull(viewModel.state.value.error)
        assertNotNull(viewModel.state.value.validationError)
        assertEquals(
            "Currency must be a 3-10 character uppercase code",
            viewModel.state.value.validationError,
        )
        assertEquals("TOOLONGCODE1", viewModel.state.value.currencyInput)

        viewModel.onCurrencyChange("USD")
        assertNull(viewModel.state.value.validationError)
    }

    @Test
    fun blankCurrencyResetsToTheBaseCurrency() = runTest(dispatcher) {
        val reader = FakeLedgerReader()
        val viewModel = ReportsViewModel(reader, localSession(this))
        viewModel.onCurrencyChange("USD")
        viewModel.applyCurrency()
        advanceUntilIdle()

        viewModel.onCurrencyChange("   ")
        viewModel.applyCurrency()
        advanceUntilIdle()

        assertEquals(
            listOf<Pair<String?, String?>>(null to "USD", null to null),
            reader.calls,
        )
        assertEquals("EUR", viewModel.state.value.report?.currency)
    }

    @Test
    fun previousAndNextMonthReloadTheSelectedMonth() = runTest(dispatcher) {
        val reader = FakeLedgerReader()
        val viewModel = ReportsViewModel(reader, localSession(this))
        viewModel.load()
        advanceUntilIdle()

        viewModel.previousMonth()
        advanceUntilIdle()
        assertEquals("2026-04", viewModel.state.value.report?.month)

        viewModel.nextMonth()
        advanceUntilIdle()
        assertEquals("2026-05", viewModel.state.value.report?.month)

        assertEquals(
            listOf<Pair<String?, String?>>(
                null to null,
                "2026-04" to null,
                "2026-05" to null,
            ),
            reader.calls,
        )
    }

    private fun localSession(scope: CoroutineScope): SessionRepository = SessionRepository(
        FakeProfileStore(local = LocalProfile("profile-1", "EUR")),
        FakeSessionApi(),
        scope = scope,
    )

    private class FakeLedgerReader : LedgerReader {
        val calls = mutableListOf<Pair<String?, String?>>()

        override suspend fun accountBalances(): List<AccountBalanceDto> = emptyList()

        override suspend fun monthlyReport(month: String?, currency: String?): MonthlyReportDto {
            calls += month to currency
            val target = currency ?: "EUR"
            return MonthlyReportDto(
                month = month ?: "2026-05",
                currency = target,
                incomeMinor = 100,
                expensesMinor = 40,
                netMinor = 60,
                convertedTransactions = 1,
                excludedTransactions = 1,
                appliedRates = listOf(
                    AppliedFxRateDto(
                        fromCurrency = "USD",
                        toCurrency = "EUR",
                        rateDate = "2026-05-01",
                        rateMicros = 800_000,
                        reciprocal = false,
                    ),
                ),
                note = "Converted 1 transactions to $target using FX rates; 1 transactions " +
                    "in other currencies are excluded because no FX rate applies.",
            )
        }
    }

    private class FakeSessionApi : SessionApi {
        override suspend fun logout() = Unit
    }
}
