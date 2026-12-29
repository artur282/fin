package com.artur282.fin.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.FxRateInput
import com.artur282.fin.data.FxRatesRepository
import com.artur282.fin.data.db.FxRateEntity
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.OutboxMutationEntity
import com.artur282.fin.domain.FxMicros
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One FX rate row from the Room mirror with its outbox state. */
data class FxRateItem(
    val id: String,
    val fromCurrency: String,
    val toCurrency: String,
    val rateDate: String,
    val rateMicros: Long,
    val displayRate: String,
    val pending: Boolean,
    val conflict: Boolean,
)

data class FxRateFormState(
    val id: String? = null,
    val fromCurrency: String = "",
    val toCurrency: String = "",
    val rateDate: String = "",
    val rate: String = "",
    val saving: Boolean = false,
    val error: String? = null,
)

data class FxRatesUiState(
    val loading: Boolean = true,
    val baseCurrency: String = "",
    val items: List<FxRateItem> = emptyList(),
    val form: FxRateFormState? = null,
    val deleteCandidate: FxRateItem? = null,
    val notice: String? = null,
    val error: String? = null,
)

/**
 * S4: the Settings FX rates card. Reads the Room mirror and creates/deletes
 * through FxRatesRepository; [onWritten] lets server mode trigger a sync.
 */
class FxRatesViewModel(
    private val repository: FxRatesRepository,
    store: LocalStore,
    private val baseCurrency: () -> String = { "EUR" },
    private val today: () -> LocalDate = { LocalDate.now() },
    private val onWritten: () -> Unit = {},
) : ViewModel() {

    private data class Local(
        val form: FxRateFormState? = null,
        val deleteCandidate: FxRateItem? = null,
        val notice: String? = null,
        val error: String? = null,
    )

    private val local = MutableStateFlow(Local())

    val state: StateFlow<FxRatesUiState> = combine(
        store.observeFxRates(),
        store.observeFxRateOutbox(),
        local,
    ) { rates, outbox, shell ->
        val perEntity = outbox.groupBy { it.entityId }
        FxRatesUiState(
            loading = false,
            baseCurrency = baseCurrency().trim().uppercase(Locale.ROOT),
            items = rates.map { row -> row.toItem(perEntity[row.id].orEmpty()) },
            form = shell.form,
            deleteCandidate = shell.deleteCandidate,
            notice = shell.notice,
            error = shell.error,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FxRatesUiState())

    fun openCreate() {
        local.update {
            it.copy(
                form = FxRateFormState(
                    fromCurrency = baseCurrency().trim().uppercase(Locale.ROOT),
                    toCurrency = "",
                    rateDate = today().toString(),
                ),
                notice = null,
                error = null,
            )
        }
    }

    fun openEdit(item: FxRateItem) {
        local.update {
            it.copy(
                form = FxRateFormState(
                    id = item.id,
                    fromCurrency = item.fromCurrency,
                    toCurrency = item.toCurrency,
                    rateDate = item.rateDate,
                    rate = item.displayRate,
                ),
                notice = null,
                error = null,
                deleteCandidate = null,
            )
        }
    }

    fun dismissForm() {
        local.update { it.copy(form = null) }
    }

    fun onFromChange(value: String) = updateForm { it.copy(fromCurrency = value, error = null) }

    fun onToChange(value: String) = updateForm { it.copy(toCurrency = value, error = null) }

    fun onRateDateChange(value: String) =
        updateForm { it.copy(rateDate = value, error = null) }

    fun onRateChange(value: String) = updateForm { it.copy(rate = value, error = null) }

    fun save() {
        val form = local.value.form ?: return
        if (form.saving) return
        val micros = try {
            FxMicros.parseRateMicros(form.rate)
        } catch (e: IllegalArgumentException) {
            updateForm { it.copy(error = e.message) }
            return
        }
        val input = FxRateInput(
            fromCurrency = form.fromCurrency,
            toCurrency = form.toCurrency,
            rateDate = form.rateDate,
            rateMicros = micros,
        )
        val id = form.id
        updateForm { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            try {
                if (id == null) repository.create(input) else repository.update(id, input)
                local.update {
                    it.copy(
                        form = null,
                        notice = if (id == null) "FX rate saved" else "FX rate updated",
                        error = null,
                    )
                }
                onWritten()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateForm {
                    it.copy(
                        saving = false,
                        error = e.message ?: "Could not save the FX rate",
                    )
                }
            }
        }
    }

    fun requestDelete(item: FxRateItem) {
        local.update { it.copy(deleteCandidate = item) }
    }

    fun dismissDelete() {
        local.update { it.copy(deleteCandidate = null) }
    }

    fun confirmDelete() {
        val candidate = local.value.deleteCandidate ?: return
        viewModelScope.launch {
            try {
                repository.delete(candidate.id)
                local.update {
                    it.copy(
                        deleteCandidate = null,
                        notice = "FX rate deleted",
                        error = null,
                    )
                }
                onWritten()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                local.update {
                    it.copy(
                        deleteCandidate = null,
                        error = e.message ?: "Could not delete the FX rate",
                    )
                }
            }
        }
    }

    fun clearNotice() {
        local.update { it.copy(notice = null, error = null) }
    }

    private fun updateForm(block: (FxRateFormState) -> FxRateFormState) {
        local.update { shell -> shell.form?.let { shell.copy(form = block(it)) } ?: shell }
    }

    companion object {
        fun factory(
            repository: FxRatesRepository,
            store: LocalStore,
            baseCurrency: () -> String = { "EUR" },
            today: () -> LocalDate = { LocalDate.now() },
            onWritten: () -> Unit = {},
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                FxRatesViewModel(repository, store, baseCurrency, today, onWritten)
            }
        }
    }
}

private fun FxRateEntity.toItem(mutations: List<OutboxMutationEntity>) = FxRateItem(
    id = id,
    fromCurrency = fromCurrency,
    toCurrency = toCurrency,
    rateDate = rateDate,
    rateMicros = rateMicros,
    displayRate = FxMicros.formatRateMicros(rateMicros),
    pending = mutations.any { it.state == OutboxMutationEntity.STATE_PENDING },
    conflict = mutations.any { it.state == OutboxMutationEntity.STATE_CONFLICT },
)
