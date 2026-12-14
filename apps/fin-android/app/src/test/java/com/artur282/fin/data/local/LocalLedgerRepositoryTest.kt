package com.artur282.fin.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.BudgetEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.SubscriptionEntity
import com.artur282.fin.data.db.TransactionEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * Fixed rows for the local report and budget rules. The expected values are
 * what apps/fin-api/src/fin_api/services/reports.py and budgets.py return for
 * the same data.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class LocalLedgerRepositoryTest {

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

    // --- S4 ---------------------------------------------------------------

    @Test
    fun balancesUseOpeningPlusLiveTransactionsAndSkipArchivedAccounts() = runTest {
        seedAccounts()
        seedTransactions()

        val balances = repo.balances()

        assertEquals(listOf("a1", "a3"), balances.map { it.accountId })
        assertEquals(33450L, balances.first { it.accountId == "a1" }.balanceMinor)
        assertEquals("Cash", balances.first { it.accountId == "a1" }.name)
        assertEquals("EUR", balances.first { it.accountId == "a1" }.currency)
        assertEquals(5000L, balances.first { it.accountId == "a3" }.balanceMinor)
    }

    @Test
    fun balancesIncludeArchivedAccountsOnRequest() = runTest {
        seedAccounts()
        seedTransactions()

        val balances = repo.balances(includeArchived = true)

        // created_at, id: a1 and a3 share the first stamp, a2 comes later.
        assertEquals(listOf("a1", "a3", "a2"), balances.map { it.accountId })
        assertEquals(-1000L, balances.last().balanceMinor)
    }

    @Test
    fun theLedgerReaderSurfaceUsesTheBaseCurrency() = runTest {
        seedAccounts()
        seedTransactions()

        val balances = repo.accountBalances()

        assertEquals(listOf("a1", "a3"), balances.map { it.accountId })
    }

    // --- S5 ---------------------------------------------------------------

    @Test
    fun monthlyReportSumsSignsAndTheWindowLikeTheServer() = runTest {
        seedLedger()

        val report = repo.report("2026-12")

        assertEquals(50000L, report.incomeMinor)
        assertEquals(17500L, report.expensesMinor)
        assertEquals(32500L, report.netMinor)
        assertEquals("EUR", report.currency)
    }

    @Test
    fun monthlyReportCountsOtherCurrenciesAsExcludedTransactions() = runTest {
        seedLedger()

        val report = repo.report("2026-12")

        // Two live December rows in USD: one on the cash account, one in the bank.
        assertEquals(2, report.excludedTransactions)
        assertEquals(
            "Only EUR transactions are included; 2 transactions in other currencies are " +
                "excluded because v1 has no FX conversion.",
            report.note,
        )
    }

    @Test
    fun monthlyReportNamesTheMonthLikeTheServer() = runTest {
        seedLedger()

        // services/periods.py::month_label returns YYYY-MM, not a month name.
        assertEquals("2026-12", repo.report("2026-12").month)
    }

    @Test
    fun monthlyReportListsTopExpenseCategories() = runTest {
        seedLedger()

        val report = repo.report("2026-12")

        assertEquals(
            listOf(
                "Groceries" to 10000L,
                "Utilities" to 4000L,
                "Restaurants" to 2500L,
                "Uncategorized" to 1000L,
            ),
            report.topCategories.map { it.name to it.amountMinor },
        )
        assertEquals("cat_food", report.topCategories.first().categoryId)
        assertEquals(null, report.topCategories.last().categoryId)
    }

    @Test
    fun topCategoriesKeepTheParentAndChildRowsSeparate() = runTest {
        seedLedger()

        // Groceries 10000 and Restaurants 2500 are separate category ids, so the
        // server returns two rows; this asserts the grouping key, not a merge.
        val food = db.categoryDao().get("cat_rest")!!
        assertEquals("cat_food", food.parentId)
        assertEquals(
            listOf("Groceries" to 10000L, "Restaurants" to 2500L),
            repo.report("2026-12").topCategories
                .filter { it.categoryId == "cat_food" || it.categoryId == "cat_rest" }
                .map { it.name to it.amountMinor },
        )
    }

    @Test
    fun monthlyReportListsTopCounterpartiesWithTheServerLabels() = runTest {
        seedLedger()

        val report = repo.report("2026-12")

        assertEquals(
            listOf("Mercado" to 12500L, "Power Co" to 4000L, "Unknown" to 1000L),
            report.topCounterparties.map { it.counterparty to it.amountMinor },
        )
    }

    @Test
    fun topListsCapAtFiveAndBreakTiesByName() = runTest {
        store.putCategory(CategoryEntity(id = "cat_z", name = "Zeta", kind = "expense", version = 1))
        store.putCategory(CategoryEntity(id = "cat_a", name = "Alpha", kind = "expense", version = 1))
        repeat(6) { index ->
            val name = ('A' + index).toString()
            val day = (index + 1).toString().padStart(2, '0')
            store.upsertTransaction(
                txn(
                    "t$index",
                    -100,
                    "2026-12-$day",
                    cp = name,
                    category = if (index < 3) "cat_z" else "cat_a",
                ),
            )
        }

        val report = repo.report("2026-12")

        // Six counterparties of 100 each: the list keeps five, in name order.
        assertEquals(listOf("A", "B", "C", "D", "E"), report.topCounterparties.map { it.counterparty })
        // Two categories tied at 300 order by name ascending, like the server.
        assertEquals(listOf("Alpha", "Zeta"), report.topCategories.map { it.name })
    }

    @Test
    fun aSoftDeletedCategoryStillNamesTheReportRow() = runTest {
        store.putCategory(
            CategoryEntity(
                id = "cat_old",
                name = "Old groceries",
                kind = "expense",
                version = 2,
                deletedAt = "2026-11-01T00:00:00Z",
            ),
        )
        store.upsertTransaction(txn("t1", -900, "2026-12-02", category = "cat_old"))

        // The server outer-joins categories without a deleted filter, so the
        // tombstone still supplies the name.
        assertEquals(
            listOf("Old groceries" to 900L),
            repo.report("2026-12").topCategories.map { it.name to it.amountMinor },
        )
    }

    @Test
    fun subscriptionSummaryNormalisesEveryCadence() = runTest {
        seedSubscriptions()

        val summary = repo.report("2026-12").subscriptions

        assertEquals(4, summary.count)
        // monthly 1000 + quarterly 3000//3 + weekly 5200*52//12 + yearly 12000//12
        assertEquals(25533L, summary.monthlyMinor)
    }

    @Test
    fun reportDefaultsToTheCurrentMonth() = runTest {
        seedLedger()

        // The injected clock returns 2026-12-15.
        assertEquals("2026-12", repo.report().month)
        assertEquals(50000L, repo.report(null).incomeMinor)
    }

    @Test
    fun reportRejectsAMalformedMonthWithTheServerMessages() = runTest {
        val notAMonth = runCatching { repo.report("december") }.exceptionOrNull()
        val outOfRange = runCatching { repo.report("2026-13") }.exceptionOrNull()

        assertEquals(IllegalArgumentException::class.java, notAMonth?.javaClass)
        assertEquals("month must use YYYY-MM", notAMonth?.message)
        assertEquals(
            "month must use YYYY-MM between 1900-01 and 2100-12",
            outOfRange?.message,
        )
    }

    // --- S6 ---------------------------------------------------------------

    @Test
    fun budgetStatusRestrictsSpendToTheCategorySubtree() = runTest {
        seedLedger()
        budget("b1", amount = 20000, category = "cat_food", period = "month")

        val status = repo.budgetStatus("2026-12").single { it.budgetId == "b1" }

        assertEquals("Groceries", status.categoryName)
        assertEquals(12500L, status.spentMinor)
        assertEquals(7500L, status.remainingMinor)
        assertEquals(62, status.percent)
        assertEquals("ok", status.alert)
        assertEquals("2026-12-01", status.windowStart)
        assertEquals("2027-01-01", status.windowEnd)
    }

    @Test
    fun budgetStatusComputesTheWarningAndOverAlerts() = runTest {
        seedLedger()
        budget("b1", amount = 5000, category = "cat_util", period = "month")
        budget("b2", amount = 10000, period = "month")
        budget("b3", amount = 0, category = "cat_food", period = "month")

        val statuses = repo.budgetStatus("2026-12").associateBy { it.budgetId }

        // Exactly 80% is a warning, 175% is over and a zero amount divides to 0.
        assertEquals(80, statuses.getValue("b1").percent)
        assertEquals("warning", statuses.getValue("b1").alert)
        assertEquals(175, statuses.getValue("b2").percent)
        assertEquals("over", statuses.getValue("b2").alert)
        assertEquals(-7500L, statuses.getValue("b2").remainingMinor)
        assertEquals(0, statuses.getValue("b3").percent)
        assertEquals("over", statuses.getValue("b3").alert)
    }

    @Test
    fun budgetStatusUsesTheQuarterAndYearWindows() = runTest {
        seedLedger()
        budget("b1", amount = 1000, category = "cat_bus", period = "quarter")
        budget("b2", amount = 1000, category = "cat_bus", period = "year")

        val statuses = repo.budgetStatus("2026-12").associateBy { it.budgetId }

        // The November transport row is in Q4 and in 2026, but not in December.
        assertEquals("2026-10-01", statuses.getValue("b1").windowStart)
        assertEquals("2027-01-01", statuses.getValue("b1").windowEnd)
        assertEquals(300L, statuses.getValue("b1").spentMinor)
        assertEquals("2026-01-01", statuses.getValue("b2").windowStart)
        assertEquals("2027-01-01", statuses.getValue("b2").windowEnd)
        assertEquals(300L, statuses.getValue("b2").spentMinor)
    }

    @Test
    fun budgetStatusFiltersByPeriodAndCurrency() = runTest {
        seedLedger()
        budget("b1", amount = 1000, category = "cat_bus", period = "month")
        budget("b2", amount = 900, category = "cat_bus", period = "year")
        budget("b3", amount = 900, category = "cat_bus", period = "month", currency = "USD")

        // The period filter is independent of the currency, like the server.
        assertEquals(
            listOf("b1", "b3"),
            repo.budgetStatus("2026-12", period = "month").map { it.budgetId },
        )
        // The report only carries the base-currency variance rows.
        assertEquals(listOf("b1", "b2"), repo.report("2026-12").budgetVariance.map { it.budgetId })
    }

    @Test
    fun budgetStatusIgnoresDeletedBudgetsAndDeletedCategories() = runTest {
        seedLedger()
        budget("gone", amount = 1000, category = "cat_bus", deletedAt = "2026-12-01T00:00:00Z")
        budget("orphan", amount = 1000, category = "cat_missing")

        val statuses = repo.budgetStatus("2026-12").associateBy { it.budgetId }

        assertEquals(setOf("orphan"), statuses.keys)
        assertEquals(null, statuses.getValue("orphan").categoryName)
        // The server seeds the subtree with the category id even when it is gone.
        assertEquals(0L, statuses.getValue("orphan").spentMinor)
    }

    // --- fixtures ---------------------------------------------------------

    private suspend fun seedLedger() {
        seedAccounts()
        store.putCategory(CategoryEntity(id = "cat_salary", name = "Salary", kind = "income"))
        store.putCategory(CategoryEntity(id = "cat_food", name = "Groceries", kind = "expense"))
        store.putCategory(
            CategoryEntity(
                id = "cat_rest",
                name = "Restaurants",
                kind = "expense",
                parentId = "cat_food",
            ),
        )
        store.putCategory(CategoryEntity(id = "cat_bus", name = "Transport", kind = "expense"))
        store.putCategory(CategoryEntity(id = "cat_util", name = "Utilities", kind = "expense"))
        seedTransactions()
        seedSubscriptions()
    }

    private suspend fun seedAccounts() {
        store.putAccount(
            AccountEntity(
                id = "a1",
                name = "Cash",
                type = "cash",
                currency = "EUR",
                openingBalanceMinor = 1000,
                version = 1,
                createdAt = "2026-01-01T00:00:00Z",
            ),
        )
        store.putAccount(
            AccountEntity(
                id = "a2",
                name = "Old bank",
                type = "savings",
                currency = "EUR",
                archivedAt = "2026-06-01T00:00:00Z",
                version = 1,
                createdAt = "2026-01-02T00:00:00Z",
            ),
        )
        store.putAccount(
            AccountEntity(
                id = "a3",
                name = "Broker",
                type = "other",
                currency = "USD",
                openingBalanceMinor = 5000,
                version = 1,
                createdAt = "2026-01-01T00:00:00Z",
            ),
        )
    }

    private suspend fun seedTransactions() {
        store.upsertTransaction(txn("t1", -10000, "2026-12-01", category = "cat_food", cp = "Mercado"))
        store.upsertTransaction(txn("t2", -2500, "2026-12-02", category = "cat_rest", cp = "Mercado"))
        store.upsertTransaction(txn("t3", 50000, "2026-12-03", category = "cat_salary"))
        store.upsertTransaction(txn("t4", -1000, "2026-12-04", account = "a2", cp = ""))
        store.upsertTransaction(txn("t5", -300, "2026-11-30", category = "cat_bus", cp = "Metro"))
        store.upsertTransaction(
            txn("t6", -700, "2026-12-05", category = "cat_bus", cp = "Metro", currency = "USD"),
        )
        store.upsertTransaction(
            txn(
                "t7",
                -900,
                "2026-12-06",
                category = "cat_food",
                cp = "Mercado",
                deletedAt = "2026-12-06T10:00:00Z",
            ),
        )
        store.upsertTransaction(
            txn("t8", -4000, "2026-12-07", category = "cat_util", cp = "Power Co"),
        )
        store.upsertTransaction(
            txn("t9", -50, "2026-12-06", category = "cat_bus", cp = "BusLine", currency = "USD"),
        )
    }

    private suspend fun seedSubscriptions() {
        db.subscriptionDao().upsert(subscription("s1", "Stream", 1000, "monthly", "detected"))
        db.subscriptionDao().upsert(subscription("s2", "Cloud", 3000, "quarterly", "confirmed"))
        db.subscriptionDao().upsert(subscription("s3", "Paper", 5200, "weekly", "confirmed"))
        db.subscriptionDao().upsert(subscription("s4", "Gym", 12000, "yearly", "detected"))
        // Ignored status, other currency and tombstones never count.
        db.subscriptionDao().upsert(subscription("s5", "Ignored", 9999, "monthly", "ignored"))
        db.subscriptionDao().upsert(subscription("s6", "Dollars", 9999, "monthly", "detected", "USD"))
        db.subscriptionDao().upsert(
            subscription(
                "s7",
                "Gone",
                9999,
                "monthly",
                "detected",
                deletedAt = "2026-11-01T00:00:00Z",
            ),
        )
    }

    private fun subscription(
        id: String,
        merchant: String,
        amount: Long,
        cadence: String,
        status: String,
        currency: String = "EUR",
        deletedAt: String? = null,
    ) = SubscriptionEntity(
        id = id,
        merchant = merchant,
        amountMinor = amount,
        currency = currency,
        cadence = cadence,
        nextRenewal = "2027-01-01",
        status = status,
        version = 1,
        deletedAt = deletedAt,
    )

    private suspend fun budget(
        id: String,
        amount: Long,
        category: String? = null,
        period: String = "month",
        currency: String = "EUR",
        deletedAt: String? = null,
    ) {
        db.budgetDao().upsert(
            BudgetEntity(
                id = id,
                categoryId = category,
                period = period,
                amountMinor = amount,
                currency = currency,
                version = 1,
                createdAt = "2026-01-01T00:00:00Z",
                deletedAt = deletedAt,
            ),
        )
    }

    private fun txn(
        id: String,
        amount: Long,
        date: String,
        account: String = "a1",
        currency: String = "EUR",
        category: String? = null,
        cp: String? = null,
        deletedAt: String? = null,
    ) = TransactionEntity(
        id = id,
        accountId = account,
        date = date,
        amountMinor = amount,
        currency = currency,
        categoryId = category,
        counterparty = cp,
        version = 1,
        createdAt = date + "T00:00:00Z",
        deletedAt = deletedAt,
    )
}