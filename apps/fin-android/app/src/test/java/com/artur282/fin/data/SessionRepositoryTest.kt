package com.artur282.fin.data

import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.testing.FakeProfileStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionRepositoryTest {

    @Test
    fun aLocalProfileIsItsOwnSessionStateWithoutTokens() = runTest {
        val store = FakeProfileStore(local = LocalProfile("profile-1", "EUR"))

        val repo = SessionRepository(store, FakeSessionApi(), scope = scope())

        assertEquals(SessionState.Local, repo.state.value)
        assertTrue(store.savedLogins.isEmpty())
    }

    @Test
    fun aServerSessionWinsOverALocalProfile() = runTest {
        val store = FakeProfileStore(session = true, local = LocalProfile("profile-1", "EUR"))

        val repo = SessionRepository(store, FakeSessionApi(), scope = scope())

        assertEquals(SessionState.SignedIn, repo.state.value)
    }

    @Test
    fun noSessionAndNoProfileIsSignedOut() = runTest {
        val repo = SessionRepository(FakeProfileStore(), FakeSessionApi(), scope = scope())

        assertEquals(SessionState.SignedOut(), repo.state.value)
    }

    @Test
    fun choosingTheDeviceCreatesALocalState() = runTest {
        val store = FakeProfileStore()
        val repo = SessionRepository(store, FakeSessionApi(), scope = scope())

        repo.onLocal()

        assertEquals(SessionState.Local, repo.state.value)
    }

    @Test
    fun localSignOutClearsTheProfileAndKeepsTheLedger() = runTest {
        val store = FakeProfileStore(local = LocalProfile("profile-1", "EUR"))
        val api = FakeSessionApi()
        var ledgerCleared = 0
        val repo = SessionRepository(
            store,
            api,
            onSessionEnded = { ledgerCleared += 1 },
            scope = scope(),
        )

        repo.signOutLocal()
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut(), repo.state.value)
        assertEquals(null, store.localProfile())
        // The local ledger is the user's data: a local sign-out never wipes Room.
        assertEquals(0, ledgerCleared)
        assertEquals(0, store.clearCalls)
        assertEquals(0, api.logoutCalls)
    }

    @Test
    fun serverSignOutStillRevokesAndClearsTheLedger() = runTest {
        val store = FakeProfileStore(session = true)
        val api = FakeSessionApi()
        var ledgerCleared = 0
        val repo = SessionRepository(
            store,
            api,
            onSessionEnded = { ledgerCleared += 1 },
            scope = scope(),
        )

        repo.signOut()
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut(), repo.state.value)
        assertEquals(1, api.logoutCalls)
        assertEquals(1, store.clearCalls)
        assertEquals(1, ledgerCleared)
    }

    @Test
    fun serverSignOutClearsTheLedgerEvenWhenTheRevokeFails() = runTest {
        val store = FakeProfileStore(session = true)
        val api = FakeSessionApi(failure = IllegalStateException("offline"))
        var ledgerCleared = 0
        val repo = SessionRepository(
            store,
            api,
            onSessionEnded = { ledgerCleared += 1 },
            scope = scope(),
        )

        repo.signOut()
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut(), repo.state.value)
        assertEquals(1, store.clearCalls)
        assertEquals(1, ledgerCleared)
    }

    @Test
    fun anExpiredSessionEndsTheSessionWithoutBreakingTheProfile() = runTest {
        val store = FakeProfileStore(session = true)
        var ledgerCleared = 0
        val repo = SessionRepository(
            store,
            FakeSessionApi(),
            onSessionEnded = { ledgerCleared += 1 },
            scope = scope(),
        )

        repo.onExpired()
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut(expired = true), repo.state.value)
        assertEquals(1, store.clearCalls)
        assertEquals(1, ledgerCleared)
    }

    private fun TestScope.scope(): CoroutineScope =
        CoroutineScope(StandardTestDispatcher(testScheduler))

    private class FakeSessionApi(var failure: Exception? = null) : SessionApi {
        var logoutCalls = 0

        override suspend fun logout() {
            logoutCalls += 1
            failure?.let { throw it }
        }
    }
}
