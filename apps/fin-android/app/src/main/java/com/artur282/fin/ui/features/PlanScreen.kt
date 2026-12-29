package com.artur282.fin.ui.features

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.i18n.translateUiText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.data.api.AllocationBucketDto
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalEmptyState
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalLoading
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.components.senalContentWidth
import com.artur282.fin.ui.theme.Muted
import java.time.LocalDate

@Composable
fun PlanScreen(viewModel: PlanViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Column(
        modifier = modifier
            .senalContentWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(
            title = "Plan",
            subtitle = "Allocation, planning, reminders and investments",
            onBack = onBack,
            onRefresh = viewModel::load,
            refreshing = state.loading,
        )
        Spacer(Modifier.height(12.dp))
        state.error?.let {
            SenalErrorCard(message = it, onRetry = viewModel::load)
            Spacer(Modifier.height(8.dp))
        }
        state.notice?.let {
            Box(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
                FeatureMessage(it)
            }
            Spacer(Modifier.height(8.dp))
        }
        if (state.actionBusy) {
            SenalLoading("Saving")
            Spacer(Modifier.height(4.dp))
        }

        state.allocation?.let { allocation ->
            SenalCard {
                SenalSectionTitle("Allocation · " + allocation.month + " · " + allocation.currency)
                Spacer(Modifier.height(4.dp))
                SenalKeyValueRow("Income", Money.format(allocation.incomeMinor, allocation.currency))
                SenalDivider()
                BucketBlock("Needs", allocation.needs, allocation.currency)
                SenalDivider()
                BucketBlock("Wants", allocation.wants, allocation.currency)
                SenalDivider()
                BucketBlock("Savings", allocation.savings, allocation.currency)
                SenalDivider()
                SenalKeyValueRow(
                    "Goals required monthly",
                    Money.format(allocation.goalsRequiredMonthlyMinor, allocation.currency),
                )
                SenalKeyValueRow("Pocket left", Money.format(allocation.pocketMinor, allocation.currency))
                if (allocation.uncategorizedSpentMinor > 0) {
                    SenalKeyValueRow(
                        "Uncategorized spent",
                        Money.format(allocation.uncategorizedSpentMinor, allocation.currency),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        if (state.allocation == null && state.loading) {
            SenalCard {
                SenalSectionTitle("Allocation")
                Spacer(Modifier.height(4.dp))
                SenalLoading("Loading allocation")
            }
            Spacer(Modifier.height(12.dp))
        }

        PlanSettingsCard(state, viewModel)
        Spacer(Modifier.height(12.dp))

        SenalCard {
            SenalSectionTitle("Runway")
            Spacer(Modifier.height(8.dp))
            val runway = state.runway
            if (runway == null) {
                if (state.loading) {
                    SenalLoading("Loading runway")
                } else {
                    SenalEmptyState("No runway data yet")
                }
            } else {
                SenalKeyValueRow("Total assets", Money.format(runway.totalAssetsMinor, runway.currency))
                SenalDivider()
                SenalKeyValueRow("Monthly essential", Money.format(runway.monthlyEssentialMinor, runway.currency))
                SenalDivider()
                SenalKeyValueRow("Months covered", formatRunwayMonthsCovered(runway.monthsCovered))
                SenalDivider()
                SenalKeyValueRow("3-month target", Money.format(runway.target3MonthsMinor, runway.currency))
                SenalKeyValueRow("6-month target", Money.format(runway.target6MonthsMinor, runway.currency))
            }
        }
        Spacer(Modifier.height(12.dp))

        SenalCard {
            SenalSectionTitle("Projection")
            Spacer(Modifier.height(8.dp))
            SenalTextField(
                value = state.projectionTo,
                onValueChange = viewModel::onProjectionToChange,
                label = "Projection to (YYYY-MM-DD)",
            )
            Spacer(Modifier.height(8.dp))
            SenalTextField(
                value = state.scenario,
                onValueChange = viewModel::onScenarioChange,
                label = "Scenario",
                placeholder = "base",
            )
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Load projection",
                onClick = viewModel::loadProjection,
                enabled = !state.projectionLoading,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
            if (state.projectionLoading) {
                Spacer(Modifier.height(4.dp))
                SenalLoading("Loading")
            }
            val projection = state.projection
            if (projection != null) {
                Spacer(Modifier.height(8.dp))
                FeatureHint("Scenario " + projection.scenario + " · to " + projection.to)
                projection.currencies.forEach { currency ->
                    Spacer(Modifier.height(8.dp))
                    SenalDivider()
                    SenalLabel(currency.currency + " · " + Money.format(currency.projectedMinor, currency.currency))
                    SenalKeyValueRow("Starting", Money.format(currency.startingMinor, currency.currency))
                    SenalKeyValueRow("Planned income", Money.format(currency.plannedIncomeMinor, currency.currency))
                    SenalKeyValueRow("Planned expenses", Money.format(currency.plannedExpensesMinor, currency.currency))
                    currency.events.forEach { event ->
                        Text(
                            text = event.date + " · " + event.name + " · " +
                                Money.signed(
                                    if (event.direction == "income") event.amountMinor else -event.amountMinor,
                                    event.currency,
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        SenalCard {
            SenalSectionTitle("Plan vs real")
            Spacer(Modifier.height(8.dp))
            SenalTextField(state.planFrom, viewModel::onPlanFromChange, label = "From (YYYY-MM)")
            Spacer(Modifier.height(8.dp))
            SenalTextField(state.planTo, viewModel::onPlanToChange, label = "To (YYYY-MM)")
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Load plan vs real",
                onClick = viewModel::loadPlanVsReal,
                enabled = !state.planVsRealLoading,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
            if (state.planVsRealLoading) {
                Spacer(Modifier.height(4.dp))
                SenalLoading("Loading")
            }
            state.planVsReal?.let { pvr ->
                Spacer(Modifier.height(8.dp))
                FeatureHint("Currency " + pvr.currency + " · " + pvr.rows.size + " months")
                pvr.rows.forEach { row ->
                    Spacer(Modifier.height(8.dp))
                    SenalDivider()
                    SenalLabel(row.month)
                    SenalKeyValueRow("Actual income", Money.format(row.actualIncomeMinor, row.currency))
                    SenalKeyValueRow("Actual expenses", Money.format(row.actualExpensesMinor, row.currency))
                    SenalKeyValueRow("Actual net", Money.signed(row.actualNetMinor, row.currency))
                    SenalKeyValueRow("Planned net", Money.signed(row.plannedNetMinor, row.currency))
                    SenalKeyValueRow("Difference", Money.signed(row.differenceMinor, row.currency))
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        PlannedEventsCard(state, viewModel)
        Spacer(Modifier.height(12.dp))

        RemindersCard(state, viewModel)
        Spacer(Modifier.height(12.dp))

        InvestmentsCard(state, viewModel)
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun PlanSettingsCard(state: PlanUiState, viewModel: PlanViewModel) {
    var needs by rememberSaveable { mutableStateOf("") }
    var wants by rememberSaveable { mutableStateOf("") }
    var savings by rememberSaveable { mutableStateOf("") }
    var income by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(state.settings) {
        state.settings?.let {
            needs = it.needsPct.toString()
            wants = it.wantsPct.toString()
            savings = it.savingsPct.toString()
            income = it.expectedMonthlyIncomeMinor?.toString().orEmpty()
        }
    }
    SenalCard {
        SenalSectionTitle("Allocation settings")
        Spacer(Modifier.height(8.dp))
        SenalTextField(needs, { needs = it }, label = "Needs %")
        Spacer(Modifier.height(8.dp))
        SenalTextField(wants, { wants = it }, label = "Wants %")
        Spacer(Modifier.height(8.dp))
        SenalTextField(savings, { savings = it }, label = "Savings %")
        Spacer(Modifier.height(8.dp))
        SenalTextField(income, { income = it }, label = "Expected monthly income (minor units)")
        Spacer(Modifier.height(8.dp))
        SenalButton(
            text = "Save allocation settings",
            onClick = { viewModel.saveSettings(needs, wants, savings, income) },
            enabled = !state.actionBusy,
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PlannedEventsCard(state: PlanUiState, viewModel: PlanViewModel) {
    var name by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    var direction by rememberSaveable { mutableStateOf("expense") }
    var amount by rememberSaveable { mutableStateOf("") }
    var currency by rememberSaveable { mutableStateOf("EUR") }
    var scenario by rememberSaveable { mutableStateOf("base") }
    var recurrence by rememberSaveable { mutableStateOf("none") }
    var include by rememberSaveable { mutableStateOf(true) }
    var accountId by rememberSaveable { mutableStateOf<String?>(null) }
    var picker by remember { mutableStateOf<String?>(null) }
    val settleLabel = translateUiText("Settle")
    val postLabel = translateUiText("Post")
    val deleteLabel = translateUiText("Delete")

    SenalCard {
        SenalSectionTitle("Planned events")
        Spacer(Modifier.height(8.dp))
        if (state.events.isEmpty()) {
            if (state.loading) {
                SenalLoading("Loading planned events")
            } else {
                SenalEmptyState("No planned events yet")
            }
        } else {
            state.events.forEachIndexed { index, event ->
                if (index > 0) SenalDivider()
                Spacer(Modifier.height(8.dp))
                Column(
                    modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                ) {
                    SenalLabel(event.name + " · " + event.date + " · " + event.direction)
                    SenalKeyValueRow(
                        label = event.scenario + " · " + event.status + " · " + event.recurrence,
                        value = Money.format(event.amountMinor, event.currency),
                    )
                }
                Spacer(Modifier.height(4.dp))
                SenalButton(
                    text = "Settle",
                    onClick = { viewModel.settleEvent(event.id) },
                    enabled = !state.actionBusy && event.status != "settled",
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "$settleLabel ${event.name}" },
                )
                Spacer(Modifier.height(4.dp))
                SenalButton(
                    text = "Post",
                    onClick = { viewModel.postEvent(event.id) },
                    enabled = !state.actionBusy && event.status != "cancelled",
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "$postLabel ${event.name}" },
                )
                Spacer(Modifier.height(4.dp))
                SenalButton(
                    text = "Delete",
                    onClick = { viewModel.deleteEvent(event.id) },
                    enabled = !state.actionBusy,
                    variant = SenalButtonVariant.Danger,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "$deleteLabel ${event.name}" },
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        SenalDivider()
        Spacer(Modifier.height(8.dp))
        SenalLabel("New planned event")
        Spacer(Modifier.height(6.dp))
        SenalTextField(name, { name = it }, label = "Name")
        Spacer(Modifier.height(6.dp))
        SenalTextField(date, { date = it }, label = "Date (YYYY-MM-DD)")
        Spacer(Modifier.height(6.dp))
        SenalButton(
            text = "Direction: " + direction,
            onClick = { direction = if (direction == "expense") "income" else "expense" },
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        SenalTextField(amount, { amount = it }, label = "Amount (minor units)")
        Spacer(Modifier.height(6.dp))
        SenalTextField(currency, { currency = it }, label = "Currency")
        Spacer(Modifier.height(6.dp))
        SenalTextField(scenario, { scenario = it }, label = "Scenario")
        Spacer(Modifier.height(6.dp))
        SenalButton(
            text = "Recurrence: " + recurrence,
            onClick = { picker = "recurrence" },
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        SenalButton(
            text = "Projection: " + if (include) "included" else "excluded",
            onClick = { include = !include },
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    toggleableState = if (include) ToggleableState.On else ToggleableState.Off
                },
        )
        Spacer(Modifier.height(6.dp))
        val accountLabel = state.accounts.firstOrNull { it.id == accountId }?.name ?: "No linked account"
        SenalButton(
            text = "Account: " + accountLabel,
            onClick = { picker = "account" },
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        SenalButton(
            text = "Add planned event",
            onClick = {
                viewModel.saveEvent(name, date, direction, amount, currency, scenario, recurrence, include, accountId)
                name = ""
                amount = ""
            },
            enabled = !state.actionBusy,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    when (picker) {
        "recurrence" -> PickerDialog(
            title = "Recurrence",
            options = listOf("none", "weekly", "monthly", "quarterly", "yearly").map { PickerOption(it, it) },
            onSelect = {
                recurrence = it ?: "none"
                picker = null
            },
            onDismiss = { picker = null },
        )

        "account" -> PickerDialog(
            title = "Account",
            options = listOf(PickerOption(null, "No linked account")) +
                state.accounts.map { PickerOption(it.id, it.name + " · " + it.currency) },
            onSelect = {
                accountId = it
                picker = null
            },
            onDismiss = { picker = null },
        )
    }
}

@Composable
private fun RemindersCard(state: PlanUiState, viewModel: PlanViewModel) {
    var title by rememberSaveable { mutableStateOf("") }
    var due by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    var cadence by rememberSaveable { mutableStateOf("none") }
    var picker by remember { mutableStateOf(false) }
    val completeLabel = translateUiText("Complete")
    val deleteLabel = translateUiText("Delete")

    SenalCard {
        SenalSectionTitle("Reminders")
        Spacer(Modifier.height(8.dp))
        if (state.reminders.isEmpty()) {
            if (state.loading) {
                SenalLoading("Loading reminders")
            } else {
                SenalEmptyState("No reminders yet")
            }
        } else {
            state.reminders.forEachIndexed { index, reminder ->
                if (index > 0) SenalDivider()
                Spacer(Modifier.height(6.dp))
                Column(
                    modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                ) {
                    SenalLabel(reminder.title)
                    FeatureHint(
                        reminder.dueDate + " · " + reminder.cadence +
                            if (reminder.completedAt != null) " · completed" else "",
                    )
                }
                Spacer(Modifier.height(4.dp))
                SenalButton(
                    text = "Complete",
                    onClick = { viewModel.completeReminder(reminder.id) },
                    enabled = !state.actionBusy,
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "$completeLabel ${reminder.title}" },
                )
                Spacer(Modifier.height(4.dp))
                SenalButton(
                    text = "Delete",
                    onClick = { viewModel.deleteReminder(reminder.id) },
                    enabled = !state.actionBusy,
                    variant = SenalButtonVariant.Danger,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "$deleteLabel ${reminder.title}" },
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        SenalDivider()
        Spacer(Modifier.height(8.dp))
        SenalLabel("New reminder")
        Spacer(Modifier.height(6.dp))
        SenalTextField(title, { title = it }, label = "Title")
        Spacer(Modifier.height(6.dp))
        SenalTextField(due, { due = it }, label = "Due date (YYYY-MM-DD)")
        Spacer(Modifier.height(6.dp))
        SenalButton(
            text = "Cadence: " + cadence,
            onClick = { picker = true },
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        SenalButton(
            text = "Add reminder",
            onClick = {
                viewModel.addReminder(title, due, cadence)
                title = ""
            },
            enabled = !state.actionBusy,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (picker) {
        PickerDialog(
            title = "Cadence",
            options = listOf("none", "weekly", "monthly", "quarterly", "yearly").map { PickerOption(it, it) },
            onSelect = {
                cadence = it ?: "none"
                picker = false
            },
            onDismiss = { picker = false },
        )
    }
}

@Composable
private fun InvestmentsCard(state: PlanUiState, viewModel: PlanViewModel) {
    var name by rememberSaveable { mutableStateOf("") }
    var symbol by rememberSaveable { mutableStateOf("") }
    var assetClass by rememberSaveable { mutableStateOf("fund") }
    var invested by rememberSaveable { mutableStateOf("") }
    var current by rememberSaveable { mutableStateOf("") }
    var currency by rememberSaveable { mutableStateOf("EUR") }
    var picker by remember { mutableStateOf(false) }
    val deleteInvestmentLabel = translateUiText("Delete investment")

    SenalCard {
        SenalSectionTitle("Investments")
        Spacer(Modifier.height(8.dp))
        val investments = state.investments
        if (investments == null || investments.items.isEmpty()) {
            if (state.loading) {
                SenalLoading("Loading investments")
            } else {
                SenalEmptyState("No investments yet")
            }
        } else {
            investments.totals.forEach { total ->
                SenalKeyValueRow(
                    label = "Total " + total.currency,
                    value = Money.signed(total.gainMinor, total.currency),
                )
            }
            investments.items.forEachIndexed { index, item ->
                if (index > 0) SenalDivider()
                Spacer(Modifier.height(6.dp))
                Column(
                    modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                ) {
                    SenalLabel(item.name + (item.symbol?.let { " · " + it } ?: "") + " · " + item.assetClass)
                    FeatureHint(
                        "Invested " + Money.format(item.investedMinor, item.currency) +
                            " · value " + Money.format(item.currentValueMinor, item.currency) +
                            " · gain " + Money.signed(item.gainMinor, item.currency),
                    )
                }
                Spacer(Modifier.height(4.dp))
                SenalButton(
                    text = "Delete investment",
                    onClick = { viewModel.deleteInvestment(item.id) },
                    enabled = !state.actionBusy,
                    variant = SenalButtonVariant.Danger,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "$deleteInvestmentLabel ${item.name}" },
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        SenalDivider()
        Spacer(Modifier.height(8.dp))
        SenalLabel("New investment")
        Spacer(Modifier.height(6.dp))
        SenalTextField(name, { name = it }, label = "Name")
        Spacer(Modifier.height(6.dp))
        SenalTextField(symbol, { symbol = it }, label = "Symbol (optional)")
        Spacer(Modifier.height(6.dp))
        SenalButton(
            text = "Asset class: " + assetClass,
            onClick = { picker = true },
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        SenalTextField(invested, { invested = it }, label = "Invested (minor units)")
        Spacer(Modifier.height(6.dp))
        SenalTextField(current, { current = it }, label = "Current value (minor units)")
        Spacer(Modifier.height(6.dp))
        SenalTextField(currency, { currency = it }, label = "Currency")
        Spacer(Modifier.height(8.dp))
        SenalButton(
            text = "Add investment",
            onClick = {
                viewModel.addInvestment(name, assetClass, invested, current, currency, symbol)
                name = ""
                symbol = ""
                invested = ""
                current = ""
            },
            enabled = !state.actionBusy,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (picker) {
        PickerDialog(
            title = "Asset class",
            options = listOf("fund", "etf", "stock", "crypto", "cash", "other").map { PickerOption(it, it) },
            onSelect = {
                assetClass = it ?: "fund"
                picker = false
            },
            onDismiss = { picker = false },
        )
    }
}

@Composable
private fun BucketBlock(name: String, bucket: AllocationBucketDto, currency: String) {
    Spacer(Modifier.height(4.dp))
    SenalLabel(name + " · " + bucket.pct + "%")
    SenalKeyValueRow("Target", Money.format(bucket.targetMinor, currency))
    SenalKeyValueRow("Spent", Money.format(bucket.spentMinor, currency))
    SenalKeyValueRow("Remaining", Money.format(bucket.remainingMinor, currency))
    Spacer(Modifier.height(4.dp))
}
