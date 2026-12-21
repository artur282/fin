package com.artur282.fin.data.db

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import net.zetetic.database.sqlcipher.SQLiteDatabase

/** Typed failures while preparing the SQLCipher database. */
sealed class DatabaseEncryptionException(message: String, cause: Throwable? = null) :
    Exception(message, cause) {
    class NativeLibraryUnavailable(cause: Throwable? = null) :
        DatabaseEncryptionException("The SQLCipher native library could not be loaded", cause)

    class MigrationFailed(message: String, cause: Throwable? = null) :
        DatabaseEncryptionException(message, cause)

    class WrongKey(cause: Throwable? = null) :
        DatabaseEncryptionException("The encrypted database cannot be opened with the stored key", cause)
}

/**
 * S2: SQLCipher setup for Room.
 *
 * Loads the native library, resolves the wrapped passphrase and migrates a
 * legacy plaintext `fin.db` in place before Room opens it. Never falls back to
 * plaintext, never logs the passphrase and never deletes the original file
 * unless a verified encrypted copy has already replaced it.
 */
object DatabaseEncryption {
    private const val SQLCIPHER_LIBRARY = "sqlcipher"
    private val PLAINTEXT_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    private const val EMPTY_PASSWORD = ""
    private val SIDECARS = listOf("-wal", "-shm")

    fun loadNativeLibrary() {
        try {
            System.loadLibrary(SQLCIPHER_LIBRARY)
        } catch (e: UnsatisfiedLinkError) {
            throw DatabaseEncryptionException.NativeLibraryUnavailable(e)
        }
    }

    /** True when the file starts with the 16-byte plaintext SQLite header. */
    fun isPlaintextSqlite(file: File): Boolean {
        if (!file.isFile || file.length() < PLAINTEXT_HEADER.size) return false
        return try {
            FileInputStream(file).use { input ->
                val head = ByteArray(PLAINTEXT_HEADER.size)
                var offset = 0
                while (offset < head.size) {
                    val read = input.read(head, offset, head.size - offset)
                    if (read < 0) return false
                    offset += read
                }
                head.contentEquals(PLAINTEXT_HEADER)
            }
        } catch (e: IOException) {
            false
        }
    }

    /**
     * Resolves the key and prepares [FinDatabase.NAME], returning the UTF-8
     * passphrase bytes for `SupportOpenHelperFactory`. Key failures happen
     * before any database file is opened.
     */
    fun prepare(context: Context, keyStore: DatabaseKeyStore): ByteArray {
        loadNativeLibrary()
        val databaseFile = context.getDatabasePath(FinDatabase.NAME)
        val exists = databaseFile.exists()
        val plaintext = exists && isPlaintextSqlite(databaseFile)
        val passphrase = when {
            !exists -> keyStore.getOrCreate()
            plaintext -> keyStore.getOrCreate()
            else -> keyStore.existing() ?: throw DatabaseKeyException.Missing()
        }
        if (plaintext) {
            migratePlaintextToEncrypted(databaseFile, passphrase)
        } else if (exists) {
            verifyEncrypted(databaseFile, passphrase, integrityCheck = false) { cause ->
                DatabaseEncryptionException.WrongKey(cause)
            }
        }
        return passphrase.toByteArray(Charsets.UTF_8)
    }

    /**
     * In-place plaintext -> SQLCipher migration using the documented raw
     * SQLCipher workflow: open with no password, export into a temp file with
     * the passphrase, detach, verify the copy, drop stale sidecars and
     * atomically replace the original. The temp file is cleaned on failure and
     * the original stays untouched until the verified swap.
     */
    fun migratePlaintextToEncrypted(databaseFile: File, passphrase: String) {
        val parent = databaseFile.parentFile
            ?: throw DatabaseEncryptionException.MigrationFailed("Database directory is missing")
        val temp = File(parent, "${databaseFile.name}.encrypted.tmp")
        cleanupTemp(temp)
        try {
            val plaintext = try {
                SQLiteDatabase.openDatabase(
                    databaseFile.absolutePath,
                    EMPTY_PASSWORD,
                    null,
                    SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
                    null,
                    null,
                )
            } catch (e: Exception) {
                throw DatabaseEncryptionException.MigrationFailed(
                    "The plaintext database could not be opened",
                    e,
                )
            }
            try {
                val userVersion = plaintext.rawQuery("PRAGMA user_version", null).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getInt(0) else 0
                }
                // Bound parameters keep the passphrase out of SQL text and logs.
                plaintext.execSQL(
                    "ATTACH DATABASE ? AS encrypted KEY ?;",
                    arrayOf(temp.absolutePath, passphrase),
                )
                plaintext.rawQuery("SELECT sqlcipher_export('encrypted');", null).use { cursor ->
                    cursor.moveToFirst()
                }
                if (userVersion > 0) {
                    plaintext.execSQL("PRAGMA encrypted.user_version = $userVersion;")
                }
                plaintext.execSQL("DETACH DATABASE encrypted;")
            } finally {
                plaintext.close()
            }
            verifyEncrypted(temp, passphrase, integrityCheck = true) { cause ->
                DatabaseEncryptionException.MigrationFailed(
                    "The encrypted copy could not be verified",
                    cause,
                )
            }
            deleteSidecars(databaseFile)
            replaceAtomically(temp, databaseFile)
            cleanupTemp(temp)
        } catch (e: DatabaseEncryptionException) {
            cleanupTemp(temp)
            throw e
        } catch (e: Exception) {
            cleanupTemp(temp)
            throw DatabaseEncryptionException.MigrationFailed(
                "The plaintext database could not be migrated",
                e,
            )
        }
    }

    private inline fun verifyEncrypted(
        file: File,
        passphrase: String,
        integrityCheck: Boolean,
        mapFailure: (Throwable) -> DatabaseEncryptionException,
    ) {
        if (!file.isFile) throw mapFailure(IllegalStateException("Database file is missing"))
        val db = try {
            SQLiteDatabase.openDatabase(
                file.absolutePath,
                passphrase,
                null,
                SQLiteDatabase.OPEN_READONLY,
                null,
                null,
            )
        } catch (e: Exception) {
            throw mapFailure(e)
        }
        try {
            if (integrityCheck) {
                val cursor = db.rawQuery("PRAGMA cipher_integrity_check", null)
                try {
                    if (cursor.moveToFirst()) {
                        throw mapFailure(
                            IllegalStateException(
                                cursor.getString(0) ?: "SQLCipher integrity check failed",
                            ),
                        )
                    }
                } finally {
                    cursor.close()
                }
            }
        } catch (e: DatabaseEncryptionException) {
            throw e
        } catch (e: Exception) {
            throw mapFailure(e)
        } finally {
            db.close()
        }
    }

    private fun deleteSidecars(databaseFile: File) {
        for (suffix in SIDECARS) {
            val sidecar = File(databaseFile.parentFile, databaseFile.name + suffix)
            if (sidecar.exists() && !sidecar.delete()) {
                throw DatabaseEncryptionException.MigrationFailed(
                    "Could not remove stale ${sidecar.name}",
                )
            }
        }
    }

    private fun replaceAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private fun cleanupTemp(temp: File) {
        runCatching { temp.delete() }
        for (suffix in SIDECARS) {
            runCatching { File(temp.parentFile, temp.name + suffix).delete() }
        }
    }
}
