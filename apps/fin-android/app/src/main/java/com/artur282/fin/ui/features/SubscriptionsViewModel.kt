package com.artur282.fin.ui.features

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.FeatureApi
import com.artur282.fin.data.api.SubscriptionCreateRequest
import com.artur282.fin.data.api.SubscriptionDetectionDto
import com.artur282.fin.data.api.SubscriptionDto
import com.artur282.fin.data.api.SubscriptionUpdateRequest
import com.artur282.fin.ui.describeFailure
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SubscriptionForm(
    val id: String? = null,
    val merchant: String = "",
    val amountRaw: String = "",
    val currency: String = "",
    val cadence: String = "monthly",
    val nextRenewal: String = "",
    val direction: String = "expense",
)

data class SubscriptionsUiState(
    val loading: Boolean = true,
    val items: List<SubscriptionDto> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
    val requestId: String? = null,
    val notice: String? = null,
    val form: SubscriptionForm? = null,
    val validationError: String? = null,
)

class SubscriptionsViewModel(
    private val api: FeatureApi,
    private val onExpired: () -> Unit = {},
    private val baseCurrency: () -> String = { "EUR" },
    private val today: () -> LocalDate = { LocalDate.now() },
) : ViewModel() {

    private val _state = MutableStateFlow(SubscriptionsUiState())
    val state: StateFlow<SubscriptionsUiState> = _state.asStateFlow()

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, requestId = null) }
            try {
                val items = api.subscriptions()
                _state.update { it.copy(loading = false, items = items) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(loading = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(loading = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    fun detect() = action("Detection complete") {
        val s: SubscriptionDetectionDto = api.detectSubscriptions()
        "Detected ${s.detected}, updated ${s.updated}, skipped ${s.skipped}"
    }

    fun openCreate() {
        val currency = baseCurrency().trim().uppercase(Locale.ROOT)
        _state.update {
            it.copy(
                form = SubscriptionForm(
                    currency = currency,
                    nextRenewal = today().toString(),
                ),
                validationError = null,
                notice = null,
                error = null,
            )
        }
    }

    fun openEdit(item: SubscriptionDto) = _state.update {
        it.copy(
            form = SubscriptionForm(
                id = item.id,
                merchant = item.merchant,
                amountRaw = item.amountMinor.toString(),
                currency = item.currency,
                cadence = item.cadence,
                nextRenewal = item.nextRenewal,
                direction = item.direction,
            ),
            validationError = null,
            notice = null,
            error = null,
        )
    }

    fun updateForm(transform: (SubscriptionForm) -> SubscriptionForm) = _state.update { state ->
        val form = state.form ?: return@update state
        state.copy(form = transform(form), validationError = null)
    }

    fun dismissForm() = _state.update { it.copy(form = null, validationError = null) }

    fun saveForm() {
        val current = _state.value
        val form = current.form ?: return
        val merchant = form.merchant.trim()
        val amount = form.amountRaw.trim().toLongOrNull()
        val currency = normalizeCurrency(form.currency)
        val validation = when {
            merchant.isEmpty() || merchant.length > 160 -> "Merchant must be 1 to 160 characters"
            amount == null || amount <= 0L -> "Amount must be greater than zero"
            !FEATURE_CURRENCY.matches(currency) -> FEATURE_CURRENCY_ERROR
            form.cadence !in SUBSCRIPTION_CADENCES -> "Cadence must be weekly, monthly, quarterly or yearly"
            form.direction !in SUBSCRIPTION_DIRECTIONS -> "Direction must be expense or income"
            form.nextRenewal.isBlank() ||
                runCatching { LocalDate.parse(form.nextRenewal.trim()) }.isFailure ->
                "Next renewal must be YYYY-MM-DD"
            else -> null
        }
        if (validation != null) {
            _state.update { it.copy(validationError = validation) }
            return
        }
        if (current.busy) return
        val renewal = form.nextRenewal.trim()
        viewModelScope.launch {
            _state.update {
                it.copy(busy = true, validationError = null, error = null, requestId = null)
            }
            try {
                if (form.id == null) {
                    api.createSubscription(
                        SubscriptionCreateRequest(
                            merchant = merchant,
                            amountMinor = amount!!,
                            currency = currency,
                            cadence = form.cadence,
                            nextRenewal = renewal,
                            status = "confirmed",
                            confidence = 100,
                            direction = form.direction,
                        ),
                    )
                } else {
                    api.updateSubscription(
                        form.id,
                        SubscriptionUpdateRequest(
                            merchant = merchant,
                            amountMinor = amount!!,
                            currency = currency,
                            cadence = form.cadence,
                            nextRenewal = renewal,
                            status = "confirmed",
                            confidence = 100,
                            direction = form.direction,
                        ),
                    )
                }
                _state.update {
                    it.copy(
                        busy = false,
                        form = null,
                        notice = if (form.id == null) "Subscription created" else "Subscription updated",
                    )
                }
                try {
                    val items = api.subscriptions()
                    _state.update { it.copy(items = items) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Keep the previous list if the refresh fails.
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(busy = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(busy = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    fun setStatus(id: String, status: String) = action(
        when (status) {
            "confirmed" -> "Subscription confirmed"
            "ignored" -> "Subscription ignored"
            "cancelled" -> "Subscription cancelled"
            else -> "Subscription updated"
        },
    ) {
        api.updateSubscriptionStatus(id, status)
        null
    }

    fun delete(id: String) = action("Subscription deleted") {
        api.deleteSubscription(id)
        null
    }

    private fun action(
        defaultNotice: String,
        block: suspend () -> String?,
    ) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, requestId = null) }
            try {
                val custom = block()
                _state.update { it.copy(busy = false, notice = custom ?: defaultNotice) }
                try {
                    val items = api.subscriptions()
                    _state.update { it.copy(items = items) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Action succeeded; keep the previous list.
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(busy = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(busy = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    fun clearNotice() = _state.update { it.copy(notice = null, error = null) }

    companion object {
        private val SUBSCRIPTION_CADENCES = setOf("weekly", "monthly", "quarterly", "yearly")
        private val SUBSCRIPTION_DIRECTIONS = setOf("expense", "income")

        fun factory(
            api: FeatureApi,
            baseCurrency: () -> String = { "EUR" },
            onExpired: () -> Unit = {},
        ): ViewModelProvider.Factory =
            viewModelFactory { initializer { SubscriptionsViewModel(api, onExpired, baseCurrency) } }
    }
}
