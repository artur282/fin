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
            ?: LocalProfile(profileId = newProfileId(), baseCurrency = requested)
                .also(profiles::saveLocalProfile)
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

    private fun normalizeCurrency(raw: String): String {
        val value = raw.trim().uppercase(Locale.ROOT)
        if (!CURRENCY.matches(value)) {
            throw IllegalArgumentException(INVALID_CURRENCY)
        }
        return value
    }

    companion object {
        const val INVALID_CURRENCY = "Base currency must be a 3-10 character uppercase code"
        private val CURRENCY = Regex("[A-Z0-9]{3,10}")
    }
}
