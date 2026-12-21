package com.artur282.fin.ui.welcome

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.SessionRepository
import com.artur282.fin.data.local.LocalProfileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class WelcomeUiState(
    val starting: Boolean = false,
    val error: String? = null,
)

/** S1: "Use on this device" creates the local profile and seeds an empty ledger. */
class WelcomeViewModel(
    private val profiles: LocalProfileRepository,
    private val session: SessionRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(WelcomeUiState())
    val state: StateFlow<WelcomeUiState> = _state.asStateFlow()

    fun useOnThisDevice() {
        if (_state.value.starting) return
        viewModelScope.launch {
            _state.update { it.copy(starting = true, error = null) }
            try {
                profiles.useOnThisDevice()
                _state.update { it.copy(starting = false) }
                session.onLocal()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        starting = false,
                        error = e.message ?: "Could not start the local profile",
                    )
                }
            }
        }
    }

    companion object {
        fun factory(
            profiles: LocalProfileRepository,
            session: SessionRepository,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { WelcomeViewModel(profiles, session) }
        }
    }
}