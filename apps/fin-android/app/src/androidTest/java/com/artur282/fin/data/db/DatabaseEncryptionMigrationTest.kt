package com.artur282.fin.data.db

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * S2/S3: a legacy plaintext fin.db is migrated in place to SQLCipher before
 * Room opens it, preserving rows and schema; a missing wrapped key is a typed
 * failure that leaves the encrypted file untouched.
 *
 * Device/emulator execution is pending in this environment; this test is
 * compiled with compileDebugAndroidTestKotlin.
 */
@RunWith(AndroidJUnit4::class)
class DatabaseEncryptionMigrationTest {

    private lateinit var context: Context
    private val openDatabases = mutableListOf<FinDatabase>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        deleteDatabases()
    }

    @After
    fun tearDown() {
        openDatabases.forEach { runCatching { it.close() } }
        openDatabases.clear()
        deleteDatabases()
    }

    @Test
    fun migratesAPlaintextDatabaseInPlacePreservingDataAndSchema() = runBlocking {
        val keyStore = DatabaseKeyStore(MemoryStorage())
        createPlaintextLedger()
        val target = context.getDatabasePath(FinDatabase.NAME)
        val staleWal = File(target.parentFile, "${target.name}-wal").apply { writeBytes(ByteArray(16)) }
        val staleShm = File(target.parentFile, "${target.name}-shm").apply { writeBytes(ByteArray(16)) }
        assertTrue(DatabaseEncryption.isPlaintextSqlite(target))

        val database = track(FinDatabase.build(context, keyStore))
        assertEquals("Cash", database.accountDao().get("a1")?.name)
        assertEquals(1234L, database.transactionDao().get("t1")?.amountMinor)
        assertEquals(42L, database.syncStateDao().get()?.lastSeq)
        database.close()
        openDatabases.remove(database)

        assertFalse(DatabaseEncryption.isPlaintextSqlite(target))
        assertFalse(staleWal.exists())
        assertFalse(staleShm.exists())
        assertTrue(keyStore.existing()?.matches(Regex("[0-9a-f]{64}")) == true)

        val reopened = track(FinDatabase.build(context, keyStore))
        assertEquals("Cash", reopened.accountDao().get("a1")?.name)
        assertEquals(1234L, reopened.transactionDao().get("t1")?.amountMinor)
        assertEquals(42L, reopened.syncStateDao().get()?.lastSeq)
    }

    @Test
    fun refusesAnEncryptedDatabaseWhenTheKeyIsMissingWithoutDeletingIt() = runBlocking {
        val firstStore = DatabaseKeyStore(MemoryStorage())
        createPlaintextLedger()
        val target = context.getDatabasePath(FinDatabase.NAME)
        val encrypted = track(FinDatabase.build(context, firstStore))
        encrypted.close()
        openDatabases.remove(encrypted)
        assertFalse(DatabaseEncryption.isPlaintextSqlite(target))
        val before = target.readBytes()

        assertThrows(DatabaseKeyException.Missing::class.java) {
            FinDatabase.build(context, DatabaseKeyStore(MemoryStorage()))
        }

        assertTrue(target.isFile)
        assertArrayEquals(before, target.readBytes())
    }

    private suspend fun createPlaintextLedger() {
        val plainName = PLAINTEXT_NAME
        context.deleteDatabase(plainName)
        val plain = Room.databaseBuilder(context, FinDatabase::class.java, plainName)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .allowMainThreadQueries()
            .build()
        try {
            plain.accountDao().upsert(
                AccountEntity(
                    id = "a1",
                    name = "Cash",
                    type = "cash",
                    currency = "EUR",
                    openingBalanceMinor = 100,
                ),
            )
            plain.transactionDao().upsert(
                TransactionEntity(
                    id = "t1",
                    accountId = "a1",
                    date = "2026-05-01",
                    amountMinor = 1234,
                    currency = "EUR",
                ),
            )
            plain.syncStateDao().insertIfMissing(
                SyncStateEntity(lastSeq = 42, bootstrapDone = true, clientId = "client-abc"),
            )
        } finally {
            plain.close()
        }
        val source = context.getDatabasePath(plainName)
        val target = context.getDatabasePath(FinDatabase.NAME)
        target.parentFile?.mkdirs()
        source.copyTo(target, overwrite = true)
        context.deleteDatabase(plainName)
    }

    private fun track(database: FinDatabase): FinDatabase {
        openDatabases += database
        return database
    }

    private fun deleteDatabases() {
        context.deleteDatabase(FinDatabase.NAME)
        context.deleteDatabase("${FinDatabase.NAME}.encrypted.tmp")
        context.deleteDatabase(PLAINTEXT_NAME)
    }

    private class MemoryStorage : DatabaseKeyStorage {
        var value: String? = null

        override fun read(): String? = value

        override fun write(hexKey: String): Boolean {
            value = hexKey
            return true
        }
    }

    private companion object {
        const val PLAINTEXT_NAME = "plaintext-legacy.db"
    }
}
