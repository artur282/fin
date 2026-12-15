package com.artur282.fin.data.db

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** S2/S3: plaintext header detection decides whether the one-time migration runs. */
class DatabaseEncryptionTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun detectsThePlaintextSqliteHeader() {
        val file = temp.newFile("plain.db")
        file.writeBytes(HEADER + ByteArray(100))

        assertTrue(DatabaseEncryption.isPlaintextSqlite(file))
    }

    @Test
    fun rejectsEmptyShortAndMissingFiles() {
        val empty = temp.newFile("empty.db").apply { writeBytes(ByteArray(0)) }
        val short = temp.newFile("short.db").apply { writeBytes("SQLite format 3".toByteArray()) }

        assertFalse(DatabaseEncryption.isPlaintextSqlite(empty))
        assertFalse(DatabaseEncryption.isPlaintextSqlite(short))
        assertFalse(DatabaseEncryption.isPlaintextSqlite(File(temp.root, "missing.db")))
    }

    @Test
    fun rejectsEncryptedMalformedAndDirectoryPaths() {
        val encrypted = temp.newFile("encrypted.db").apply {
            writeBytes(ByteArray(64) { (it * 7 + 3).toByte() })
        }
        val near = temp.newFile("near.db").apply {
            writeBytes("SQLite format 3 ".toByteArray() + ByteArray(32))
        }

        assertFalse(DatabaseEncryption.isPlaintextSqlite(encrypted))
        assertFalse(DatabaseEncryption.isPlaintextSqlite(near))
        assertFalse(DatabaseEncryption.isPlaintextSqlite(temp.root))
    }

    private companion object {
        val HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    }
}
