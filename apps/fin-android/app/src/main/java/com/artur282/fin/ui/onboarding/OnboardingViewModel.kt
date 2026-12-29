package com.artur282.fin.ui.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.api.AccountCreateRequest
import com.artur282.fin.data.api.AccountDto
import com.artur282.fin.data.api.AIProviderCreateRequest
import com.artur282.fin.data.api.AIProviderDto
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.FeatureApi
import com.artur282.fin.data.auth.ProfileStore
import com.artur282.fin.data.local.LocalProfileRepository
import com.artur282.fin.ui.describeFailure
import java.math.BigDecimal
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class OnboardingStep { WELCOME, CURRENCY, AI, ACCOUNT, DONE }

val ONBOARDING_PROVIDERS = listOf(
    "opencode", "openai", "anthropic", "gemini", "openrouter", "groq",
    "deepseek", "mistral", "together", "mock",
)

fun defaultModelFor(provider: String): String = when (provider) {
    "opencode" -> "deepseek-v4.1-flash"
    "openai" -> "gpt-4o-mini"
    "anthropic" -> "claude-3-5-haiku-latest"
    "gemini" -> "gemini-2.5-flash"
    "mock" -> "mock-1"
    else -> ""
}

data class OnboardingUiState(
    val step: OnboardingStep = OnboardingStep.WELCOME,
    val local: Boolean = false,
    val language: String = "en",
    val defaultCurrency: String = "EUR",
    val provider: String = "opencode",
    val model: String = "deepseek-v4.1-flash",
    val apiKey: String = "",
    val baseUrl: String = "",
    val existingProviders: List<AIProviderDto> = emptyList(),
    val existingAccounts: List<AccountDto> = emptyList(),
    val aiConfigured: Boolean = false,
    val aiSkipped: Boolean = false,
    val accountName: String = "",
    val accountType: String = "checking",
    val accountCurrency: String = "",
    val accountOpening: String = "0",
    val accountCreated: String? = null,
    val accountSkipped: Boolean = false,
    val loading: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    val requestId: String? = null,
    val finished: Boolean = false,
)

/**
 * First-run tour matching the web /onboarding flow: language, default
 * currency, AI provider/API key and first account. Server profiles persist
 * through PATCH /v1/me; local profiles persist in the profile store and keep
 * AI provider metadata in Room with the key in Android Keystore-backed storage.
 */
