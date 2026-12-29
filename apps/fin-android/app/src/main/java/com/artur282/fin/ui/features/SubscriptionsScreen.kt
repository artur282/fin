package com.artur282.fin.ui.features

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import com.artur282.fin.ui.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.data.api.SubscriptionDto
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDialog
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalEmptyState
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalMicroButton
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.components.senalContentWidth
import com.artur282.fin.ui.minorUnitPreview
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.Signal

@Composable
fun SubscriptionsScreen(
    viewModel: SubscriptionsViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { viewModel.load() }

    Column(
        modifier = modifier
            .senalContentWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(
            title = "Subscriptions",
            subtitle = "Recurring charges and income",
            onRefresh = viewModel::load,
            refreshing = state.loading,
            onBack = onBack,
        )
        Spacer(Modifier.height(16.dp))
        state.error?.let { message ->
            SenalErrorCard(message = message, requestId = state.requestId, onRetry = viewModel::load)
            Spacer(Modifier.height(12.dp))
        }
        state.validationError?.let { message ->
            Text(text = message, style = MaterialTheme.typography.bodySmall, color = Signal)
            Spacer(Modifier.height(8.dp))
        }
        state.notice?.let { message ->
            FeatureMessage(message)
            Spacer(Modifier.height(8.dp))
        }
        SenalButton(
            text = "Add subscription",
            onClick = viewModel::openCreate,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        SenalButton(
            text = if (state.busy) "Detecting" else "Detect subscriptions",
            onClick = viewModel::detect,
            enabled = !state.busy,
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        SenalCard {
            SenalSectionTitle("Recurring items")
            Spacer(Modifier.height(4.dp))
            SenalDivider()
            if (state.items.isEmpty()) {
                SenalEmptyState(if (state.loading) "Loading subscriptions" else "No subscriptions yet")
            } else {
                state.items.forEachIndexed { index, item ->
                    if (index > 0) SenalDivider()
                    SubscriptionRow(
                        item = item,
                        busy = state.busy,
                        onEdit = { viewModel.openEdit(item) },
                        onConfirm = { viewModel.setStatus(item.id, "confirmed") },
                        onIgnore = { viewModel.setStatus(item.id, "ignored") },
                        onCancel = { viewModel.setStatus(item.id, "cancelled") },
                        onDelete = { viewModel.delete(item.id) },
                    )
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }

    state.form?.let { form ->
        SubscriptionFormDialog(
            form = form,
            busy = state.busy,
            validationError = state.validationError,
            onUpdate = viewModel::updateForm,
            onSave = viewModel::saveForm,
            onDismiss = viewModel::dismissForm,
        )
    }
}

@Composable
private fun SubscriptionRow(
    item: SubscriptionDto,
    busy: Boolean,
    onEdit: () -> Unit,
    onConfirm: () -> Unit,
    onIgnore: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = item.merchant,
                style = MaterialTheme.typography.titleMedium,
                color = Ink,
                modifier = Modifier.weight(1f),
            )
            SenalLabel(
                (if (item.direction == "income") "Income" else "Expense") + " · " + item.status.uppercase(),
                color = if (item.status == "confirmed") Positive else Muted,
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = Money.format(item.amountMinor, item.currency) + " · " + item.cadence +
                " · next " + item.nextRenewal,
            style = MaterialTheme.typography.bodyMedium,
            color = Ink,
        )
        Spacer(Modifier.height(2.dp))
        SenalLabel("Confidence " + item.confidence.toString() + "%", color = Muted)
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            SenalMicroButton(text = "Edit", onClick = onEdit, enabled = !busy)
            if (item.status != "confirmed") {
                SenalMicroButton(text = "Confirm", onClick = onConfirm, enabled = !busy)
            }
            if (item.status != "ignored") {
                SenalMicroButton(text = "Ignore", onClick = onIgnore, enabled = !busy)
            }
            if (item.status != "cancelled") {
                SenalMicroButton(text = "Cancel", onClick = onCancel, enabled = !busy)
            }
            SenalMicroButton(text = "Delete", onClick = onDelete, enabled = !busy)
        }
    }
}

@Composable
private fun SubscriptionFormDialog(
    form: SubscriptionForm,
    busy: Boolean,
    validationError: String?,
    onUpdate: ((SubscriptionForm) -> SubscriptionForm) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    SenalDialog(
        title = if (form.id == null) "New recurring item" else "Edit recurring item",
        onDismiss = onDismiss,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth()) {
                listOf("expense" to "Expense", "income" to "Income").forEach { (value, label) ->
                    SenalButton(
                        text = label,
                        onClick = { onUpdate { it.copy(direction = value) } },
                        enabled = !busy,
                        variant = if (form.direction == value) SenalButtonVariant.Primary else SenalButtonVariant.Secondary,
                        modifier = Modifier.weight(1f).padding(end = 4.dp),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = form.merchant,
                onValueChange = { value -> onUpdate { it.copy(merchant = value) } },
                label = "Merchant or source",
                placeholder = "Netflix",
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = form.amountRaw,
                onValueChange = { value -> onUpdate { it.copy(amountRaw = value) } },
                label = "Amount (minor units)",
                placeholder = "1200",
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
            minorUnitPreview(form.amountRaw, form.currency.trim().uppercase(), signed = false)?.let { preview ->
                Spacer(Modifier.height(4.dp))
                SenalLabel(preview, color = Muted)
            }
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = form.currency,
                onValueChange = { value -> onUpdate { it.copy(currency = value) } },
                label = "Currency (3-10 characters)",
                placeholder = "EUR",
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            SenalLabel("Cadence")
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth()) {
                listOf("weekly", "monthly", "quarterly", "yearly").forEach { option ->
                    SenalButton(
                        text = option.replaceFirstChar { it.uppercase() },
                        onClick = { onUpdate { it.copy(cadence = option) } },
                        enabled = !busy,
                        variant = if (form.cadence == option) SenalButtonVariant.Primary else SenalButtonVariant.Secondary,
                        modifier = Modifier.weight(1f).padding(end = 2.dp),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = form.nextRenewal,
                onValueChange = { value -> onUpdate { it.copy(nextRenewal = value) } },
                label = "Next renewal",
                placeholder = "2026-12-31",
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
            validationError?.let { message ->
                Spacer(Modifier.height(8.dp))
                Text(text = message, style = MaterialTheme.typography.bodySmall, color = Signal)
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth()) {
                SenalButton(
                    text = if (busy) "Saving" else "Save",
                    onClick = onSave,
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                )
                SenalButton(
                    text = "Cancel",
                    onClick = onDismiss,
                    enabled = !busy,
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
