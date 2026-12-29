package com.artur282.fin.data.local

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** Device-local secret store for AI provider API keys. */
interface LocalAiKeyStore {
    fun save(providerId: String, apiKey: String)
    fun get(providerId: String): String?
    fun delete(providerId: String)
}

/**
 * Android Keystore-backed implementation (AES-256-SIV keys, AES-256-GCM values).
 *
 * Provider metadata lives in Room; only the secret goes through this store.
 * Values are never logged, never written to the database and never returned to
 * the UI after saving.
 */
@Suppress("DEPRECATION")
class EncryptedLocalAiKeyStore(context: Context) : LocalAiKeyStore {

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

    override fun save(providerId: String, apiKey: String) {
        val id = validatedProviderId(providerId)
        val secret = validatedApiKey(apiKey)
        val stored = try {
            prefs.edit().putString(prefKey(id), secret).commit()
        } catch (e: Exception) {
            throw IllegalStateException(UNAVAILABLE_MESSAGE, e)
        }
        if (!stored) throw IllegalStateException(UNAVAILABLE_MESSAGE)
    }

    override fun get(providerId: String): String? {
        val id = validatedProviderId(providerId)
        return try {
            prefs.getString(prefKey(id), null)
        } catch (e: Exception) {
            throw IllegalStateException(UNAVAILABLE_MESSAGE, e)
        }
    }

    override fun delete(providerId: String) {
        val id = validatedProviderId(providerId)
        val stored = try {
            prefs.edit().remove(prefKey(id)).commit()
        } catch (e: Exception) {
            throw IllegalStateException(UNAVAILABLE_MESSAGE, e)
        }
        if (!stored) throw IllegalStateException(UNAVAILABLE_MESSAGE)
    }

    private fun prefKey(providerId: String): String = "$KEY_PREFIX$providerId"

    private fun validatedProviderId(value: String): String {
        val trimmed = value.trim()
        require(
            trimmed.isNotEmpty() &&
                trimmed.length <= MAX_PROVIDER_ID_LENGTH &&
                trimmed.all { it.isAsciiLetterOrDigit() || it == '-' || it == '_' },
        ) {
            "invalid AI provider key: provider id must be 1-80 characters of letters, digits, '-' and '_'"
        }
        return trimmed
    }

    private fun validatedApiKey(value: String): String {
        val trimmed = value.trim()
        require(trimmed.isNotEmpty()) { "invalid AI provider key: the API key must not be empty" }
        require(trimmed.length <= MAX_SECRET_LENGTH && '\n' !in trimmed && '\r' !in trimmed) {
            "invalid AI provider key: the API key is too long or contains a line break"
        }
        return trimmed
    }

    private fun Char.isAsciiLetterOrDigit(): Boolean =
        this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

    companion object {
        const val FILE_NAME = "fin_secure_ai_keys"
        const val KEY_PREFIX = "ai-provider:"
        const val MAX_PROVIDER_ID_LENGTH = 80
        const val MAX_SECRET_LENGTH = 4096
        const val UNAVAILABLE_MESSAGE =
            "The AI key store is unavailable; AI provider keys cannot be saved or read."
    }
}
