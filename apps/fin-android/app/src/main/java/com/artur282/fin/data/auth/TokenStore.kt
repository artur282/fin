package com.artur282.fin.data.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.artur282.fin.BuildConfig

/**
 * The only place where tokens live.
 *
 * Values are encrypted with a key held by the Android Keystore
 * (AES-256-SIV for keys, AES-256-GCM for values). Tokens are never logged, never
 * written to disk in the clear and never exposed in UI state.
 *
 * Note: androidx.security:security-crypto is deprecated as of 1.1.0; the
 * migration to a Keystore-backed DataStore is documented in the README.
 */
@Suppress("DEPRECATION")
class TokenStore(context: Context) : TokenSource {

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

    override fun baseUrl(): String =
        prefs.getString(KEY_BASE_URL, null) ?: BuildConfig.DEFAULT_API_BASE_URL

    override fun accessToken(): String? = prefs.getString(KEY_ACCESS_TOKEN, null)

    override fun refreshToken(): String? = prefs.getString(KEY_REFRESH_TOKEN, null)

    fun email(): String? = prefs.getString(KEY_EMAIL, null)

    fun hasSession(): Boolean =
        !accessToken().isNullOrBlank() && !refreshToken().isNullOrBlank()

    fun saveLogin(
        baseUrl: String,
        email: String,
        accessToken: String,
        refreshToken: String,
    ) {
        prefs.edit()
            .putString(KEY_BASE_URL, baseUrl)
            .putString(KEY_EMAIL, email)
            .putString(KEY_ACCESS_TOKEN, accessToken)
            .putString(KEY_REFRESH_TOKEN, refreshToken)
            .apply()
    }

    /** Stores the rotated pair returned by /v1/auth/refresh. */
    override fun saveTokens(accessToken: String, refreshToken: String) {
        prefs.edit()
            .putString(KEY_ACCESS_TOKEN, accessToken)
            .putString(KEY_REFRESH_TOKEN, refreshToken)
            .apply()
    }

    /**
     * Removes the session. The base URL and email stay so the next sign-in is
     * prefilled; the tokens themselves are gone.
     */
    fun clear() {
        prefs.edit()
            .remove(KEY_ACCESS_TOKEN)
            .remove(KEY_REFRESH_TOKEN)
            .apply()
    }

    private companion object {
        const val FILE_NAME = "fin_secure_tokens"
        const val KEY_BASE_URL = "base_url"
        const val KEY_EMAIL = "email"
        const val KEY_ACCESS_TOKEN = "access_token"
        const val KEY_REFRESH_TOKEN = "refresh_token"
    }
}
