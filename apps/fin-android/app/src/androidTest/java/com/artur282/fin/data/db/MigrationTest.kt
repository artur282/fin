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

    private companion object {
        const val DATABASE_NAME = "migration-test.db"
    }
}
