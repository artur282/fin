package com.artur282.fin.ui.welcome

import com.artur282.fin.data.SessionApi
import com.artur282.fin.data.SessionRepository
import com.artur282.fin.data.SessionState
import com.artur282.fin.data.local.LedgerSeeder
import com.artur282.fin.data.local.LocalProfileRepository
import com.artur282.fin.testing.FakeProfileStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WelcomeViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        kotlinx.coroutines.Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    @Test
    fun useOnThisDeviceResetsStartingAndWorksAgainAfterALocalSignOut() = runTest(dispatcher) {
        val store = FakeProfileStore()
        val profiles = LocalProfileRepository(
            profiles = store,
            seed = LedgerSeeder { true },
            newProfileId = { "profile-1" },
        )
        val session = SessionRepository(store, NoopSessionApi(), scope = this)
        val viewModel = WelcomeViewModel(profiles, session)

        viewModel.useOnThisDevice()
        advanceUntilIdle()

        assertFalse(viewModel.state.value.starting)
        assertEquals(SessionState.Local, session.state.value)
        assertNotNull(store.localProfile())

        // The same activity-scoped ViewModel is reused after signing out; the
        // buttons must still be usable instead of sticking on "Starting".
        session.signOutLocal()
        viewModel.useOnThisDevice()
        advanceUntilIdle()

        assertFalse(viewModel.state.value.starting)
        assertEquals(SessionState.Local, session.state.value)
    }

    private class NoopSessionApi : SessionApi {
        override suspend fun logout() = Unit
    }
}
