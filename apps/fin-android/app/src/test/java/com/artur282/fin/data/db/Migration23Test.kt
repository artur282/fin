package com.artur282.fin.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * S4: the v2 -> v3 upgrade on a real SQLite file. The existing eight tables
 * and their rows survive and fx_rates is created with the Room schema indices.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class Migration23Test {

    private var db: FinDatabase? = null

    @After
    fun tearDown() {
        db?.close()
        context().deleteDatabase(NAME)
    }

    @Test
    fun migrates2To3PreservingRowsAndAddingFxRates() = runTest {
        context().deleteDatabase(NAME)
        val file = context().getDatabasePath(NAME).also { it.parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { legacy ->
            V2_TABLES.forEach(legacy::execSQL)
            V2_INDEXES.forEach(legacy::execSQL)
            legacy.execSQL(
                "CREATE TABLE IF NOT EXISTS room_master_table " +
                    "(id INTEGER PRIMARY KEY,identity_hash TEXT)",
            )
            legacy.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id,identity_hash) " +
                    "VALUES(42, '$V2_IDENTITY')",
            )
            legacy.execSQL(
                "INSERT INTO accounts (id, name, type, currency, openingBalanceMinor, version) " +
                    "VALUES ('a1', 'Cash', 'cash', 'EUR', 100, 1)",
            )
            legacy.execSQL(
                "INSERT INTO categories (id, name, kind, version) VALUES ('c1', 'Food', 'expense', 1)",
            )
            legacy.execSQL(
                "INSERT INTO transactions (id, accountId, date, amountMinor, currency, source, version) " +
                    "VALUES ('t1', 'a1', '2026-05-01', -1200, 'EUR', 'manual', 1)",
            )
            legacy.execSQL(
                "INSERT INTO outbox_mutations (mutationId, clientId, entity, entityId, op, " +
                    "baseVersion, payloadJson, createdAt, state, attempts) " +
                    "VALUES ('m1', 'client-1', 'transaction', 't1', 'update', 1, '{}', 1, 'pending', 0)",
            )
            legacy.execSQL(
                "INSERT INTO sync_state (id, lastSeq, bootstrapDone, clientId, lastError) " +
                    "VALUES (1, 42, 1, 'client-abc', 'offline')",
            )
            legacy.version = 2
        }

        val opened = Room.databaseBuilder(context(), FinDatabase::class.java, NAME)
            .addMigrations(
                FinDatabase.MIGRATION_1_2,
                FinDatabase.MIGRATION_2_3,
                FinDatabase.MIGRATION_3_4,
                FinDatabase.MIGRATION_4_5,
            )
            .allowMainThreadQueries()
            .build()
        db = opened

        assertEquals("Cash", opened.accountDao().get("a1")?.name)
        assertEquals("Food", opened.categoryDao().get("c1")?.name)
        assertEquals(-1200L, opened.transactionDao().get("t1")?.amountMinor)
        assertEquals(1, opened.outboxDao().pending(10).size)
        val cursor = opened.syncStateDao().get()
        assertEquals(42L, cursor?.lastSeq)
        assertEquals(true, cursor?.bootstrapDone)
        assertEquals("client-abc", cursor?.clientId)
        assertEquals("offline", cursor?.lastError)

        opened.fxRateDao().upsert(
            FxRateEntity(
                id = "r1",
                fromCurrency = "USD",
                toCurrency = "EUR",
                rateDate = "2026-05-01",
                rateMicros = 800_000,
                version = 1,
            ),
        )
        val rate = opened.fxRateDao().get("r1")
        assertEquals("USD", rate?.fromCurrency)
        assertEquals("EUR", rate?.toCurrency)
        assertEquals(800_000L, rate?.rateMicros)

        opened.categoryRuleDao().upsert(
            CategoryRuleEntity(
                id = "rule-1",
                matchPattern = "mercadona",
                categoryId = "c1",
                createdAt = "2026-12-29T00:00:00Z",
                updatedAt = "2026-12-29T00:00:00Z",
            ),
        )
        assertEquals("c1", opened.categoryRuleDao().activeByPattern("mercadona")?.categoryId)

        val indices = opened.openHelper.readableDatabase
            .query(
                "SELECT name FROM sqlite_master WHERE type = 'index' " +
                    "AND name IN ('index_fx_rates_deletedAt', " +
                    "'index_fx_rates_fromCurrency_toCurrency_rateDate')",
            )
            .use { indexCursor ->
                buildList {
                    while (indexCursor.moveToNext()) add(indexCursor.getString(0))
                }
            }
        assertEquals(
            setOf(
                "index_fx_rates_deletedAt",
                "index_fx_rates_fromCurrency_toCurrency_rateDate",
            ),
            indices.toSet(),
        )
        assertTrue(true)
    }

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    private companion object {
        const val NAME = "migration-2-3-test.db"
        const val V2_IDENTITY = "e096cd9793ca920646aa5a783f4a07db"

        val V2_TABLES = listOf(
            "CREATE TABLE IF NOT EXISTS `accounts` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `type` TEXT NOT NULL, `currency` TEXT NOT NULL, `institution` TEXT, `openingBalanceMinor` INTEGER NOT NULL, `archivedAt` TEXT, `version` INTEGER NOT NULL, `createdAt` TEXT, `updatedAt` TEXT, `deletedAt` TEXT, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `categories` (`id` TEXT NOT NULL, `parentId` TEXT, `name` TEXT NOT NULL, `kind` TEXT NOT NULL, `color` TEXT, `version` INTEGER NOT NULL, `createdAt` TEXT, `updatedAt` TEXT, `deletedAt` TEXT, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `transactions` (`id` TEXT NOT NULL, `accountId` TEXT NOT NULL, `date` TEXT NOT NULL, `amountMinor` INTEGER NOT NULL, `currency` TEXT NOT NULL, `counterparty` TEXT, `description` TEXT, `categoryId` TEXT, `notes` TEXT, `source` TEXT NOT NULL, `externalId` TEXT, `version` INTEGER NOT NULL, `createdAt` TEXT, `updatedAt` TEXT, `deletedAt` TEXT, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `subscriptions` (`id` TEXT NOT NULL, `merchant` TEXT NOT NULL, `amountMinor` INTEGER NOT NULL, `currency` TEXT NOT NULL, `cadence` TEXT NOT NULL, `nextRenewal` TEXT NOT NULL, `status` TEXT NOT NULL, `confidence` INTEGER NOT NULL, `version` INTEGER NOT NULL, `createdAt` TEXT, `updatedAt` TEXT, `deletedAt` TEXT, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `budgets` (`id` TEXT NOT NULL, `categoryId` TEXT, `period` TEXT NOT NULL, `amountMinor` INTEGER NOT NULL, `currency` TEXT NOT NULL, `rollover` INTEGER NOT NULL, `version` INTEGER NOT NULL, `createdAt` TEXT, `updatedAt` TEXT, `deletedAt` TEXT, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `goals` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `targetMinor` INTEGER NOT NULL, `currency` TEXT NOT NULL, `targetDate` TEXT NOT NULL, `accountId` TEXT, `version` INTEGER NOT NULL, `createdAt` TEXT, `updatedAt` TEXT, `deletedAt` TEXT, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `outbox_mutations` (`mutationId` TEXT NOT NULL, `clientId` TEXT NOT NULL, `entity` TEXT NOT NULL, `entityId` TEXT NOT NULL, `op` TEXT NOT NULL, `baseVersion` INTEGER NOT NULL, `payloadJson` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `state` TEXT NOT NULL, `serverVersion` INTEGER, `serverPayloadJson` TEXT, `conflictReason` TEXT, `attempts` INTEGER NOT NULL, `lastError` TEXT, PRIMARY KEY(`mutationId`))",
            "CREATE TABLE IF NOT EXISTS `sync_state` (`id` INTEGER NOT NULL, `lastSeq` INTEGER NOT NULL, `lastSyncAt` TEXT, `bootstrapDone` INTEGER NOT NULL, `clientId` TEXT NOT NULL, `lastError` TEXT, PRIMARY KEY(`id`))",
        )

        val V2_INDEXES = listOf(
            "CREATE INDEX IF NOT EXISTS `index_accounts_deletedAt` ON `accounts` (`deletedAt`)",
            "CREATE INDEX IF NOT EXISTS `index_categories_deletedAt` ON `categories` (`deletedAt`)",
            "CREATE INDEX IF NOT EXISTS `index_categories_kind` ON `categories` (`kind`)",
            "CREATE INDEX IF NOT EXISTS `index_transactions_deletedAt` ON `transactions` (`deletedAt`)",
            "CREATE INDEX IF NOT EXISTS `index_transactions_date` ON `transactions` (`date`)",
            "CREATE INDEX IF NOT EXISTS `index_transactions_accountId` ON `transactions` (`accountId`)",
            "CREATE INDEX IF NOT EXISTS `index_subscriptions_deletedAt` ON `subscriptions` (`deletedAt`)",
            "CREATE INDEX IF NOT EXISTS `index_subscriptions_nextRenewal` ON `subscriptions` (`nextRenewal`)",
            "CREATE INDEX IF NOT EXISTS `index_budgets_deletedAt` ON `budgets` (`deletedAt`)",
            "CREATE INDEX IF NOT EXISTS `index_budgets_period` ON `budgets` (`period`)",
            "CREATE INDEX IF NOT EXISTS `index_goals_deletedAt` ON `goals` (`deletedAt`)",
            "CREATE INDEX IF NOT EXISTS `index_outbox_mutations_entityId` ON `outbox_mutations` (`entityId`)",
            "CREATE INDEX IF NOT EXISTS `index_outbox_mutations_state` ON `outbox_mutations` (`state`)",
            "CREATE INDEX IF NOT EXISTS `index_outbox_mutations_createdAt` ON `outbox_mutations` (`createdAt`)",
        )
    }
}
