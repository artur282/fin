package com.artur282.fin.data.auth

/** A device-only identity (S2): no token, no server, one per install. */
data class LocalProfile(
    val profileId: String,
    val baseCurrency: String = DEFAULT_BASE_CURRENCY,
    val preferredLanguage: String = "en",
    val onboardingCompleted: Boolean = false,
) {
    companion object {
        const val DEFAULT_BASE_CURRENCY = "EUR"
        const val DEFAULT_LANGUAGE = "en"
        const val MODE_LOCAL = "local"
        const val MODE_SERVER = "server"
    }
}

/**
 * The persistent profile: either a server session (tokens) or a local profile
 * (id and base currency). Implemented by [TokenStore]; a fake stands in for it
 * in JVM tests because EncryptedSharedPreferences needs the Android Keystore.
 */
interface ProfileStore {
    fun hasSession(): Boolean

    fun localProfile(): LocalProfile?

    fun saveLocalProfile(profile: LocalProfile)

    fun clearLocalProfile()

    fun baseCurrency(): String

    fun preferredLanguage(): String = LocalProfile.DEFAULT_LANGUAGE

    fun onboardingCompleted(): Boolean = true

    /** Server-profile preferences saved through PATCH /v1/me. */
    fun savePreferences(
        preferredLanguage: String? = null,
        baseCurrency: String? = null,
        onboardingCompleted: Boolean? = null,
    ) {}

    fun saveLogin(
        baseUrl: String,
        email: String,
        accessToken: String,
        refreshToken: String,
        baseCurrency: String,
    )

    /** Removes the server tokens only; the local profile is managed separately. */
    fun clear()
}
