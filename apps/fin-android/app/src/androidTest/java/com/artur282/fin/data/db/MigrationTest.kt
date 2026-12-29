package com.artur282.fin.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The v1 -> v2 upgrade on a real SQLite file: the ALTER TABLE must keep the
 * sync cursor row and leave the new nullable column empty.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        FinDatabase::class.java,
    )

    @Test
    fun migrates1To2KeepingTheSyncRowWithANullLastError() {
        helper.createDatabase(DATABASE_NAME, 1).apply {
            execSQL(
                "INSERT INTO sync_state (id, lastSeq, lastSyncAt, bootstrapDone, clientId) " +
                    "VALUES (1, 42, '2026-12-01T10:00:00Z', 1, 'client-abc')",
            )
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            DATABASE_NAME,
            2,
            true,
            FinDatabase.MIGRATION_1_2,
        )

        migrated.query(
            "SELECT id, lastSeq, lastSyncAt, bootstrapDone, clientId, lastError FROM sync_state",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(1, cursor.count)
            assertEquals(1, cursor.getInt(0))
            assertEquals(42L, cursor.getLong(1))
            assertEquals("2026-12-01T10:00:00Z", cursor.getString(2))
            assertEquals(1, cursor.getInt(3))
            assertEquals("client-abc", cursor.getString(4))
            assertTrue(cursor.isNull(5))
        }
        migrated.close()
    }

    @Test
    fun migrates2To3CreatingFxRatesAndKeepingExistingRows() {
        helper.createDatabase(DATABASE_NAME_23, 2).apply {
            execSQL(
                "INSERT INTO sync_state (id, lastSeq, lastSyncAt, bootstrapDone, clientId, lastError) " +
                    "VALUES (1, 42, '2026-12-01T10:00:00Z', 1, 'client-abc', 'offline')",
            )
            execSQL(
                "INSERT INTO accounts (id, name, type, currency, openingBalanceMinor, version) " +
                    "VALUES ('a1', 'Cash', 'cash', 'EUR', 100, 1)",
            )
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            DATABASE_NAME_23,
            3,
            true,
            FinDatabase.MIGRATION_2_3,
        )

        migrated.query("SELECT id, name FROM accounts WHERE id = 'a1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Cash", cursor.getString(1))
        }
        migrated.query("SELECT lastSeq, lastError FROM sync_state").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(42L, cursor.getLong(0))
            assertEquals("offline", cursor.getString(1))
        }
        migrated.execSQL(
            "INSERT INTO fx_rates (id, fromCurrency, toCurrency, rateDate, rateMicros, " +
                "version, createdAt, updatedAt, deletedAt) VALUES ('r1', 'USD', 'EUR', " +
                "'2026-05-01', 800000, 1, '2026-05-01T00:00:00Z', '2026-05-01T00:00:00Z', NULL)",
        )
        migrated.query("SELECT rateMicros FROM fx_rates WHERE id = 'r1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(800_000L, cursor.getLong(0))
        }
        migrated.close()
    }

    @Test
    fun migrates3To4AddingCurrentApiFieldsAndLocalTables() {
        helper.createDatabase(DATABASE_NAME_34, 3).apply {
            execSQL(
                "INSERT INTO accounts (id, name, type, currency, openingBalanceMinor, version) " +
                    "VALUES ('a1', 'Cash', 'cash', 'EUR', 0, 1)",
            )
            execSQL(
                "INSERT INTO categories (id, name, kind, version) " +
                    "VALUES ('c1', 'Food', 'expense', 1)",
            )
            execSQL(
                "INSERT INTO transactions (id, accountId, date, amountMinor, currency, categoryId, source, version) " +
                    "VALUES ('t1', 'a1', '2026-05-01', -500, 'EUR', 'c1', 'android', 1)",
            )
            execSQL(
                "INSERT INTO subscriptions (id, merchant, amountMinor, currency, cadence, nextRenewal, status, confidence, version) " +
                    "VALUES ('s1', 'Netflix', 1200, 'EUR', 'monthly', '2026-06-01', 'confirmed', 80, 1)",
            )
            execSQL(
                "INSERT INTO goals (id, name, targetMinor, currency, targetDate, version) " +
                    "VALUES ('g1', 'Trip', 100000, 'EUR', '2026-12-01', 1)",
            )
            execSQL(
                "INSERT INTO fx_rates (id, fromCurrency, toCurrency, rateDate, rateMicros, version) " +
                    "VALUES ('r1', 'USD', 'EUR', '2026-05-01', 800000, 1)",
            )
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            DATABASE_NAME_34,
            4,
            true,
            FinDatabase.MIGRATION_3_4,
        )

        migrated.query("SELECT bucket FROM categories WHERE id = 'c1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertTrue(cursor.isNull(0))
        }
        migrated.query("SELECT direction FROM subscriptions WHERE id = 's1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("expense", cursor.getString(0))
        }
        migrated.query("SELECT priority FROM goals WHERE id = 'g1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(100, cursor.getInt(0))
        }
        migrated.query("SELECT rateMicros, source FROM fx_rates WHERE id = 'r1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(800_000L, cursor.getLong(0))
            assertEquals("manual", cursor.getString(1))
        }
        migrated.query("SELECT transferId FROM transactions WHERE id = 't1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertTrue(cursor.isNull(0))
        }
        migrated.execSQL(
            "INSERT INTO planning_settings (id, needsPct, wantsPct, savingsPct) VALUES (1, 50, 30, 20)",
        )
        migrated.close()
    }

    @Test
    fun migrates4To5AddingCategoryRules() {
        helper.createDatabase(DATABASE_NAME_45, 4).apply { close() }

        val migrated = helper.runMigrationsAndValidate(
            DATABASE_NAME_45,
            5,
            true,
            FinDatabase.MIGRATION_4_5,
        )
        migrated.execSQL(
            "INSERT INTO category_rules (id, matchPattern, categoryId, version) " +
                "VALUES ('rule-1', 'mercadona', 'c1', 0)",
        )
        migrated.query("SELECT matchPattern FROM category_rules WHERE id = 'rule-1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("mercadona", cursor.getString(0))
        }
        migrated.close()
    }

    private companion object {
        const val DATABASE_NAME = "migration-test.db"
        const val DATABASE_NAME_23 = "migration-2-3-test.db"
        const val DATABASE_NAME_34 = "migration-3-4-test.db"
        const val DATABASE_NAME_45 = "migration-4-5-test.db"
    }
}
