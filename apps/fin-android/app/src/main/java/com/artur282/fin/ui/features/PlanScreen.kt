package com.artur282.fin.ui.features

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.data.api.AllocationBucketDto
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.components.senalContentWidth
import com.artur282.fin.ui.theme.Muted
import java.util.Locale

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
            subtitle = "Allocation, projection and runway",
            onBack = onBack,
            onRefresh = viewModel::load,
            refreshing = state.loading,
        )
        Spacer(Modifier.height(12.dp))
        state.error?.let {
            FeatureMessage(it, isError = true)
            Spacer(Modifier.height(8.dp))
        }

        state.allocation?.let { allocation ->
            SenalCard {
                SenalSectionTitle("Allocation · ${allocation.month} · ${allocation.currency}")
                Spacer(Modifier.height(4.dp))
                SenalKeyValueRow(
                    label = "Income",
                    value = Money.format(allocation.incomeMinor, allocation.currency),
                )
                SenalDivider()
                BucketBlock("Needs", allocation.needs, allocation.currency)
                SenalDivider()
                BucketBlock("Wants", allocation.wants, allocation.currency)
                SenalDivider()
                BucketBlock("Savings", allocation.savings, allocation.currency)
                SenalDivider()
                SenalKeyValueRow(
                    label = "Goals required monthly",
                    value = Money.format(allocation.goalsRequiredMonthlyMinor, allocation.currency),
                )
                SenalKeyValueRow(
                    label = "Pocket left",
                    value = Money.format(allocation.pocketMinor, allocation.currency),
                )
                if (allocation.uncategorizedSpentMinor > 0) {
                    SenalKeyValueRow(
                        label = "Uncategorized spent",
                        value = Money.format(allocation.uncategorizedSpentMinor, allocation.currency),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        SenalCard {
            SenalSectionTitle("Runway")
            Spacer(Modifier.height(8.dp))
            val runway = state.runway
            if (runway == null) {
                FeatureHint(if (state.loading) "Loading runway" else "No runway data yet")
            } else {
                SenalKeyValueRow(
                    label = "Total assets",
                    value = Money.format(runway.totalAssetsMinor, runway.currency),
                )
                SenalDivider()
                SenalKeyValueRow(
                    label = "Monthly essential",
                    value = Money.format(runway.monthlyEssentialMinor, runway.currency),
                )
                SenalDivider()
                SenalKeyValueRow(
                    label = "Months covered",
                    value = runway.monthsCovered?.let {
                        String.format(Locale.US, "%.2f", it)
                    } ?: "—",
                )
                SenalDivider()
                SenalKeyValueRow(
                    label = "3-month target",
                    value = Money.format(runway.target3MonthsMinor, runway.currency),
                )
                SenalKeyValueRow(
                    label = "6-month target",
                    value = Money.format(runway.target6MonthsMinor, runway.currency),
                )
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
                text = if (state.projectionLoading) "Loading" else "Load projection",
                onClick = viewModel::loadProjection,
                enabled = !state.projectionLoading,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
            val projection = state.projection
            if (projection != null) {
                Spacer(Modifier.height(8.dp))
                FeatureHint("Scenario ${projection.scenario} · to ${projection.to}")
                projection.currencies.forEach { currency ->
                    Spacer(Modifier.height(8.dp))
                    SenalDivider()
                    SenalLabel("${currency.currency} · ${Money.format(currency.projectedMinor, currency.currency)}")
                    SenalKeyValueRow(
                        label = "Starting",
                        value = Money.format(currency.startingMinor, currency.currency),
                    )
                    SenalKeyValueRow(
                        label = "Planned income",
                        value = Money.format(currency.plannedIncomeMinor, currency.currency),
                    )
                    SenalKeyValueRow(
                        label = "Planned expenses",
                        value = Money.format(currency.plannedExpensesMinor, currency.currency),
                    )
                    currency.events.forEach { event ->
                        Text(
                            text = "${event.date} · ${event.name} · " +
                                Money.signed(
                                    if (event.direction == "income") event.amountMinor else -event.amountMinor,
                                    event.currency,
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        SenalCard {
            SenalSectionTitle("Planned events")
            Spacer(Modifier.height(8.dp))
            if (state.events.isEmpty()) {
                FeatureHint(if (state.loading) "Loading planned events" else "No planned events yet")
            } else {
                state.events.forEachIndexed { index, event ->
                    if (index > 0) SenalDivider()
                    Spacer(Modifier.height(8.dp))
                    SenalLabel("${event.name} · ${event.date} · ${event.direction}")
                    SenalKeyValueRow(
                        label = "${event.scenario} · ${event.status}",
                        value = Money.format(event.amountMinor, event.currency),
                    )
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun BucketBlock(name: String, bucket: AllocationBucketDto, currency: String) {
    Spacer(Modifier.height(4.dp))
    SenalLabel("$name · ${bucket.pct}%")
    SenalKeyValueRow(
        label = "Target",
        value = Money.format(bucket.targetMinor, currency),
    )
    SenalKeyValueRow(
        label = "Spent",
        value = Money.format(bucket.spentMinor, currency),
    )
    SenalKeyValueRow(
        label = "Remaining",
        value = Money.format(bucket.remainingMinor, currency),
    )
    Spacer(Modifier.height(4.dp))
}
