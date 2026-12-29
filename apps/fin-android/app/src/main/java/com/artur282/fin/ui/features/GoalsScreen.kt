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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.data.api.AccountDto
import com.artur282.fin.data.api.GoalDto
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
import java.time.LocalDate
import kotlin.math.min

@Composable
fun GoalsScreen(viewModel: GoalsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showForm by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<GoalDto?>(null) }
    var deleteCandidate by remember { mutableStateOf<GoalDto?>(null) }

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
            title = "Goals · Savings plans",
            subtitle = "Targets linked to an account balance",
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
            text = "New goal",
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
            SenalSectionTitle("Savings plans")
            Spacer(Modifier.height(4.dp))
            SenalDivider()
            if (state.goals.isEmpty()) {
                SenalEmptyState(if (state.loading) "Loading goals" else "No goals yet")
            } else {
                state.goals.forEachIndexed { index, goal ->
                    if (index > 0) SenalDivider()
                    GoalRow(
                        goal = goal,
                        accountName = state.accounts.firstOrNull { it.id == goal.accountId }?.name,
                        busy = state.busy,
                        onEdit = {
                            editing = goal
                            viewModel.clearValidationError()
                            showForm = true
                        },
                        onDelete = { deleteCandidate = goal },
                    )
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }

    if (showForm) {
        GoalFormDialog(
            initial = editing,
            accounts = state.accounts,
            defaultCurrency = state.baseCurrency,
            validator = viewModel::validate,
            validationError = state.validationError,
            saving = state.busy,
            onDismiss = {
                showForm = false
                editing = null
                viewModel.clearValidationError()
            },
            onSave = { name, target, currency, date, accountId ->
                viewModel.saveGoal(editing?.id, name, target, currency, date, accountId)
            },
        )
    }

    deleteCandidate?.let { goal ->
        SenalDialog(title = "Delete goal?", onDismiss = { deleteCandidate = null }) {
            Text(
                text = "Delete " + goal.name + "? This cannot be undone.",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink,
            )
            Spacer(Modifier.height(16.dp))
            SenalButton(
                text = "Delete",
                onClick = {
                    viewModel.deleteGoal(goal.id)
                    deleteCandidate = null
                },
                variant = SenalButtonVariant.Danger,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Cancel",
                onClick = { deleteCandidate = null },
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun GoalRow(
    goal: GoalDto,
    accountName: String?,
    busy: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val completed = goal.targetMinor > 0 && goal.progressMinor >= goal.targetMinor
    val percent = if (goal.targetMinor > 0) {
        min(100, (goal.progressMinor.coerceAtLeast(0) * 100 / goal.targetMinor).toInt())
    } else {
        0
    }
    val shownProgress = min(goal.progressMinor, goal.targetMinor)
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = goal.name,
                style = MaterialTheme.typography.titleMedium,
                color = Ink,
                modifier = Modifier.weight(1f),
            )
            SenalLabel(if (completed) "COMPLETED" else percent.toString() + "%", color = if (completed) Positive else Muted)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = Money.format(shownProgress, goal.currency) + " of " +
                Money.format(goal.targetMinor, goal.currency),
            style = MaterialTheme.typography.bodyMedium,
            color = Ink,
        )
        if (goal.progressMinor > goal.targetMinor) {
            Spacer(Modifier.height(2.dp))
            SenalLabel(
                "Linked account balance: " + Money.format(goal.progressMinor, goal.currency),
                color = Muted,
            )
        }
        Spacer(Modifier.height(2.dp))
        SenalLabel(
            "Target " + goal.targetDate + " · " + (accountName ?: "No linked account"),
            color = Muted,
        )
        if (!completed && goal.requiredMonthlyMinor > 0) {
            Spacer(Modifier.height(2.dp))
            SenalLabel(
                "Save " + Money.format(goal.requiredMonthlyMinor, goal.currency) +
                    " per month · " + goal.monthsLeft + " month" +
                    (if (goal.monthsLeft == 1) "" else "s") + " left",
                color = Muted,
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            SenalMicroButton(text = "Edit", onClick = onEdit, enabled = !busy)
            SenalMicroButton(text = "Delete", onClick = onDelete, enabled = !busy)
        }
    }
}

@Composable
private fun GoalFormDialog(
    initial: GoalDto?,
    accounts: List<AccountDto>,
    defaultCurrency: String,
    validator: (String, String, String, String) -> String?,
    validationError: String?,
    saving: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String, String?) -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial?.name ?: "") }
    var target by remember(initial) { mutableStateOf(initial?.targetMinor?.toString() ?: "") }
    var currency by remember(initial) { mutableStateOf(initial?.currency ?: defaultCurrency) }
    var targetDate by remember(initial) {
        mutableStateOf(initial?.targetDate ?: LocalDate.now().plusYears(1).toString())
    }
    var accountId by remember(initial) { mutableStateOf(initial?.accountId) }
    var picker by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    val accountLabel = accounts.firstOrNull { it.id == accountId }?.let { it.name + " · " + it.currency }
        ?: "No linked account"

    SenalDialog(title = if (initial == null) "New goal" else "Edit goal", onDismiss = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            SenalTextField(
                value = name,
                onValueChange = { name = it; localError = null },
                label = "Name",
                placeholder = "Emergency fund",
                enabled = !saving,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = target,
                onValueChange = { target = it; localError = null },
                label = "Target (minor units)",
                placeholder = "600000",
                enabled = !saving,
                modifier = Modifier.fillMaxWidth(),
            )
            minorUnitPreview(target, currency, signed = false)?.let { preview ->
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
            SenalTextField(
                value = targetDate,
                onValueChange = { targetDate = it; localError = null },
                label = "Target date (YYYY-MM-DD)",
                placeholder = "2027-12-31",
                enabled = !saving,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            SenalLabel("Linked account")
            Spacer(Modifier.height(4.dp))
            SenalButton(
                text = accountLabel,
                onClick = { picker = true },
                enabled = !saving,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
            if (accountId != null) {
                Spacer(Modifier.height(4.dp))
                SenalMicroButton(
                    text = "Unlink account",
                    onClick = { accountId = null },
                    enabled = !saving,
                )
            }
            val error = localError ?: validationError
            if (error != null) {
                Spacer(Modifier.height(8.dp))
                Text(text = error, style = MaterialTheme.typography.bodySmall, color = Signal)
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth()) {
                SenalButton(
                    text = if (saving) "Saving" else "Save",
                    onClick = {
                        val problem = validator(name, target, currency, targetDate)
                        if (problem != null) {
                            localError = problem
                        } else {
                            onSave(name, target, currency, targetDate, accountId)
                        }
                    },
                    enabled = !saving,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.height(0.dp))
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

    if (picker) {
        PickerDialog(
            title = "Linked account",
            options = listOf(PickerOption(null, "No linked account")) +
                accounts.map { PickerOption(it.id, it.name + " · " + it.currency) },
            onSelect = { value ->
                accountId = value
                accounts.firstOrNull { it.id == value }?.let { currency = it.currency }
                picker = false
            },
            onDismiss = { picker = false },
        )
    }
}
