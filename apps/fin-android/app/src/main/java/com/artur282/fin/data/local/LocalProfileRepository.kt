package com.artur282.fin.data.local

import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.data.auth.ProfileStore
import java.util.Locale
import java.util.UUID

/**
 * The local profile lifecycle (S1, S2): create it without any network call,
 * seed an empty ledger, and keep the base currency in Settings.
 */
class LocalProfileRepository(
    private val profiles: ProfileStore,
    private val seed: LedgerSeeder,
    private val newProfileId: () -> String = { UUID.randomUUID().toString() },
) {

    /**
     * "Use on this device": creates the profile when there is none and seeds
     * an empty ledger. Never touches the network and never overwrites a
     * profile that already exists.
     */
    suspend fun useOnThisDevice(
        baseCurrency: String = LocalProfile.DEFAULT_BASE_CURRENCY,
    ): LocalProfile {
        val requested = normalizeCurrency(baseCurrency)
        val profile = profiles.localProfile()
            ?: LocalProfile(
                profileId = newProfileId(),
                baseCurrency = requested,
                preferredLanguage = LocalProfile.DEFAULT_LANGUAGE,
                onboardingCompleted = false,
            ).also(profiles::saveLocalProfile)
        seed.seedIfEmpty(profile.baseCurrency)
        return profile
    }

    /** Repairs an interrupted first run: a profile without its seed gets it. */
    suspend fun ensureSeeded() {
        val profile = profiles.localProfile() ?: return
        seed.seedIfEmpty(profile.baseCurrency)
    }

    /** Settings > base currency. Uppercases and validates a 3-10 character code. */
    fun changeBaseCurrency(raw: String): LocalProfile {
        val profile = profiles.localProfile()
            ?: throw IllegalStateException("There is no local profile")
        val updated = profile.copy(baseCurrency = normalizeCurrency(raw))
        profiles.saveLocalProfile(updated)
        return updated
    }

    /** Settings > preferred language for a local profile. */
    fun changeLanguage(raw: String): LocalProfile {
        val profile = profiles.localProfile()
            ?: throw IllegalStateException("There is no local profile")
        val updated = profile.copy(preferredLanguage = normalizeLanguage(raw))
        profiles.saveLocalProfile(updated)
        return updated
    }

    /** Aligns the pristine starter account with a newly chosen default currency. */
    suspend fun syncStarterCurrency(currency: String) {
        seed.syncStarterCurrency(currency)
    }

    /** Finishes or skips the first-run tour for a local profile. */
    fun completeOnboarding(
        language: String,
        baseCurrency: String? = null,
    ): LocalProfile {
        val profile = profiles.localProfile()
            ?: throw IllegalStateException("There is no local profile")
        val updated = profile.copy(
            preferredLanguage = normalizeLanguage(language),
            baseCurrency = baseCurrency?.let(::normalizeCurrency) ?: profile.baseCurrency,
            onboardingCompleted = true,
        )
        profiles.saveLocalProfile(updated)
        return updated
    }

    private fun normalizeLanguage(raw: String): String {
        val value = raw.trim().lowercase(Locale.ROOT)
        if (value !in LANGUAGES) {
            throw IllegalArgumentException(INVALID_LANGUAGE)
        }
        return value
    }

    private fun normalizeCurrency(raw: String): String {
        val value = raw.trim().uppercase(Locale.ROOT)
        if (!CURRENCY.matches(value)) {
            throw IllegalArgumentException(INVALID_CURRENCY)
        }
        return value
    }

    companion object {
        const val INVALID_CURRENCY = "Default currency must be a 3-10 character uppercase code"
        const val INVALID_LANGUAGE = "Language must be en or es"
        private val LANGUAGES = setOf("en", "es")
        private val CURRENCY = Regex("[A-Z0-9]{3,10}")
    }
}
