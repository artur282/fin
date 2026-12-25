package com.artur282.fin.ui.onboarding

import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.data.local.LedgerSeeder
import com.artur282.fin.data.local.LocalProfileRepository
import com.artur282.fin.testing.FakeProfileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OnboardingViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun repository(store: FakeProfileStore) = LocalProfileRepository(
        profiles = store,
        seed = LedgerSeeder { true },
        newProfileId = { "profile-new" },
    )

    @Test
    fun localTourSavesLanguageDefaultCurrencyAndCompletesOnboarding() = runTest(dispatcher) {
        val store = FakeProfileStore(
            local = LocalProfile("profile-1", "EUR", "en", onboardingCompleted = false),
        )
        val repo = repository(store)
        var completed = false
        val vm = OnboardingViewModel(
            api = null,
            profiles = store,
            localProfiles = repo,
            local = true,
            onComplete = { completed = true },
        )

        assertEquals(OnboardingStep.WELCOME, vm.state.value.step)
        assertTrue(vm.state.value.local)
        vm.onLanguageChange("es")
        vm.onDefaultCurrencyChange("usdc")
        vm.continueFromWelcome()
        vm.saveCurrency()
        advanceUntilIdle()
        assertEquals(OnboardingStep.AI, vm.state.value.step)
        assertEquals("USDC", store.localProfile()?.baseCurrency)
        assertEquals("es", store.localProfile()?.preferredLanguage)
        assertFalse(store.localProfile()?.onboardingCompleted == true)

        vm.continueFromAi()
        assertEquals(OnboardingStep.ACCOUNT, vm.state.value.step)
        vm.continueFromAccount()
        assertEquals(OnboardingStep.DONE, vm.state.value.step)
        vm.finish()
        assertTrue(completed)
        assertTrue(vm.state.value.finished)
        assertTrue(store.localProfile()?.onboardingCompleted == true)
        assertEquals("USDC", store.localProfile()?.baseCurrency)
        assertEquals("es", store.localProfile()?.preferredLanguage)
    }

    @Test
    fun localTourRejectsInvalidCurrencyAndCanBeSkipped() = runTest(dispatcher) {
        val store = FakeProfileStore(
            local = LocalProfile("profile-1", "EUR", "en", onboardingCompleted = false),
        )
        val repo = repository(store)
        var completed = false
        val vm = OnboardingViewModel(
            api = null,
            profiles = store,
            localProfiles = repo,
            local = true,
            onComplete = { completed = true },
        )

        vm.continueFromWelcome()
        vm.onDefaultCurrencyChange("nope-too-long")
        vm.saveCurrency()
        advanceUntilIdle()
        assertEquals(OnboardingStep.CURRENCY, vm.state.value.step)
        assertTrue(vm.state.value.error?.contains("3-10") == true)
        assertEquals("EUR", store.localProfile()?.baseCurrency)

        vm.skipTour()
        assertTrue(completed)
        assertTrue(store.localProfile()?.onboardingCompleted == true)
        assertEquals("EUR", store.localProfile()?.baseCurrency)
    }

    @Test
    fun existingProfilesAreTreatedAsCompletedByDefault() {
        val store = FakeProfileStore(local = LocalProfile("profile-1", "USD", "es", onboardingCompleted = true))
        val vm = OnboardingViewModel(null, store, repository(store), true)
        assertEquals("es", vm.state.value.language)
        assertEquals("USD", vm.state.value.defaultCurrency)
    }
}
