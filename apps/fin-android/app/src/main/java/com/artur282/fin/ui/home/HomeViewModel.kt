package com.artur282.fin.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.LedgerReader
import com.artur282.fin.data.SessionRepository
import com.artur282.fin.data.api.AccountBalanceDto
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.MonthlyReportDto
import com.artur282.fin.ui.describeFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeUiState(
    val loading: Boolean = false,
    val balances: List<AccountBalanceDto> = emptyList(),
    val report: MonthlyReportDto? = null,
    val error: String? = null,
    val requestId: String? = null,
)

/**
 * Home reads through a [LedgerReader]: the API in server mode, Room in local
 * mode. The screen never knows which one it got.
 */
class HomeViewModel(
    private val ledger: LedgerReader,
    private val session: SessionRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    private var loadJob: Job? = null

    /**
     * Called when Home enters composition, so a fresh session never reuses the
     * previous one's data. Concurrent calls are ignored.
     */
    fun load() {
        if (loadJob?.isActive == true) return
        loadJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, requestId = null) }
            try {
                val balances = ledger.accountBalances()
                _state.update { it.copy(balances = balances) }
                val report = ledger.monthlyReport()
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
        fun factory(ledger: LedgerReader, session: SessionRepository): ViewModelProvider.Factory =
            viewModelFactory {
                initializer { HomeViewModel(ledger, session) }
            }
    }
}