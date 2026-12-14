package com.artur282.fin.ui.reports

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalEmptyState
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalMoney
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.excludedTransactionsLabel
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.SenalNumber
import com.artur282.fin.ui.theme.SenalNumberLarge
import com.artur282.fin.ui.theme.Signal

@Composable
fun ReportsScreen(viewModel: ReportsViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val report = state.report

    LaunchedEffect(Unit) { viewModel.load() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(
            title = "Reports",
            subtitle = report?.let { "Monthly report · ${it.month} · ${it.currency}" }
                ?: "Monthly report",
            onRefresh = viewModel::load,
            refreshing = state.loading,
        )
        Spacer(Modifier.height(16.dp))

        state.error?.let { message ->
            SenalErrorCard(
                message = message,
                requestId = state.requestId,
                onRetry = viewModel::load,
            )
            Spacer(Modifier.height(16.dp))
        }

        SenalCard {
            SenalLabel("Month")
            Spacer(Modifier.height(6.dp))
            Text(
                text = report?.month ?: "—",
                style = SenalNumberLarge,
                color = Ink,
            )
            if (report != null) {
                Spacer(Modifier.height(12.dp))
                SenalKeyValueRow(
                    label = "Income",
                    value = "+${Money.format(report.incomeMinor, report.currency)}",
                    valueColor = Positive,
                )
                SenalDivider()
                SenalKeyValueRow(
                    label = "Expenses",
                    value = "-${Money.format(report.expensesMinor, report.currency)}",
                    valueColor = Signal,
                )
                SenalDivider()
                SenalKeyValueRow(
                    label = "Net",
                    value = Money.signed(report.netMinor, report.currency),
                    valueColor = if (report.netMinor >= 0) Positive else Signal,
                    valueStyle = SenalNumber,
                )
            } else {
                Spacer(Modifier.height(8.dp))
                SenalEmptyState(if (state.loading) "Loading report" else "No report data")
            }
        }
        Spacer(Modifier.height(16.dp))

        SenalCard {
            SenalSectionTitle("Top categories")
            Spacer(Modifier.height(8.dp))
            val categories = report?.topCategories.orEmpty()
            if (categories.isEmpty()) {
                SenalEmptyState("No category totals yet")
            } else {
                categories.forEachIndexed { index, category ->
                    if (index > 0) SenalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = category.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = Ink,
                            modifier = Modifier.weight(1f).padding(end = 12.dp),
                        )
                        SenalMoney(
                            text = Money.format(category.amountMinor, report?.currency.orEmpty()),
                            color = Signal,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))

        SenalCard {
            SenalSectionTitle("Subscriptions")
            Spacer(Modifier.height(8.dp))
            if (report == null) {
                SenalEmptyState("No subscription data")
            } else {
                SenalKeyValueRow(
                    label = "Active",
                    value = "${report.subscriptions.count}",
                )
                SenalDivider()
                SenalKeyValueRow(
                    label = "Monthly estimate",
                    value = Money.format(report.subscriptions.monthlyMinor, report.currency),
                    valueStyle = SenalNumber,
                )
            }
        }
        Spacer(Modifier.height(16.dp))

        if (report != null) {
            SenalCard(background = LightGray) {
                SenalSectionTitle("Note")
                Spacer(Modifier.height(8.dp))
                Text(
                    text = report.note.ifBlank { "No note for this month." },
                    style = MaterialTheme.typography.bodyMedium,
                    color = Muted,
                )
                if (report.excludedTransactions > 0) {
                    Spacer(Modifier.height(8.dp))
                    SenalLabel(
                        excludedTransactionsLabel(report.excludedTransactions),
                        color = Muted,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        Spacer(Modifier.height(16.dp))
    }
}
