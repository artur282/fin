package com.artur282.fin.ui.features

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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.data.api.ForecastMonthDto
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalSignedBarChart
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.components.senalContentWidth
import com.artur282.fin.ui.reports.forecastNetBars
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.Signal

@Composable
fun ForecastScreen(viewModel: ForecastViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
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
            title = "Forecast",
            subtitle = "Expected income and expenses",
            onRefresh = viewModel::load,
            refreshing = state.loading,
            onBack = onBack,
        )
        Spacer(Modifier.height(16.dp))
        state.error?.let { message ->
            SenalErrorCard(message = message, requestId = state.requestId, onRetry = viewModel::load)
            Spacer(Modifier.height(12.dp))
        }
        SenalCard {
            SenalSectionTitle("Horizon")
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth()) {
                listOf(3, 6, 12).forEach { months ->
                    SenalButton(
                        text = months.toString() + " months",
                        onClick = { viewModel.onHorizonChange(months) },
                        enabled = !state.loading,
                        variant = if (state.horizon == months) SenalButtonVariant.Primary else SenalButtonVariant.Secondary,
                        modifier = Modifier.weight(1f).padding(end = 4.dp),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = state.currencyInput,
                onValueChange = viewModel::onCurrencyChange,
                label = "Currency (3 letters)",
                placeholder = "Base currency",
                enabled = !state.loading,
                modifier = Modifier.fillMaxWidth(),
            )
            state.validationError?.let { message ->
                Spacer(Modifier.height(6.dp))
                Text(text = message, style = MaterialTheme.typography.bodySmall, color = Signal)
            }
            Spacer(Modifier.height(12.dp))
            SenalButton(
                text = if (state.loading) "Loading" else "Load forecast",
                onClick = viewModel::load,
                enabled = !state.loading,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(16.dp))

        state.forecast?.let { forecast ->
            SenalCard {
                SenalLabel("Currency " + forecast.currency, color = Muted)
                Spacer(Modifier.height(6.dp))
                SenalKeyValueRow(label = "Method", value = forecast.method)
                SenalDivider()
                SenalKeyValueRow(label = "Based on months", value = forecast.basedOnMonths.toString())
                if (forecast.convertedTransactions > 0 || forecast.excludedTransactions > 0) {
                    SenalDivider()
                    SenalKeyValueRow(
                        label = "Converted / excluded",
                        value = forecast.convertedTransactions.toString() + " / " + forecast.excludedTransactions.toString(),
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            if (forecast.months.isNotEmpty()) {
                SenalCard {
                    SenalSectionTitle("Projected net")
                    Spacer(Modifier.height(8.dp))
                    SenalSignedBarChart(
                        values = forecastNetBars(forecast.months),
                        currency = forecast.currency,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(16.dp))
            }
            if (forecast.months.isEmpty()) {
                SenalCard {
                    SenalSectionTitle("No forecast yet")
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = forecast.note.ifBlank {
                            "Not enough history for a forecast yet. Add more months of transactions or FX rates."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = Muted,
                    )
                }
            } else {
                forecast.months.forEach { month ->
                    ForecastMonthCard(month, forecast.currency)
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun ForecastMonthCard(month: ForecastMonthDto, currency: String) {
    SenalCard {
        SenalSectionTitle(month.month)
        Spacer(Modifier.height(6.dp))
        SenalKeyValueRow(
            label = "Expected income",
            value = "+" + Money.format(month.expectedIncomeMinor, currency),
            valueColor = Positive,
        )
        SenalDivider()
        SenalKeyValueRow(
            label = "Expected expenses",
            value = "-" + Money.format(month.expectedExpensesMinor, currency),
            valueColor = Signal,
        )
        SenalDivider()
        SenalKeyValueRow(
            label = "Expected net",
            value = Money.signed(month.expectedNetMinor, currency),
            valueColor = if (month.expectedNetMinor >= 0) Positive else Signal,
        )
        if (month.upperMinor != 0L || month.lowerMinor != 0L) {
            SenalDivider()
            SenalKeyValueRow(
                label = "Range",
                value = Money.signed(month.lowerMinor, currency) + " … " +
                    Money.signed(month.upperMinor, currency),
                valueColor = Ink,
            )
        }
        month.renewals.forEach { renewal ->
            SenalDivider()
            SenalKeyValueRow(
                label = renewal.merchant + " · " + renewal.expectedDate,
                value = Money.format(renewal.amountMinor, currency),
            )
        }
    }
}
