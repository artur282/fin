package com.artur282.fin.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.api.AppliedFxRateDto
import com.artur282.fin.data.db.BudgetEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.FxRateEntity
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.SubscriptionEntity
import com.artur282.fin.data.db.TransactionEntity
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * S4/S2 parity: local monthly reports and budget status convert foreign rows
 * with the exact API fx rules, metadata and note wording.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class LocalLedgerConversionTest {

    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore
    private lateinit var repo: LocalLedgerRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = LocalStore(db)
        repo = LocalLedgerRepository(
            store = store,
            baseCurrency = { "EUR" },
            today = { LocalDate.parse("2026-12-15") },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun reportConvertsForeignRowsAtTheirTransactionDateLikeTheServer() = runTest {
        store.putCategory(CategoryEntity(id = "food", name = "Food", kind = "expense"))
        store.putCategory(CategoryEntity(id = "rent", name = "Rent", kind = "expense"))
        fxRate("r1", "EUR", "USD", "2026-05-01", 2_000_000)
        fxRate("r2", "EUR", "USD", "2026-05-20", 4_000_000)
        transaction("t1", -300, "2026-05-05", currency = "EUR", category = "rent", cp = "EuroShop")
        transaction("t2", -1_000, "2026-05-10", currency = "USD", category = "food", cp = "DollarShop")
        transaction("t3", 2_000, "2026-05-11", currency = "USD", cp = "DollarEmployer")
        transaction("t4", -1_000, "2026-05-21", currency = "USD", category = "food", cp = "DollarShop")
        transaction("t5", -100, "2026-05-12", currency = "VES", category = "food", cp = "MissingShop")
        subscription("s1", "EuroSub", 1_000, "EUR", "confirmed")
        subscription("s2", "DollarSub", 2_000, "USD", "detected")
        subscription("s3", "BolivarSub", 500, "VES", "confirmed")
        subscription("s4", "IgnoredDollarSub", 9_999, "USD", "ignored")
        budget("b1", 10_000, category = null)

        val report = repo.report("2026-05", "EUR")

        assertEquals("EUR", report.currency)
        assertEquals(1_000L, report.incomeMinor)
        assertEquals(1_050L, report.expensesMinor)
        assertEquals(-50L, report.netMinor)
        assertEquals(
            listOf("Food" to 750L, "Rent" to 300L),
            report.topCategories.map { it.name to it.amountMinor },
        )
        assertEquals(
            listOf("DollarShop" to 750L, "EuroShop" to 300L),
            report.topCounterparties.map { it.counterparty to it.amountMinor },
        )
        assertEquals(2, report.subscriptions.count)
        assertEquals(2_000L, report.subscriptions.monthlyMinor)
        assertEquals(1, report.excludedTransactions)
        assertEquals(3, report.convertedTransactions)
        assertEquals(
            listOf(
                AppliedFxRateDto("EUR", "USD", "2026-05-01", 2_000_000, reciprocal = true),
                AppliedFxRateDto("EUR", "USD", "2026-05-20", 4_000_000, reciprocal = true),
            ),
            report.appliedRates,
        )
        assertEquals(
            "Converted 3 transactions to EUR using FX rates; 1 transactions in other " +
                "currencies are excluded because no FX rate applies.",
            report.note,
        )

        val variance = report.budgetVariance.single()
        assertEquals("b1", variance.budgetId)
        assertEquals(1_050L, variance.spentMinor)
        assertEquals(2, variance.convertedTransactions)
        assertEquals(1, variance.excludedTransactions)
        assertEquals(report.appliedRates, variance.appliedRates)

        val status = repo.budgetStatus("2026-05").single()
        assertEquals(1_050L, status.spentMinor)
        assertEquals(8_950L, status.remainingMinor)
        assertEquals(10, status.percent)
        assertEquals("ok", status.alert)
        assertEquals(2, status.convertedTransactions)
        assertEquals(1, status.excludedTransactions)
        assertEquals(report.appliedRates, status.appliedRates)
    }

    @Test
    fun budgetStatusConvertsWithTheDirectRateAndRoundsHalfAway() = runTest {
        store.putCategory(CategoryEntity(id = "food", name = "Food", kind = "expense"))
        store.putCategory(CategoryEntity(id = "rent", name = "Rent", kind = "expense"))
        fxRate("r1", "USD", "EUR", "2026-12-01", 1_255_000)
        fxRate("r2", "EUR", "USD", "2026-12-01", 2_000_000)
        transaction("t1", -100, "2026-12-05", currency = "USD", category = "food")
        transaction("t2", -50, "2026-12-06", currency = "EUR", category = "food")
        transaction("t3", -999, "2026-12-07", currency = "VES", category = "food")
        transaction("t4", -400, "2026-12-08", currency = "USD", category = "rent")
        budget("b1", 10_000, category = "food")

        val status = repo.budgetStatus("2026-12").single()

        // -100 USD * 1.255 = -125.5 EUR, rounded half away to -126; +50 native.
        assertEquals(176L, status.spentMinor)
        assertEquals(9_824L, status.remainingMinor)
        assertEquals(1, status.percent)
        assertEquals("ok", status.alert)
        assertEquals(1, status.convertedTransactions)
        assertEquals(1, status.excludedTransactions)
        assertEquals(
            listOf(AppliedFxRateDto("USD", "EUR", "2026-12-01", 1_255_000, reciprocal = false)),
            status.appliedRates,
        )

        val report = repo.report("2026-12", "EUR")
        assertEquals(176L, report.budgetVariance.single().spentMinor)
        assertEquals(678L, report.expensesMinor)
        assertEquals(2, report.convertedTransactions)
        assertEquals(1, report.excludedTransactions)
        assertEquals(
            listOf(AppliedFxRateDto("USD", "EUR", "2026-12-01", 1_255_000, reciprocal = false)),
            report.appliedRates,
        )
    }

    @Test
    fun subscriptionsConvertAtTheMonthStartRateAndMissingRatesAreSkipped() = runTest {
        fxRate("r1", "EUR", "USD", "2026-05-01", 2_000_000)
        fxRate("r2", "EUR", "USD", "2026-05-20", 4_000_000)
        subscription("s1", "DollarSub", 2_000, "USD", "detected")
        subscription("s2", "BolivarSub", 500, "VES", "confirmed")

        val report = repo.report("2026-05", "EUR")

        assertEquals(1, report.subscriptions.count)
        assertEquals(1_000L, report.subscriptions.monthlyMinor)
        // record_rate only: the subscription did not count as a converted transaction.
        assertEquals(0, report.convertedTransactions)
        assertEquals(0, report.excludedTransactions)
        assertEquals(
            listOf(AppliedFxRateDto("EUR", "USD", "2026-05-01", 2_000_000, reciprocal = true)),
            report.appliedRates,
        )
        assertEquals(
            "Converted 0 transactions to EUR using FX rates; 0 transactions in other " +
                "currencies are excluded because no FX rate applies.",
            report.note,
        )
    }

    @Test
    fun reportAcceptsAnExplicitCurrencyAndNormalizesIt() = runTest {
        transaction("t1", -1_000, "2026-12-01", currency = "EUR")
        transaction("t2", -500, "2026-12-02", currency = "USD")
        fxRate("r1", "EUR", "USD", "2026-12-01", 2_000_000)

        val report = repo.report("2026-12", "usd")

        assertEquals("USD", report.currency)
        assertEquals(2_500L, report.expensesMinor)
        assertEquals(1, report.convertedTransactions)
        assertEquals(0, report.excludedTransactions)
        assertEquals(
            listOf(AppliedFxRateDto("EUR", "USD", "2026-12-01", 2_000_000, reciprocal = false)),
            report.appliedRates,
        )
        assertEquals(
            "Converted 1 transactions to USD using FX rates; 0 transactions in other " +
                "currencies are excluded because no FX rate applies.",
            report.note,
        )
        assertEquals("USD", repo.report("2026-12", " USD ").currency)
    }

    @Test
    fun reportRejectsAMalformedRequestedCurrency() = runTest {
        listOf("TOOLONGCODE1", "us", "EU!").forEach { raw ->
            val failure = runCatching { repo.report("2026-12", raw) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
            assertEquals("currency must be a 3-10 character uppercase code", failure?.message)
        }
    }

    @Test
    fun missingRatesKeepTheLegacyNoteAndExcludeCount() = runTest {
        transaction("t1", -1_000, "2026-12-01", currency = "EUR")
        transaction("t2", -500, "2026-12-02", currency = "USD")

        val report = repo.report("2026-12", "EUR")

        assertEquals(1_000L, report.expensesMinor)
        assertEquals(1, report.excludedTransactions)
        assertEquals(0, report.convertedTransactions)
        assertTrue(report.appliedRates.isEmpty())
        assertEquals(
            "Only EUR transactions are included; 1 transactions in other currencies are " +
                "excluded because v1 has no FX conversion.",
            report.note,
        )
    }

    @Test
    fun deletedFxRatesAreIgnored() = runTest {
        transaction("t1", -1_000, "2026-12-01", currency = "USD")
        fxRate(
            "r1",
            "USD",
            "EUR",
            "2026-12-01",
            800_000,
            deletedAt = "2026-12-02T00:00:00Z",
        )

        val report = repo.report("2026-12", "EUR")

        assertEquals(0L, report.expensesMinor)
        assertEquals(1, report.excludedTransactions)
        assertEquals(0, report.convertedTransactions)
        assertTrue(report.appliedRates.isEmpty())
    }

    // --- fixtures ---------------------------------------------------------

    private suspend fun fxRate(
        id: String,
        from: String,
        to: String,
        date: String,
        rateMicros: Long,
        deletedAt: String? = null,
    ) {
        store.upsertFxRate(
            FxRateEntity(
                id = id,
                fromCurrency = from,
                toCurrency = to,
                rateDate = date,
                rateMicros = rateMicros,
                version = 1,
                createdAt = "2026-01-01T00:00:00Z",
                updatedAt = "2026-01-01T00:00:00Z",
                deletedAt = deletedAt,
            ),
        )
    }

    private suspend fun transaction(
        id: String,
        amount: Long,
        date: String,
        currency: String,
        category: String? = null,
        cp: String? = null,
    ) {
        store.upsertTransaction(
            TransactionEntity(
                id = id,
                accountId = "a1",
                date = date,
                amountMinor = amount,
                currency = currency,
                categoryId = category,
                counterparty = cp,
                version = 1,
                createdAt = date + "T00:00:00Z",
            ),
        )
    }

    private suspend fun subscription(
        id: String,
        merchant: String,
        amount: Long,
        currency: String,
        status: String,
    ) {
        db.subscriptionDao().upsert(
            SubscriptionEntity(
                id = id,
                merchant = merchant,
                amountMinor = amount,
                currency = currency,
                cadence = "monthly",
                nextRenewal = "2027-01-01",
                status = status,
                version = 1,
            ),
        )
    }

    private suspend fun budget(
        id: String,
        amount: Long,
        category: String? = null,
        currency: String = "EUR",
    ) {
        db.budgetDao().upsert(
            BudgetEntity(
                id = id,
                categoryId = category,
                period = "month",
                amountMinor = amount,
                currency = currency,
                version = 1,
                createdAt = "2026-01-01T00:00:00Z",
            ),
        )
    }
}
