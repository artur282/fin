package com.artur282.fin.ui.reports

import com.artur282.fin.ui.components.senalContentWidth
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
import com.artur282.fin.ui.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.domain.FxMicros
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.components.SenalBarMeter
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalEmptyState
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalField
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalSkeleton
import com.artur282.fin.ui.components.SenalMoney
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalSignedBarChart
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.excludedTransactionsLabel
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.SenalNumber
import com.artur282.fin.ui.theme.SenalNumberLarge
import com.artur282.fin.ui.theme.Signal

@Composable
fun ReportsScreen(
    viewModel: ReportsViewModel,
    showAi: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val report = state.report

    LaunchedEffect(Unit) { viewModel.load() }
    LaunchedEffect(showAi) { if (showAi) viewModel.loadAnomalies() }

    Column(
        modifier = modifier
            .senalContentWidth()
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

        SenalCard(background = LightGray) {
            SenalSectionTitle("Report currency")
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Foreign rows convert to this currency using the latest FX rate on or " +
                    "before each transaction date. Leave it empty for the base currency.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
            Spacer(Modifier.height(8.dp))
            SenalTextField(
                value = state.currencyInput,
                onValueChange = viewModel::onCurrencyChange,
                label = "Currency (3 letters)",
                placeholder = report?.currency ?: "Base currency",
                enabled = !state.loading,
                imeAction = ImeAction.Done,
                onSubmit = viewModel::applyCurrency,
            )
            state.validationError?.let { message ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Signal,
                )
            }
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Load currency",
                onClick = viewModel::applyCurrency,
                enabled = !state.loading,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(16.dp))

        SenalCard {
            SenalLabel("Month")
            Spacer(Modifier.height(6.dp))
            Text(
                text = report?.month ?: "—",
                style = SenalNumberLarge,
                color = Ink,
            )
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SenalButton(
                    text = "Previous month",
                    onClick = viewModel::previousMonth,
                    enabled = !state.loading && report != null,
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.weight(1f),
                )
                SenalButton(
                    text = "Next month",
                    onClick = viewModel::nextMonth,
                    enabled = !state.loading && report != null,
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.weight(1f),
                )
            }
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
                if (state.loading) {
                    SenalSkeleton("Loading report")
                } else {
                    SenalEmptyState("No report data")
                }
            }
        }
        Spacer(Modifier.height(16.dp))

        if (report != null) {
            SenalCard {
                SenalSectionTitle("Monthly cashflow")
                Spacer(Modifier.height(8.dp))
                SenalSignedBarChart(
                    values = monthlyCashflowBars(report),
                    currency = report.currency,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(16.dp))
        }

        SenalCard {
            SenalSectionTitle("Top categories")
            Spacer(Modifier.height(8.dp))
            val categories = report?.topCategories.orEmpty()
            if (categories.isEmpty()) {
                SenalEmptyState("No category totals yet")
            } else {
                val fractions = categoryShareFractions(categories)
                categories.forEachIndexed { index, category ->
                    if (index > 0) SenalDivider()
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = category.name,
                                style = MaterialTheme.typography.titleMedium,
                                color = Ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 12.dp),
                            )
                            SenalMoney(
                                text = Money.format(category.amountMinor, report?.currency.orEmpty()),
                                color = Signal,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        SenalBarMeter(
                            fraction = fractions.getOrElse(index) { 0f },
                            color = Signal,
                            modifier = Modifier.fillMaxWidth(),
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

        if (report != null &&
            (report.convertedTransactions > 0 || report.appliedRates.isNotEmpty())
        ) {
            SenalCard {
                SenalSectionTitle("FX conversion")
                Spacer(Modifier.height(8.dp))
                SenalKeyValueRow(
                    label = "Converted",
                    value = "${report.convertedTransactions} transactions",
                )
                if (report.excludedTransactions > 0) {
                    SenalDivider()
                    SenalKeyValueRow(
                        label = "Excluded",
                        value = "${report.excludedTransactions} transactions",
                        valueColor = Signal,
                    )
                }
                report.appliedRates.forEach { rate ->
                    SenalDivider()
                    val direction = "${rate.fromCurrency} → ${rate.toCurrency} · ${rate.rateDate}"
                    val quote = "1 ${rate.fromCurrency} = " +
                        "${FxMicros.formatRateMicros(rate.rateMicros)} ${rate.toCurrency}"
                    SenalField(
                        label = direction,
                        value = if (rate.reciprocal) "$quote · applied in reverse" else quote,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }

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
        if (showAi) {
            SenalCard {
                SenalSectionTitle("AI summary")
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Deterministic points plus an optional AI narrative for the month shown.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
                Spacer(Modifier.height(10.dp))
                SenalButton(
                    text = if (state.summaryLoading) "Generating" else "Generate summary",
                    onClick = viewModel::generateSummary,
                    enabled = !state.summaryLoading && report != null,
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
                state.summaryError?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(text = message, style = MaterialTheme.typography.bodySmall, color = Signal)
                }
                state.summary?.let { summary ->
                    Spacer(Modifier.height(12.dp))
                    SenalLabel(
                        summary.generatedBy + (summary.provider?.let { " · " + it } ?: "") +
                            (summary.model?.let { " · " + it } ?: ""),
                        color = Muted,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = summary.narrative,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Ink,
                    )
                    summary.keyPoints.forEach { point ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "· " + point,
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            SenalCard {
                SenalSectionTitle("Anomalies")
                Spacer(Modifier.height(6.dp))
                if (state.anomaliesLoading) {
                    SenalEmptyState("Loading anomalies")
                } else {
                    state.anomaliesError?.let { message ->
                        Text(text = message, style = MaterialTheme.typography.bodySmall, color = Signal)
                        Spacer(Modifier.height(8.dp))
                    }
                    val anomalies = state.anomalies
                    if (anomalies == null) {
                        SenalEmptyState("No anomaly data")
                    } else if (anomalies.anomalies.isEmpty()) {
                        SenalEmptyState("No anomalies detected")
                    } else {
                        anomalies.anomalies.forEachIndexed { index, anomaly ->
                            if (index > 0) SenalDivider()
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = anomaly.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = if (anomaly.severity == "warning") Signal else Ink,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = anomaly.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted,
                            )
                        }
                    }
                    if (anomalies != null && (anomalies.anomalies.isNotEmpty() || anomalies.aiSummary != null)) {
                        if (anomalies.anomalies.isNotEmpty()) {
                            Spacer(Modifier.height(10.dp))
                            SenalLabel(anomalies.summary, color = Muted)
                        }
                        if (anomalies.aiSummary != null) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = anomalies.aiSummary,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Ink,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        SenalButton(
                            text = if (state.explaining) "Explaining" else "Explain with AI",
                            onClick = viewModel::explainAnomalies,
                            enabled = !state.explaining,
                            variant = SenalButtonVariant.Secondary,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        Spacer(Modifier.height(16.dp))
    }
}
