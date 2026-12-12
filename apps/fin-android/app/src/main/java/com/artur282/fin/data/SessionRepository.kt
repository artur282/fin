package com.artur282.fin.data

import com.artur282.fin.data.api.FinApiClient
import com.artur282.fin.data.auth.TokenStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface SessionState {
    data object SignedIn : SessionState

    data class SignedOut(val expired: Boolean = false) : SessionState
}

/**
 * Owns "is there a session?" and the sign-out path. Tokens stay inside
 * [TokenStore]; this class never exposes them.
 */
class SessionRepository(
    private val tokenStore: TokenStore,
    private val api: FinApiClient,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<SessionState>(
        if (tokenStore.hasSession()) SessionState.SignedIn else SessionState.SignedOut(),
    )
    val state: StateFlow<SessionState> = _state.asStateFlow()

    fun onSignedIn() {
        _state.value = SessionState.SignedIn
    }

    /** The refresh flow failed: drop the tokens and ask the user to sign in. */
    fun onExpired() {
        tokenStore.clear()
        _state.value = SessionState.SignedOut(expired = true)
    }

    /** Revokes the device when possible, then clears local tokens. */
    fun signOut() {
        scope.launch {
            try {
                api.logout()
            } finally {
                tokenStore.clear()
                _state.value = SessionState.SignedOut()
            }
        }
    }
}