class OnboardingViewModel(
    private val api: FeatureApi?,
    private val profiles: ProfileStore,
    private val localProfiles: LocalProfileRepository?,
    private val local: Boolean,
    private val onComplete: () -> Unit = {},
) : ViewModel() {

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<OnboardingUiState> = _state.asStateFlow()

    init {
        loadExisting()
    }

    private fun initialState(): OnboardingUiState {
        val localProfile = if (local) localProfiles?.let { runCatching { profiles.localProfile() }.getOrNull() } else null
        val language = localProfile?.preferredLanguage ?: profiles.preferredLanguage()
        val currency = localProfile?.baseCurrency ?: profiles.baseCurrency()
        return OnboardingUiState(
            local = local,
            language = normalizeLanguage(language),
            defaultCurrency = normalizeCurrency(currency) ?: "EUR",
            accountCurrency = normalizeCurrency(currency) ?: "EUR",
        )
    }

    private fun loadExisting() {
        val client = api ?: return
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, requestId = null) }
            try {
                val (providers, accounts) = coroutineScope {
                    val p = async { client.aiProviders() }
                    val a = async { client.accounts() }
                    p.await() to a.await()
                }
                _state.update {
                    it.copy(
                        loading = false,
                        existingProviders = providers,
                        existingAccounts = accounts,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _state.update { it.copy(loading = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(loading = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    fun onLanguageChange(value: String) = _state.update {
        it.copy(language = normalizeLanguage(value), error = null, requestId = null)
    }

    fun onDefaultCurrencyChange(value: String) = _state.update {
        val previousCurrency = it.defaultCurrency
        val next = value.uppercase(Locale.ROOT)
        it.copy(
            defaultCurrency = next,
            accountCurrency = if (it.accountCurrency.isBlank() || it.accountCurrency == previousCurrency) next else it.accountCurrency,
            error = null,
            requestId = null,
        )
    }

    fun onProviderChange(value: String) = _state.update {
        val provider = value.trim().lowercase(Locale.ROOT)
        it.copy(
            provider = provider,
            model = if (provider == "opencode") "deepseek-v4.1-flash" else defaultModelFor(provider),
            apiKey = "",
            baseUrl = "",
            error = null,
            requestId = null,
        )
    }

    fun onModelChange(value: String) = _state.update { it.copy(model = value, error = null, requestId = null) }

    fun onApiKeyChange(value: String) = _state.update { it.copy(apiKey = value, error = null, requestId = null) }

    fun onBaseUrlChange(value: String) = _state.update { it.copy(baseUrl = value, error = null, requestId = null) }

    fun onAccountNameChange(value: String) = _state.update { it.copy(accountName = value, error = null, requestId = null) }

    fun onAccountTypeChange(value: String) = _state.update { it.copy(accountType = value, error = null, requestId = null) }

    fun onAccountCurrencyChange(value: String) = _state.update {
        it.copy(accountCurrency = value.uppercase(Locale.ROOT), error = null, requestId = null)
    }

    fun onAccountOpeningChange(value: String) = _state.update {
        it.copy(accountOpening = value, error = null, requestId = null)
    }

    fun continueFromWelcome() = _state.update {
        it.copy(step = OnboardingStep.CURRENCY, error = null, requestId = null)
    }

    fun back() = _state.update {
        val previous = when (it.step) {
            OnboardingStep.CURRENCY -> OnboardingStep.WELCOME
            OnboardingStep.AI -> OnboardingStep.CURRENCY
            OnboardingStep.ACCOUNT -> OnboardingStep.AI
            else -> it.step
        }
        it.copy(step = previous, error = null, requestId = null)
    }

    fun saveCurrency() {
        val current = _state.value
        val code = normalizeCurrency(current.defaultCurrency)
        if (code == null) {
            _state.update { it.copy(error = "Currency must be a 3-10 character uppercase code.") }
            return
        }
        if (current.busy) return
        if (local) {
            viewModelScope.launch {
                _state.update { it.copy(busy = true, error = null, requestId = null) }
                try {
                    localProfiles?.changeLanguage(current.language)
                    localProfiles?.changeBaseCurrency(code)
                    localProfiles?.syncStarterCurrency(code)
                    _state.update {
                        it.copy(
                            defaultCurrency = code,
                            accountCurrency = if (it.accountCurrency.isBlank()) code else it.accountCurrency,
                            step = OnboardingStep.AI,
                            busy = false,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.update {
                        it.copy(
                            busy = false,
                            error = e.message ?: "Could not save the default currency.",
                        )
                    }
                }
            }
            return
        }
        val client = api ?: return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, requestId = null) }
            try {
                val updated = client.updateMe(
                    preferredLanguage = current.language,
                    baseCurrency = code,
                )
                profiles.savePreferences(
                    preferredLanguage = updated.preferredLanguage,
                    baseCurrency = updated.baseCurrency,
                )
                _state.update {
                    it.copy(
                        busy = false,
                        defaultCurrency = updated.baseCurrency,
                        accountCurrency = if (it.accountCurrency.isBlank()) updated.baseCurrency else it.accountCurrency,
                        step = OnboardingStep.AI,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _state.update { it.copy(busy = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(busy = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    fun continueFromAi() {
        val current = _state.value
        if (current.existingProviders.isNotEmpty()) {
            _state.update { it.copy(aiConfigured = true, step = OnboardingStep.ACCOUNT, error = null) }
            return
        }
        val client = api
        if (client == null) {
            if (current.local) {
                _state.update { it.copy(step = OnboardingStep.ACCOUNT, error = null) }
            }
            return
        }
        val model = current.model.trim()
        val provider = current.provider.trim().lowercase(Locale.ROOT)
        val baseUrl = current.baseUrl.trim()
        val keyRequired = provider != "mock"
        val validation = when {
            provider.isEmpty() -> "Choose a provider."
            model.isEmpty() -> "Model is required."
            keyRequired && current.apiKey.trim().isEmpty() -> "API key is required for this provider."
            baseUrl.isNotEmpty() && !baseUrl.startsWith("http://") && !baseUrl.startsWith("https://") ->
                "Base URL must start with http:// or https://."
            else -> null
        }
        if (validation != null) {
            _state.update { it.copy(error = validation) }
            return
        }
        if (current.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, requestId = null) }
            try {
                client.createAiProvider(
                    AIProviderCreateRequest(
                        provider = provider,
                        model = model,
                        apiKey = current.apiKey.trim().takeIf { it.isNotEmpty() },
                        baseUrl = baseUrl.takeIf { it.isNotEmpty() },
                        enabled = true,
                    ),
                )
                _state.update {
                    it.copy(
                        busy = false,
                        apiKey = "",
                        aiConfigured = true,
                        step = OnboardingStep.ACCOUNT,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _state.update { it.copy(busy = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(busy = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    fun skipAi() = _state.update {
        it.copy(aiSkipped = true, step = OnboardingStep.ACCOUNT, error = null, requestId = null)
    }

    fun continueFromAccount() {
        val current = _state.value
        if (current.local) {
            _state.update { it.copy(accountSkipped = true, step = OnboardingStep.DONE, error = null) }
            return
        }
        if (current.existingAccounts.isNotEmpty()) {
            _state.update { it.copy(accountSkipped = true, step = OnboardingStep.DONE, error = null) }
            return
        }
        val name = current.accountName.trim()
        val currency = normalizeCurrency(current.accountCurrency)
        val opening = parseOpeningMinor(current.accountOpening)
        val validation = when {
            name.isEmpty() -> "Enter an account name."
            currency == null -> "Currency must be a 3-10 character uppercase code."
            opening == null -> "Opening balance must be a valid amount."
            else -> null
        }
        if (validation != null) {
            _state.update { it.copy(error = validation) }
            return
        }
        if (current.busy) return
        val client = api ?: return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, requestId = null) }
            try {
                val created = client.createAccount(
                    AccountCreateRequest(
                        name = name,
                        type = current.accountType,
                        currency = currency!!,
                        openingBalanceMinor = opening!!,
                    ),
                )
                _state.update {
                    it.copy(
                        busy = false,
                        accountCreated = created.name,
                        step = OnboardingStep.DONE,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _state.update { it.copy(busy = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(busy = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    fun skipAccount() = _state.update {
        it.copy(accountSkipped = true, step = OnboardingStep.DONE, error = null, requestId = null)
    }

    fun finish() = complete(includeCurrency = true)

    /** "Skip tour" on the first step completes onboarding without saving edits. */
    fun skipTour() = complete(includeCurrency = false)

    private fun complete(includeCurrency: Boolean) {
        val current = _state.value
        if (current.busy || current.finished) return
        if (current.local) {
            runCatching {
                localProfiles?.completeOnboarding(
                    language = current.language,
                    baseCurrency = if (includeCurrency) current.defaultCurrency else null,
                )
            }.onFailure { failure ->
                _state.update { it.copy(error = failure.message) }
                return
            }
            _state.update { it.copy(finished = true) }
            onComplete()
            return
        }
        val client = api ?: return
        val currency = normalizeCurrency(current.defaultCurrency)
        if (includeCurrency && currency == null) {
            _state.update { it.copy(error = "Currency must be a 3-10 character uppercase code.") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, requestId = null) }
            try {
                val updated = client.updateMe(
                    preferredLanguage = current.language,
                    baseCurrency = if (includeCurrency) currency else null,
                    onboardingCompleted = true,
                )
                profiles.savePreferences(
                    preferredLanguage = updated.preferredLanguage,
                    baseCurrency = updated.baseCurrency,
                    onboardingCompleted = updated.onboardingCompleted,
                )
                _state.update { it.copy(busy = false, finished = true) }
                onComplete()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _state.update { it.copy(busy = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(busy = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    companion object {
        fun factory(
            api: FeatureApi?,
            profiles: ProfileStore,
            localProfiles: LocalProfileRepository?,
            local: Boolean,
            onComplete: () -> Unit = {},
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { OnboardingViewModel(api, profiles, localProfiles, local, onComplete) }
        }

        private fun normalizeCurrency(raw: String): String? {
            val value = raw.trim().uppercase(Locale.ROOT)
            return value.takeIf { Regex("[A-Z0-9]{3,10}").matches(it) }
        }

        private fun normalizeLanguage(raw: String): String =
            if (raw.trim().lowercase(Locale.ROOT) == "es") "es" else "en"

        private fun parseOpeningMinor(raw: String): Long? {
            val text = raw.trim()
            if (text.isEmpty()) return 0L
            return try {
                BigDecimal(text).movePointRight(2).toBigIntegerExact().longValueExact()
            } catch (_: Exception) {
                null
            }
        }
    }
}
