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
class TokenStore(context: Context) : TokenSource, ProfileStore {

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

    /** local or server; null before the first choice. */
    fun mode(): String? = prefs.getString(KEY_MODE, null)

    override fun hasSession(): Boolean =
        !accessToken().isNullOrBlank() && !refreshToken().isNullOrBlank()

    /** The local profile, or null when this install is on a server session. */
    override fun localProfile(): LocalProfile? {
        val id = prefs.getString(KEY_LOCAL_PROFILE_ID, null) ?: return null
        return LocalProfile(
            profileId = id,
            baseCurrency = baseCurrency(),
            preferredLanguage = prefs.getString(KEY_LOCAL_LANGUAGE, null) ?: LocalProfile.DEFAULT_LANGUAGE,
            // Profiles created before the tour existed are treated as complete.
            onboardingCompleted = prefs.getBoolean(KEY_LOCAL_ONBOARDING, true),
        )
    }

    override fun saveLocalProfile(profile: LocalProfile) {
        prefs.edit()
            .putString(KEY_MODE, LocalProfile.MODE_LOCAL)
            .putString(KEY_LOCAL_PROFILE_ID, profile.profileId)
            .putString(KEY_BASE_CURRENCY, profile.baseCurrency)
            .putString(KEY_LOCAL_LANGUAGE, profile.preferredLanguage)
            .putBoolean(KEY_LOCAL_ONBOARDING, profile.onboardingCompleted)
            .apply()
    }

    /** A local sign-out drops the identity only: the Room ledger stays on disk. */
    override fun clearLocalProfile() {
        prefs.edit()
            .remove(KEY_LOCAL_PROFILE_ID)
            .remove(KEY_MODE)
            .remove(KEY_BASE_CURRENCY)
            .remove(KEY_LOCAL_LANGUAGE)
            .remove(KEY_LOCAL_ONBOARDING)
            .apply()
    }

    override fun baseCurrency(): String =
        prefs.getString(KEY_BASE_CURRENCY, null) ?: LocalProfile.DEFAULT_BASE_CURRENCY

    override fun preferredLanguage(): String =
        prefs.getString(KEY_PREFERRED_LANGUAGE, null) ?: LocalProfile.DEFAULT_LANGUAGE

    override fun onboardingCompleted(): Boolean =
        prefs.getBoolean(KEY_ONBOARDING, true)

    override fun savePreferences(
        preferredLanguage: String?,
        baseCurrency: String?,
        onboardingCompleted: Boolean?,
    ) {
        val editor = prefs.edit()
        if (preferredLanguage != null) editor.putString(KEY_PREFERRED_LANGUAGE, preferredLanguage)
        if (baseCurrency != null) editor.putString(KEY_BASE_CURRENCY, baseCurrency)
        if (onboardingCompleted != null) editor.putBoolean(KEY_ONBOARDING, onboardingCompleted)
        editor.apply()
    }

    override fun saveLogin(
        baseUrl: String,
        email: String,
        accessToken: String,
        refreshToken: String,
        baseCurrency: String,
    ) {
        prefs.edit()
            .putString(KEY_MODE, LocalProfile.MODE_SERVER)
            .putString(KEY_BASE_URL, baseUrl)
            .putString(KEY_EMAIL, email)
            .putString(KEY_ACCESS_TOKEN, accessToken)
            .putString(KEY_REFRESH_TOKEN, refreshToken)
            .putString(KEY_BASE_CURRENCY, baseCurrency)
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
    override fun clear() {
        prefs.edit()
            .remove(KEY_ACCESS_TOKEN)
            .remove(KEY_REFRESH_TOKEN)
            .apply()
    }

    private companion object {
        const val FILE_NAME = "fin_secure_tokens"
        const val KEY_MODE = "profile_mode"
        const val KEY_LOCAL_PROFILE_ID = "local_profile_id"
        const val KEY_BASE_CURRENCY = "base_currency"
        const val KEY_LOCAL_LANGUAGE = "local_language"
        const val KEY_LOCAL_ONBOARDING = "local_onboarding_completed"
        const val KEY_PREFERRED_LANGUAGE = "preferred_language"
        const val KEY_ONBOARDING = "onboarding_completed"
        const val KEY_BASE_URL = "base_url"
        const val KEY_EMAIL = "email"
        const val KEY_ACCESS_TOKEN = "access_token"
        const val KEY_REFRESH_TOKEN = "refresh_token"
    }
}
