package com.artur282.fin.data

import com.artur282.fin.data.auth.ProfileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface SessionState {
    data object SignedIn : SessionState

    /** A device-only profile: no tokens, no server, Room is the source of truth. */
    data object Local : SessionState

    data class SignedOut(val expired: Boolean = false) : SessionState
}

/** The one server call the session needs; [com.artur282.fin.data.api.FinApiClient] implements it. */
interface SessionApi {
    suspend fun logout()
}

/**
 * Owns "is there a session?" and the two sign-out paths. Tokens stay inside
 * [ProfileStore]; this class never exposes them. [onSessionEnded] clears the
 * local ledger of a server profile so the next account starts from a fresh
 * bootstrap; a local profile keeps its ledger, because it is the user's data.
 */
class SessionRepository(
    private val profiles: ProfileStore,
    private val api: SessionApi,
    private val onSessionEnded: suspend () -> Unit = {},
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {

    private val _state = MutableStateFlow(
        when {
            profiles.hasSession() -> SessionState.SignedIn
            profiles.localProfile() != null -> SessionState.Local
            else -> SessionState.SignedOut()
        },
    )
    val state: StateFlow<SessionState> = _state.asStateFlow()

    fun onSignedIn() {
        _state.value = SessionState.SignedIn
    }

    /** "Use on this device" finished creating the profile and the seed. */
    fun onLocal() {
        _state.value = SessionState.Local
    }

    /** The refresh flow failed: drop the tokens and ask the user to sign in. */
    fun onExpired() {
        profiles.clear()
        _state.value = SessionState.SignedOut(expired = true)
        scope.launch { onSessionEnded() }
    }

    /**
     * Local sign-out: forgets the local profile and returns to the welcome.
     * The Room ledger stays, so "Use on this device" opens the same data again.
     */
    fun signOutLocal() {
        profiles.clearLocalProfile()
        _state.value = SessionState.SignedOut()
    }

    /** Revokes the device when possible, then clears local tokens and data. */
    fun signOut() {
        scope.launch {
            try {
                api.logout()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Clearing the local session is the real sign-out.
            }
            profiles.clear()
            _state.value = SessionState.SignedOut()
            onSessionEnded()
        }
    }
}
