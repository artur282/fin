package com.artur282.fin.ui.reports

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.LedgerReader
import com.artur282.fin.data.SessionRepository
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.MonthlyReportDto
import com.artur282.fin.ui.describeFailure
import java.time.YearMonth
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ReportsUiState(
    val loading: Boolean = false,
    val report: MonthlyReportDto? = null,
    val error: String? = null,
    val requestId: String? = null,
    /** Local input error shown under the field; never a network failure. */
    val validationError: String? = null,
    /** Draft currency input; blank means the profile base currency. */
    val currencyInput: String = "",
)

/** Reports reads through a [LedgerReader]: the API in server mode, Room in local mode. */
class ReportsViewModel(
    private val ledger: LedgerReader,
    private val session: SessionRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(ReportsUiState())
    val state: StateFlow<ReportsUiState> = _state.asStateFlow()

    private var loadJob: Job? = null
    private var requestedCurrency: String? = null
    private var requestedMonth: String? = null

    fun load() {
        requestLoad(force = false)
    }

    fun onCurrencyChange(value: String) {
        _state.update {
            it.copy(
                currencyInput = value,
                error = null,
                requestId = null,
                validationError = null,
            )
        }
    }

    /** Applies the draft currency: blank is base, otherwise a 3-letter code. */
    fun applyCurrency() {
        val raw = _state.value.currencyInput.trim()
        val currency = if (raw.isEmpty()) null else raw.uppercase(Locale.ROOT)
        if (currency != null && !CURRENCY.matches(currency)) {
            _state.update {
                it.copy(error = null, requestId = null, validationError = INVALID_CURRENCY)
            }
            return
        }
        requestedCurrency = currency
        if (currency != null) {
            _state.update {
                it.copy(currencyInput = currency, error = null, requestId = null)
            }
        }
        requestLoad(force = true)
    }

    /** Moves the report to the previous or next month, keeping currency. */
    fun previousMonth() = shiftMonth(-1)

    fun nextMonth() = shiftMonth(1)

    private fun shiftMonth(delta: Long) {
        val current = _state.value.report?.month ?: YearMonth.now().toString()
        val parsed = runCatching { YearMonth.parse(current) }.getOrNull() ?: return
        requestedMonth = parsed.plusMonths(delta).toString()
        requestLoad(force = true)
    }

    private fun requestLoad(force: Boolean) {
        if (!force && loadJob?.isActive == true) return
        if (force) loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update {
                it.copy(loading = true, error = null, requestId = null, validationError = null)
            }
            try {
                val report = ledger.monthlyReport(
                    month = requestedMonth,
                    currency = requestedCurrency,
                )
                _state.update {
                    it.copy(loading = false, report = report, error = null, requestId = null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isUnauthorized) {
                    session.onExpired()
                    return@launch
                }
                _state.update { it.copy(loading = false, error = e.message, requestId = e.requestId) }
            } catch (e: Exception) {
                val failure = describeFailure(e)
                _state.update {
                    it.copy(loading = false, error = failure.message, requestId = failure.requestId)
                }
            }
        }
    }

    companion object {
        const val INVALID_CURRENCY = "Currency must be a three-letter ISO-4217 code"
        private val CURRENCY = Regex("[A-Z]{3}")

        fun factory(ledger: LedgerReader, session: SessionRepository): ViewModelProvider.Factory =
            viewModelFactory {
                initializer { ReportsViewModel(ledger, session) }
            }
    }
}
