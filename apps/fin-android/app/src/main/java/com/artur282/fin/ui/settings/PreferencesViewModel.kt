package com.artur282.fin.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.FeatureApi
import com.artur282.fin.data.auth.ProfileStore
import com.artur282.fin.ui.describeFailure
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PreferencesUiState(
    val language: String = "en",
    val currency: String = "EUR",
    val saving: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

/** Server-profile preferences saved through PATCH /v1/me. */
class PreferencesViewModel(
    private val api: FeatureApi,
    private val profiles: ProfileStore,
) : ViewModel() {

    private val _state = MutableStateFlow(
        PreferencesUiState(
            language = normalizeLanguage(profiles.preferredLanguage()),
            currency = profiles.baseCurrency(),
        ),
    )
    val state: StateFlow<PreferencesUiState> = _state.asStateFlow()

    fun onLanguageChange(value: String) = _state.update {
        it.copy(language = normalizeLanguage(value), error = null, notice = null)
    }

    fun onCurrencyChange(value: String) = _state.update {
        it.copy(currency = value.uppercase(Locale.ROOT), error = null, notice = null)
    }

    fun save() {
        val current = _state.value
        val code = current.currency.trim().uppercase(Locale.ROOT)
        if (!Regex("[A-Z0-9]{3,10}").matches(code)) {
            _state.update {
                it.copy(error = "Currency must be a 3-10 character uppercase code.", notice = null)
            }
            return
        }
        if (current.saving) return
        viewModelScope.launch {
            _state.update { it.copy(saving = true, error = null, notice = null) }
            try {
                val updated = api.updateMe(
                    preferredLanguage = current.language,
                    baseCurrency = code,
                )
                profiles.savePreferences(
                    preferredLanguage = updated.preferredLanguage,
                    baseCurrency = updated.baseCurrency,
                )
                _state.update {
                    it.copy(
                        saving = false,
                        language = updated.preferredLanguage,
                        currency = updated.baseCurrency,
                        notice = "Preferences saved",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _state.update { it.copy(saving = false, error = e.message, notice = null) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(saving = false, error = failure.message, notice = null) }
            }
        }
    }

    companion object {
        fun factory(api: FeatureApi, profiles: ProfileStore): ViewModelProvider.Factory =
            viewModelFactory { initializer { PreferencesViewModel(api, profiles) } }

        private fun normalizeLanguage(raw: String): String =
            if (raw.trim().lowercase(Locale.ROOT) == "es") "es" else "en"
    }
}
