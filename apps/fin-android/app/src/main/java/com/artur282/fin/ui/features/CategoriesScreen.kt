package com.artur282.fin.ui.features

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDialog
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalEmptyState
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalLoading
import com.artur282.fin.ui.components.SenalMicroButton
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.components.senalContentWidth
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.moves.ChoiceField
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted

@Composable
fun CategoriesScreen(
    viewModel: CategoriesViewModel,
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
            title = "Categories",
            subtitle = "Manage expense and income categories and 50/30/20 buckets",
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
            text = "Add category",
            onClick = viewModel::openCreate,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        SenalCard {
            SenalSectionTitle("Categories")
            Spacer(Modifier.height(4.dp))
            SenalDivider()
            if (state.categories.isEmpty()) {
                if (state.loading) {
                    SenalLoading("Loading categories")
                } else {
                    SenalEmptyState("No categories yet")
                }
            } else {
                state.categories.forEachIndexed { index, category ->
                    if (index > 0) SenalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = category.name,
                                style = MaterialTheme.typography.titleMedium,
                                color = Ink,
                            )
                            Spacer(Modifier.height(2.dp))
                            SenalLabel(
                                category.kind + (category.bucket?.let { " · " + it } ?: " · no bucket"),
                                color = Muted,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SenalMicroButton(text = "Edit", onClick = { viewModel.openEdit(category) })
                            SenalMicroButton(
                                text = "Delete",
                                onClick = { viewModel.requestDelete(category) },
                                enabled = !state.busy,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        SenalCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f).padding(end = 8.dp)) {
                    SenalSectionTitle("Categorization rules")
                }
                SenalMicroButton(text = "Refresh", onClick = viewModel::load, enabled = !state.loading)
            }
            Spacer(Modifier.height(4.dp))
            SenalDivider()
            if (state.rules.isEmpty()) {
                if (state.loading) {
                    SenalLoading("Loading rules")
                } else {
                    SenalEmptyState("No learned rules yet")
                }
            } else {
                state.rules.forEachIndexed { index, rule ->
                    if (index > 0) SenalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = rule.matchPattern,
                                style = MaterialTheme.typography.titleMedium,
                                color = Ink,
                            )
                            Spacer(Modifier.height(2.dp))
                            SenalLabel(
                                rule.categoryName.ifBlank { "Unknown category" },
                                color = Muted,
                            )
                        }
                        SenalMicroButton(
                            text = "Delete",
                            onClick = { viewModel.requestDeleteRule(rule) },
                            enabled = !state.busy,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        SenalCard {
            SenalSectionTitle("Categorize uncategorized")
            Spacer(Modifier.height(4.dp))
            SenalDivider()
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SenalButton(
                    text = "Preview suggestions",
                    onClick = viewModel::previewCategorization,
                    enabled = !state.busy,
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.weight(1f),
                )
                SenalButton(
                    text = "Apply suggestions",
                    onClick = viewModel::applyCategorization,
                    enabled = !state.busy,
                    modifier = Modifier.weight(1f),
                )
            }
            val preview = state.categorizationPreview
            if (preview != null) {
                Spacer(Modifier.height(8.dp))
                if (preview.items.isEmpty()) {
                    SenalEmptyState("No uncategorized transactions")
                } else {
                    preview.items.forEachIndexed { index, item ->
                        if (index > 0) SenalDivider()
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                            Text(
                                text = item.transactionId,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Ink,
                            )
                            Spacer(Modifier.height(2.dp))
                            val detail = buildString {
                                append(item.categoryName ?: "No suggestion")
                                if (item.source != "none") {
                                    append(" · ${item.source} ${item.confidence}%")
                                }
                                if (item.applied) append(" · applied")
                            }
                            SenalLabel(detail, color = Muted)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }

    state.form?.let { form ->
        SenalDialog(
            title = if (form.id == null) "New category" else "Edit category",
            onDismiss = viewModel::dismissForm,
        ) {
            Column(Modifier.fillMaxWidth()) {
                SenalTextField(
                    value = form.name,
                    onValueChange = viewModel::onNameChange,
                    label = "Name",
                    placeholder = "Groceries",
                    enabled = !form.saving,
                )
                Spacer(Modifier.height(12.dp))
                ChoiceField(
                    label = "Kind",
                    value = form.kind,
                    options = listOf("expense" to "Expense", "income" to "Income"),
                    onSelect = { value -> if (value != null) viewModel.onKindChange(value) },
                    enabled = !form.saving,
                )
                Spacer(Modifier.height(12.dp))
                ChoiceField(
                    label = "Bucket",
                    value = form.bucket ?: "No bucket",
                    options = listOf(
                        null to "No bucket",
                        "needs" to "Needs",
                        "wants" to "Wants",
                        "savings" to "Savings",
                    ),
                    onSelect = viewModel::onBucketChange,
                    enabled = !form.saving,
                )
                state.validationError?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    FeatureMessage(message, isError = true)
                }
                Spacer(Modifier.height(16.dp))
                SenalButton(
                    text = if (form.saving) "Saving" else "Save",
                    onClick = viewModel::save,
                    enabled = !form.saving,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                SenalButton(
                    text = "Cancel",
                    onClick = viewModel::dismissForm,
                    enabled = !form.saving,
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    state.ruleDeleteCandidate?.let { rule ->
        SenalDialog(title = "Delete categorization rule?", onDismiss = viewModel::dismissDeleteRule) {
            Text(
                text = "Delete the learned rule \"" + rule.matchPattern + "\" → \"" +
                    rule.categoryName.ifBlank { "Unknown category" } +
                    "\"? Future transactions will use history, name matches or AI again.",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink,
            )
            Spacer(Modifier.height(16.dp))
            SenalButton(
                text = "Delete",
                onClick = viewModel::confirmDeleteRule,
                enabled = !state.busy,
                variant = SenalButtonVariant.Danger,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Cancel",
                onClick = viewModel::dismissDeleteRule,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    state.deleteCandidate?.let { category ->
        SenalDialog(title = "Delete category?", onDismiss = viewModel::dismissDelete) {
            Text(
                text = "Delete \"" + category.name + "\"? Categories with transactions may be rejected by the server.",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink,
            )
            Spacer(Modifier.height(16.dp))
            SenalButton(
                text = "Delete",
                onClick = viewModel::confirmDelete,
                enabled = !state.busy,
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
