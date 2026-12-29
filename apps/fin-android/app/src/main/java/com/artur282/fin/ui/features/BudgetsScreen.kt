package com.artur282.fin.ui.features

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.data.api.BudgetDto
import com.artur282.fin.data.api.BudgetStatusDto
import com.artur282.fin.data.api.BudgetSuggestionDto
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDialog
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalEmptyState
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalLoading
import com.artur282.fin.ui.components.SenalMicroButton
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.components.senalContentWidth
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.minorUnitPreview
import com.artur282.fin.ui.theme.Gray
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.SenalNumber
import com.artur282.fin.ui.theme.SignalDark
import com.artur282.fin.ui.theme.WarningInk
import java.util.Locale

@Composable
fun BudgetsScreen(viewModel: BudgetsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showForm by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<BudgetDto?>(null) }

    LaunchedEffect(Unit) { viewModel.load() }
    LaunchedEffect(state.notice) {
        if (state.notice != null) {
            showForm = false
            editing = null
        }
    }

    Column(
        modifier = modifier
            .senalContentWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(
            title = "Budgets",
            subtitle = "Limits and suggestions",
            onRefresh = viewModel::load,
            refreshing = state.loading,
            onBack = onBack,
        )
        Spacer(Modifier.height(16.dp))

        state.error?.let { message ->
            SenalErrorCard(message = message, requestId = state.requestId, onRetry = viewModel::load)
            Spacer(Modifier.height(12.dp))
        }
        state.notice?.let { message ->
            FeatureMessage(message)
            Spacer(Modifier.height(8.dp))
        }

        SenalButton(
            text = "New budget",
            onClick = {
                editing = null
                viewModel.clearValidationError()
                showForm = true
            },
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))

        SenalCard {
            SenalSectionTitle("Current budgets")
            Spacer(Modifier.height(4.dp))
            SenalDivider()
            if (state.statuses.isEmpty()) {
                if (state.loading) {
                    SenalLoading("Loading budgets")
                } else {
                    SenalEmptyState("No budgets yet")
                }
            } else {
                state.statuses.forEachIndexed { index, status ->
                    if (index > 0) SenalDivider()
                    val budget = state.budgets.firstOrNull { it.id == status.budgetId }
                    BudgetStatusRow(
                        status = status,
                        rollover = budget?.rollover == true,
                        busy = state.busy,
                        onEdit = budget?.let { b ->
                            {
                                editing = b
                                viewModel.clearValidationError()
                                showForm = true
                            }
                        },
                        onDelete = { viewModel.deleteBudget(status.budgetId) },
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))

        SenalCard {
            SenalSectionTitle("Suggestions")
            Spacer(Modifier.height(4.dp))
            SenalDivider()
            if (state.suggestions.isEmpty()) {
                if (state.loading) {
                    SenalLoading("Loading suggestions")
                } else {
                    SenalEmptyState("No suggestions yet")
                }
            } else {
                state.suggestions.forEachIndexed { index, suggestion ->
                    if (index > 0) SenalDivider()
                    SuggestionRow(
                        suggestion = suggestion,
                        busy = state.busy,
                        onUse = { viewModel.useSuggestion(suggestion) },
                    )
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }

    if (showForm) {
        BudgetFormDialog(
            initial = editing,
            categories = state.categories.map { it.id to it.name },
            defaultCurrency = state.baseCurrency,
            validationError = state.validationError,
            saving = state.busy,
            onDismiss = {
                showForm = false
                editing = null
                viewModel.clearValidationError()
            },
            onSave = { input -> viewModel.saveBudget(input) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BudgetStatusRow(
    status: BudgetStatusDto,
    rollover: Boolean,
    busy: Boolean,
    onEdit: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Text(
                text = status.categoryName ?: "All categories",
                style = MaterialTheme.typography.titleMedium,
                color = Ink,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            SenalLabel(
                text = status.period + (if (rollover) " · ROLLOVER" else "") + " · " + status.currency,
                color = Muted,
            )
        }
        Spacer(Modifier.height(4.dp))
        SenalKeyValueRow(
            label = "Spent",
            value = Money.format(status.spentMinor, status.currency),
            valueStyle = SenalNumber,
        )
        SenalDivider()
        SenalKeyValueRow(
            label = "Remaining",
            value = Money.format(status.remainingMinor, status.currency),
            valueColor = if (status.remainingMinor < 0) SignalDark else Ink,
            valueStyle = SenalNumber,
        )
        SenalDivider()
        Box(
            modifier = Modifier.semantics(mergeDescendants = true) {
                stateDescription = status.percent.toString() + "% · " + status.alert.uppercase(Locale.ROOT)
            },
        ) {
            SenalKeyValueRow(
                label = "Used",
                value = status.percent.toString() + "% · " + status.alert.uppercase(Locale.ROOT),
                valueColor = when (status.alert) {
                    "over" -> SignalDark
                    "warning" -> WarningInk
                    else -> Positive
                },
            )
        }
        Spacer(Modifier.height(6.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (onEdit != null) {
                SenalMicroButton(text = "Edit", onClick = onEdit, enabled = !busy)
            }
            SenalMicroButton(text = "Delete", onClick = onDelete, enabled = !busy)
        }
    }
}

@Composable
private fun SuggestionRow(suggestion: BudgetSuggestionDto, busy: Boolean, onUse: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Text(
            text = suggestion.categoryName,
            style = MaterialTheme.typography.titleMedium,
            color = Ink,
        )
        Spacer(Modifier.height(2.dp))
        SenalLabel(
            text = "Suggested " + Money.format(suggestion.suggestedAmountMinor, suggestion.currency) +
                " · average " + Money.format(suggestion.averageMinor, suggestion.currency) +
                " over " + suggestion.monthsWithSpending + "/" + suggestion.monthsConsidered + " months",
            color = Muted,
        )
        Spacer(Modifier.height(6.dp))
        if (suggestion.existingBudgetId != null) {
            SenalLabel("Already budgeted", color = Muted)
        } else {
            SenalButton(
                text = "Use suggestion",
                onClick = onUse,
                enabled = !busy,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun BudgetFormDialog(
    initial: BudgetDto?,
    categories: List<Pair<String, String>>,
    defaultCurrency: String,
    validationError: String?,
    saving: Boolean,
    onDismiss: () -> Unit,
    onSave: (BudgetInput) -> Unit,
) {
    var categoryId by remember(initial) { mutableStateOf(initial?.categoryId) }
    var categoryName by remember(initial) {
        mutableStateOf(initial?.categoryId?.let { id -> categories.firstOrNull { it.first == id }?.second } ?: "No category")
    }
    var period by remember(initial) { mutableStateOf(initial?.period ?: "month") }
    var amount by remember(initial) { mutableStateOf(initial?.amountMinor?.toString() ?: "") }
    var currency by remember(initial) { mutableStateOf(initial?.currency ?: defaultCurrency) }
    var rollover by remember(initial) { mutableStateOf(initial?.rollover ?: false) }
    var picker by remember { mutableStateOf<String?>(null) }
    var localError by remember { mutableStateOf<String?>(null) }

    SenalDialog(title = if (initial == null) "New budget" else "Edit budget", onDismiss = onDismiss) {
        Column(Modifier.fillMaxWidth()) {
            SenalLabel("Category")
            Spacer(Modifier.height(4.dp))
            SenalButton(
                text = categoryName,
                onClick = { picker = "category" },
                enabled = !saving,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            SenalLabel("Period")
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth().selectableGroup()) {
                listOf("week", "month", "quarter", "year").forEach { option ->
                    SenalButton(
                        text = option.replaceFirstChar { it.uppercase() },
                        onClick = { period = option },
                        enabled = !saving,
                        variant = if (period == option) SenalButtonVariant.Primary else SenalButtonVariant.Secondary,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 4.dp)
                            .semantics { selected = period == option },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = amount,
                onValueChange = { amount = it; localError = null },
                label = "Amount (minor units)",
                placeholder = "40000",
                enabled = !saving,
                modifier = Modifier.fillMaxWidth(),
            )
            minorUnitPreview(amount, currency, signed = false)?.let { preview ->
                Spacer(Modifier.height(4.dp))
                SenalLabel(preview, color = Muted)
            }
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = currency,
                onValueChange = { currency = it },
                label = "Currency (3 letters)",
                placeholder = "EUR",
                enabled = !saving,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .background(if (saving) LightGray else Paper)
                    .border(2.dp, Ink)
                    .toggleable(
                        value = rollover,
                        enabled = !saving,
                        role = Role.Checkbox,
                        onValueChange = { rollover = it },
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = (if (rollover) "Rollover: ON" else "Rollover: OFF").uppercase(Locale.ROOT),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (saving) Gray else Ink,
                )
            }
            val error = localError ?: validationError
            if (error != null) {
                Spacer(Modifier.height(8.dp))
                FeatureMessage(error, isError = true)
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth()) {
                SenalButton(
                    text = if (saving) "Saving" else "Save",
                    onClick = {
                        val minor = amount.trim().toLongOrNull()
                        if (minor == null) {
                            localError = "Amount must be a whole number of minor units"
                        } else {
                            onSave(
                                BudgetInput(
                                    id = initial?.id,
                                    categoryId = categoryId,
                                    period = period,
                                    amountMinor = minor,
                                    currency = currency.trim().uppercase(Locale.ROOT),
                                    rollover = rollover,
                                ),
                            )
                        }
                    },
                    enabled = !saving,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                SenalButton(
                    text = "Cancel",
                    onClick = onDismiss,
                    enabled = !saving,
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    when (picker) {
        "category" -> PickerDialog(
            title = "Category",
            options = listOf(PickerOption(null, "No category")) +
                categories.map { PickerOption(it.first, it.second) },
            onSelect = { value ->
                categoryId = value
                categoryName = categories.firstOrNull { it.first == value }?.second ?: "No category"
                picker = null
            },
            onDismiss = { picker = null },
        )
        else -> Unit
    }
}
