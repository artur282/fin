package com.artur282.fin.ui.features

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.api.AIOCRDto
import com.artur282.fin.data.api.AIOCRRequest
import com.artur282.fin.data.api.AccountDto
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.FeatureApi
import com.artur282.fin.data.api.TransactionCreateRequest
import com.artur282.fin.ui.describeFailure
import java.time.LocalDate
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ReceiptsUiState(
    val loadingAccounts: Boolean = true,
    val accounts: List<AccountDto> = emptyList(),
    val accountId: String? = null,
    val analyzing: Boolean = false,
    val creating: Boolean = false,
    val result: AIOCRDto? = null,
    val direction: String = "expense",
    val created: Boolean = false,
    val error: String? = null,
    val requestId: String? = null,
    val notice: String? = null,
    val validationError: String? = null,
)

class ReceiptsViewModel(
    private val api: FeatureApi,
    private val onExpired: () -> Unit = {},
) : ViewModel() {

    private val _state = MutableStateFlow(ReceiptsUiState())
    val state: StateFlow<ReceiptsUiState> = _state.asStateFlow()

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loadingAccounts = true, error = null, requestId = null) }
            try {
                val accounts = api.accounts().filter { it.archivedAt == null }
                _state.update { current ->
                    val selected = current.accountId?.takeIf { id -> accounts.any { it.id == id } }
                        ?: accounts.firstOrNull()?.id
                    current.copy(loadingAccounts = false, accounts = accounts, accountId = selected)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(loadingAccounts = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(loadingAccounts = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    fun selectAccount(id: String) = _state.update { it.copy(accountId = id, validationError = null) }

    fun setDirection(value: String) = _state.update {
        it.copy(direction = if (value == "income") "income" else "expense", validationError = null)
    }

    fun analyze(imageBase64: String) {
        if (_state.value.analyzing) return
        viewModelScope.launch {
            _state.update {
                it.copy(
                    analyzing = true,
                    result = null,
                    created = false,
                    error = null,
                    requestId = null,
                    notice = null,
                    validationError = null,
                )
            }
            try {
                val receipt = api.aiOcr(AIOCRRequest(imageBase64))
                _state.update {
                    it.copy(
                        analyzing = false,
                        result = receipt,
                        direction = if (receipt.direction == "income") "income" else "expense",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(analyzing = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(analyzing = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    fun createTransaction() {
        val current = _state.value
        val receipt = current.result ?: return
        val accountId = current.accountId
        val validation = when {
            accountId == null || current.accounts.none { it.id == accountId } -> "Select an account"
            receipt.date.isBlank() || runCatching { LocalDate.parse(receipt.date) }.isFailure ->
                "Receipt date must be YYYY-MM-DD"
            !FEATURE_CURRENCY.matches(normalizeCurrency(receipt.currency)) -> FEATURE_CURRENCY_ERROR
            receipt.amountMinor == 0L -> "Receipt amount must not be zero"
            else -> null
        }
        if (validation != null) {
            _state.update { it.copy(validationError = validation) }
            return
        }
        if (current.creating) return
        viewModelScope.launch {
            _state.update {
                it.copy(creating = true, validationError = null, error = null, requestId = null)
            }
            try {
                val signedAmount = if (current.direction == "income") {
                    abs(receipt.amountMinor)
                } else {
                    -abs(receipt.amountMinor)
                }
                api.createTransaction(
                    TransactionCreateRequest(
                        accountId = accountId!!,
                        date = receipt.date.trim(),
                        amountMinor = signedAmount,
                        currency = normalizeCurrency(receipt.currency),
                        counterparty = receipt.merchant.trim().takeIf { it.isNotEmpty() },
                        description = "Receipt",
                        categoryId = receipt.suggestedCategoryId,
                        source = "android",
                    ),
                )
                _state.update { it.copy(creating = false, created = true, notice = "Transaction created") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    onExpired()
                    return@launch
                }
                _state.update { it.copy(creating = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update { it.copy(creating = false, error = failure.message, requestId = failure.requestId) }
            }
        }
    }

    companion object {
        fun factory(api: FeatureApi, onExpired: () -> Unit = {}): ViewModelProvider.Factory =
            viewModelFactory { initializer { ReceiptsViewModel(api, onExpired) } }
    }
}
