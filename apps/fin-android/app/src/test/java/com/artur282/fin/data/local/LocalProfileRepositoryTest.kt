package com.artur282.fin.data.local

import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.testing.FakeProfileStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalProfileRepositoryTest {

    @Test
    fun useOnThisDeviceCreatesALocalProfileWithoutTokens() = runTest {
        val store = FakeProfileStore()
        val seeded = mutableListOf<String>()
        val repo = LocalProfileRepository(
            profiles = store,
            seed = LedgerSeeder { currency ->
                seeded += currency
                true
            },
            newProfileId = { "profile-1" },
        )

        val profile = repo.useOnThisDevice()

        assertEquals(LocalProfile("profile-1", "EUR"), profile)
        assertEquals(profile, store.localProfile())
        assertFalse(store.hasSession())
        assertTrue(store.savedLogins.isEmpty())
        assertEquals(listOf("EUR"), seeded)
    }

    @Test
    fun useOnThisDeviceKeepsAnExistingProfileAndItsCurrency() = runTest {
        val store = FakeProfileStore(local = LocalProfile("profile-1", "ARS"))
        val seeded = mutableListOf<String>()
        val repo = LocalProfileRepository(
            profiles = store,
            seed = LedgerSeeder { currency ->
                seeded += currency
                false
            },
            newProfileId = { "profile-2" },
        )

        val profile = repo.useOnThisDevice()

        assertEquals(LocalProfile("profile-1", "ARS"), profile)
        // An existing profile is never rewritten and keeps its currency.
        assertTrue(store.savedLocalProfiles.isEmpty())
        assertEquals(listOf("ARS"), seeded)
    }

    @Test
    fun aRequestedBaseCurrencyIsNormalisedAndUsedForAFreshProfile() = runTest {
        val store = FakeProfileStore()
        val repo = LocalProfileRepository(
            profiles = store,
            seed = LedgerSeeder { true },
            newProfileId = { "profile-1" },
        )

        val profile = repo.useOnThisDevice(baseCurrency = " usd ")

        assertEquals("USD", profile.baseCurrency)
        assertEquals("USD", store.localProfile()?.baseCurrency)
    }

    @Test
    fun changeBaseCurrencyRewritesTheProfileAndRejectsGarbage() = runTest {
        val store = FakeProfileStore(local = LocalProfile("profile-1", "EUR"))
        val repo = LocalProfileRepository(
            profiles = store,
            seed = LedgerSeeder { false },
            newProfileId = { "profile-2" },
        )

        repo.changeBaseCurrency("jpy")
        assertEquals(LocalProfile("profile-1", "JPY"), store.localProfile())

        val failure = assertThrows(IllegalArgumentException::class.java) {
            repo.changeBaseCurrency("toolongcode1")
        }
        assertEquals("Default currency must be a 3-10 character uppercase code", failure.message)
        assertEquals(LocalProfile("profile-1", "JPY"), store.localProfile())
    }

    @Test
    fun freshProfileStartsOnboardingAndCompletionStoresLanguageAndDefaultCurrency() = runTest {
        val store = FakeProfileStore()
        val repo = LocalProfileRepository(
            profiles = store,
            seed = LedgerSeeder { true },
            newProfileId = { "profile-1" },
        )
        val fresh = repo.useOnThisDevice()
        assertFalse(fresh.onboardingCompleted)
        assertEquals("en", fresh.preferredLanguage)

        repo.changeLanguage("es")
        repo.changeBaseCurrency("usdc")
        val done = repo.completeOnboarding("es", " usd ")
        assertTrue(done.onboardingCompleted)
        assertEquals("es", done.preferredLanguage)
        assertEquals("USD", done.baseCurrency)
        assertEquals(done, store.localProfile())
    }

    @Test
    fun ensureSeededDoesNothingWithoutALocalProfile() = runTest {
        val store = FakeProfileStore()
        var calls = 0
        val repo = LocalProfileRepository(
            profiles = store,
            seed = LedgerSeeder {
                calls += 1
                true
            },
        )

        repo.ensureSeeded()

        assertEquals(0, calls)
    }

    @Test
    fun ensureSeededSeedsWithTheProfileCurrency() = runTest {
        val store = FakeProfileStore(local = LocalProfile("profile-1", "GBP"))
        val seeded = mutableListOf<String>()
        val repo = LocalProfileRepository(
            profiles = store,
            seed = LedgerSeeder { currency ->
                seeded += currency
                true
            },
        )

        repo.ensureSeeded()

        assertEquals(listOf("GBP"), seeded)
    }
}
