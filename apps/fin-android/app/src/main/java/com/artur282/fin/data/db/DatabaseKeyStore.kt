package com.artur282.fin.data.db

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.SecureRandom

/**
 * Typed failures of the database encryption key lifecycle. Callers must not
 * fall back to plaintext when any of these is thrown.
 */
sealed class DatabaseKeyException(message: String, cause: Throwable? = null) :
    Exception(message, cause) {
    /** The Android Keystore or EncryptedSharedPreferences could not be used. */
    class Unavailable(message: String, cause: Throwable? = null) :
        DatabaseKeyException(message, cause)

    /** An encrypted database exists but no wrapped key is stored. */
    class Missing : DatabaseKeyException("The encrypted database key is missing")

    /** The stored value is not a 64-character lowercase hex key. */
    class Malformed : DatabaseKeyException("The stored database key is malformed")

    /** A generated key could not be persisted or read back unchanged. */
    class NotPersisted : DatabaseKeyException("The database key could not be stored")
}

/** Read/write seam so the key lifecycle is unit-testable without the Keystore. */
interface DatabaseKeyStorage {
    fun read(): String?

    /** Must persist durably (commit) before returning true. */
    fun write(hexKey: String): Boolean
}

/**
 * Wraps the database passphrase with the Android Keystore through
 * EncryptedSharedPreferences (AES-256-SIV keys, AES-256-GCM values), the same
 * custody pattern as [com.artur282.fin.data.auth.TokenStore].
 */
@Suppress("DEPRECATION")
class EncryptedDatabaseKeyStorage(context: Context) : DatabaseKeyStorage {
    private val appContext = context.applicationContext

    private val prefs: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            FILE_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    override fun read(): String? = try {
        prefs.getString(KEY_DATABASE_PASSPHRASE, null)
    } catch (e: DatabaseKeyException) {
        throw e
    } catch (e: Exception) {
        throw DatabaseKeyException.Unavailable(
            "The encrypted database key store is unavailable",
            e,
        )
    }

    override fun write(hexKey: String): Boolean = try {
        prefs.edit().putString(KEY_DATABASE_PASSPHRASE, hexKey).commit()
    } catch (e: DatabaseKeyException) {
        throw e
    } catch (e: Exception) {
        throw DatabaseKeyException.Unavailable(
            "The encrypted database key store could not store the key",
            e,
        )
    }

    companion object {
        const val FILE_NAME = "fin_secure_db_key"
        const val KEY_DATABASE_PASSPHRASE = "database_passphrase"
    }
}

/**
 * Owns the SQLCipher database passphrase: 32 random bytes stored only as
 * 64 lowercase hex characters inside [EncryptedDatabaseKeyStorage].
 *
 * Get-or-create is serialized in-process, writes with commit and verifies the
 * read-back. The passphrase is never logged, stored in Room or exported.
 */
class DatabaseKeyStore(
    private val storage: DatabaseKeyStorage,
    private val random: SecureRandom = SecureRandom(),
) {
    constructor(context: Context) : this(EncryptedDatabaseKeyStorage(context))

    /** The stored key, or null when none exists yet; malformed data is typed. */
    fun existing(): String? = synchronized(LOCK) { readValidated() }

    /** Returns the stored key, or generates and persists one exactly once. */
    fun getOrCreate(): String = synchronized(LOCK) {
        readValidated()?.let { return it }
        val generated = generateKey(random)
        val written = try {
            storage.write(generated)
        } catch (e: DatabaseKeyException) {
            throw e
        } catch (e: Exception) {
            throw DatabaseKeyException.Unavailable(
                "The encrypted database key store could not store the key",
                e,
            )
        }
        if (!written) throw DatabaseKeyException.NotPersisted()
        if (readValidated() != generated) throw DatabaseKeyException.NotPersisted()
        generated
    }

    private fun readValidated(): String? {
        val stored = try {
            storage.read()
        } catch (e: DatabaseKeyException) {
            throw e
        } catch (e: Exception) {
            throw DatabaseKeyException.Unavailable(
                "The encrypted database key store is unavailable",
                e,
            )
        } ?: return null
        if (!isValidHex(stored)) throw DatabaseKeyException.Malformed()
        return stored
    }

    companion object {
        const val KEY_BYTES = 32
        const val HEX_LENGTH = KEY_BYTES * 2

        private val LOCK = Any()
        private const val HEX_DIGITS = "0123456789abcdef"

        fun isValidHex(value: String): Boolean {
            if (value.length != HEX_LENGTH) return false
            for (c in value) {
                if (c !in '0'..'9' && c !in 'a'..'f') return false
            }
            return true
        }

        private fun generateKey(random: SecureRandom): String {
            val bytes = ByteArray(KEY_BYTES)
            random.nextBytes(bytes)
            val out = CharArray(HEX_LENGTH)
            for (i in bytes.indices) {
                val value = bytes[i].toInt() and 0xff
                out[i * 2] = HEX_DIGITS[value ushr 4]
                out[i * 2 + 1] = HEX_DIGITS[value and 0x0f]
            }
            return String(out)
        }
    }
}
