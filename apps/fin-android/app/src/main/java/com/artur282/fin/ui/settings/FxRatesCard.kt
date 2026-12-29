package com.artur282.fin.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import com.artur282.fin.ui.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDialog
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalEmptyState
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalMicroButton
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.Signal
import com.artur282.fin.ui.theme.Warning
import com.artur282.fin.domain.FxMicros
import java.util.Locale

/**
 * S4: minimal FX rate management in Settings for local and server profiles.
 * The list mirrors Room; add/delete queue outbox mutations through the view model.
 */
@Composable
fun FxRatesCard(
    viewModel: FxRatesViewModel,
    modifier: Modifier = Modifier,
    showPending: Boolean = true,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    SenalCard(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SenalSectionTitle("FX rates")
            SenalLabel(
                if (state.loading) "Loading"
                else if (state.items.size == 1) "1 rate"
                else "${state.items.size} rates",
                color = Muted,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (state.baseCurrency.isNotEmpty()) {
                "Reports and budgets convert transactions in other currencies to " +
                    "${state.baseCurrency} using these rates."
            } else {
                "Reports and budgets convert transactions in other currencies using " +
                    "these rates."
            },
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        state.notice?.let { message ->
            Spacer(Modifier.height(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = Positive,
            )
        }
        state.error?.let { message ->
            Spacer(Modifier.height(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = Signal,
            )
        }
        Spacer(Modifier.height(10.dp))
        SenalDivider()
        if (state.items.isEmpty()) {
            SenalEmptyState(if (state.loading) "Loading FX rates" else "No FX rates yet")
        } else {
            state.items.forEachIndexed { index, item ->
                if (index > 0) SenalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "1 ${item.fromCurrency} = ${item.displayRate} ${item.toCurrency}",
                            style = MaterialTheme.typography.titleMedium,
                            color = Ink,
                        )
                        Spacer(Modifier.height(2.dp))
                        SenalLabel(item.rateDate, color = Muted)
                        when {
                            item.conflict -> {
                                Spacer(Modifier.height(4.dp))
                                SenalLabel("Conflict · resolve in sync first", color = Signal)
                            }
                            item.pending && showPending -> {
                                Spacer(Modifier.height(4.dp))
                                SenalLabel("Pending sync", color = Warning)
                            }
                        }
                    }
                    SenalMicroButton(
                        text = "Edit",
                        onClick = { viewModel.openEdit(item) },
                    )
                    Spacer(Modifier.width(8.dp))
                    SenalMicroButton(
                        text = "Delete",
                        onClick = { viewModel.requestDelete(item) },
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        SenalButton(
            text = "Add FX rate",
            onClick = viewModel::openCreate,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    state.form?.let { form ->
        FxRateFormDialog(
            form = form,
            onFromChange = viewModel::onFromChange,
            onToChange = viewModel::onToChange,
            onRateDateChange = viewModel::onRateDateChange,
            onRateChange = viewModel::onRateChange,
            onSave = viewModel::save,
            onDismiss = viewModel::dismissForm,
        )
    }

    state.deleteCandidate?.let { item ->
        SenalDialog(title = "Delete FX rate?", onDismiss = viewModel::dismissDelete) {
            Text(
                text = "Delete 1 ${item.fromCurrency} = ${item.displayRate} ${item.toCurrency} " +
                    "on ${item.rateDate}? The rate stops applying to local reports and budgets " +
                    "immediately.",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink,
            )
            Spacer(Modifier.height(16.dp))
            SenalButton(
                text = "Delete",
                onClick = viewModel::confirmDelete,
                variant = SenalButtonVariant.Danger,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Cancel",
                onClick = viewModel::dismissDelete,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun FxRateFormDialog(
    form: FxRateFormState,
    onFromChange: (String) -> Unit,
    onToChange: (String) -> Unit,
    onRateDateChange: (String) -> Unit,
    onRateChange: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    SenalDialog(
        title = if (form.id == null) "New FX rate" else "Edit FX rate",
        onDismiss = onDismiss,
    ) {
        SenalTextField(
            value = form.fromCurrency,
            onValueChange = onFromChange,
            label = "From currency",
            placeholder = "USD",
            enabled = !form.saving,
        )
        Spacer(Modifier.height(12.dp))
        SenalTextField(
            value = form.rate,
            onValueChange = onRateChange,
            label = "Rate",
            placeholder = "1.08",
            enabled = !form.saving,
            keyboardType = KeyboardType.Decimal,
        )
        Spacer(Modifier.height(6.dp))
        val fromCode = form.fromCurrency.trim().uppercase(Locale.ROOT)
        val toCode = form.toCurrency.trim().uppercase(Locale.ROOT)
        val preview = if (fromCode.isNotEmpty() && toCode.isNotEmpty()) {
            val rateText = try {
                FxMicros.formatRateMicros(FxMicros.parseRateMicros(form.rate))
            } catch (_: IllegalArgumentException) {
                "?"
            }
            "1 $fromCode = $rateText $toCode"
        } else {
            null
        }
        Text(
            text = preview ?: "Up to 6 decimal places.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(12.dp))
        SenalTextField(
            value = form.toCurrency,
            onValueChange = onToChange,
            label = "To currency",
            placeholder = "EUR",
            enabled = !form.saving,
        )
        Spacer(Modifier.height(12.dp))
        SenalTextField(
            value = form.rateDate,
            onValueChange = onRateDateChange,
            label = "Date",
            placeholder = "2026-05-01",
            enabled = !form.saving,
        )
        form.error?.let { message ->
            Spacer(Modifier.height(12.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = Signal,
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth()) {
            SenalButton(
                text = if (form.saving) "Saving" else "Save",
                onClick = onSave,
                enabled = !form.saving,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            SenalButton(
                text = "Cancel",
                onClick = onDismiss,
                enabled = !form.saving,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
