package com.artur282.fin.testing

import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.data.auth.ProfileStore

/**
 * In-memory [ProfileStore]. The real one wraps EncryptedSharedPreferences,
 * which needs the Android Keystore and cannot run on the JVM.
 */
class FakeProfileStore(
    var session: Boolean = false,
    var local: LocalProfile? = null,
    var currency: String = LocalProfile.DEFAULT_BASE_CURRENCY,
    var language: String = LocalProfile.DEFAULT_LANGUAGE,
    var onboarding: Boolean = true,
) : ProfileStore {

    var clearCalls = 0
    val savedLogins = mutableListOf<List<String>>()
    val savedLocalProfiles = mutableListOf<LocalProfile>()

    override fun hasSession(): Boolean = session

    override fun localProfile(): LocalProfile? = local

    override fun saveLocalProfile(profile: LocalProfile) {
        local = profile
        savedLocalProfiles += profile
    }

    override fun clearLocalProfile() {
        local = null
        currency = LocalProfile.DEFAULT_BASE_CURRENCY
    }

    override fun baseCurrency(): String = currency

    override fun preferredLanguage(): String = language

    override fun onboardingCompleted(): Boolean = onboarding

    override fun savePreferences(
        preferredLanguage: String?,
        baseCurrency: String?,
        onboardingCompleted: Boolean?,
    ) {
        if (preferredLanguage != null) language = preferredLanguage
        if (baseCurrency != null) currency = baseCurrency
        if (onboardingCompleted != null) onboarding = onboardingCompleted
    }

    override fun saveLogin(
        baseUrl: String,
        email: String,
        accessToken: String,
        refreshToken: String,
        baseCurrency: String,
    ) {
        session = true
        currency = baseCurrency
        savedLogins += listOf(baseUrl, email, accessToken, refreshToken, baseCurrency)
    }

    override fun clear() {
        session = false
        clearCalls += 1
    }
}
