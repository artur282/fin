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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.components.senalContentWidth
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Signal

@Composable
fun AskScreen(viewModel: AskViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    Column(
        modifier = modifier
            .senalContentWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(
            title = "AI Ask",
            subtitle = "Questions over your ledger (read-only)",
            onBack = onBack,
        )
        Spacer(Modifier.height(16.dp))
        SenalCard {
            SenalSectionTitle("Ask")
            Spacer(Modifier.height(6.dp))
            Text(
                text = "AI answers are suggestions built from real ledger tools; citations show the " +
                    "transactions and aggregates used.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = state.question,
                onValueChange = viewModel::onQuestionChange,
                label = "Question",
                placeholder = "How much did I spend on groceries this month?",
                enabled = !state.asking,
                modifier = Modifier.fillMaxWidth(),
            )
            state.validationError?.let { message ->
                Spacer(Modifier.height(6.dp))
                Text(text = message, style = MaterialTheme.typography.bodySmall, color = Signal)
            }
            Spacer(Modifier.height(12.dp))
            SenalButton(
                text = if (state.asking) "Asking" else "Ask AI",
                onClick = viewModel::ask,
                enabled = !state.asking,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(12.dp))
        state.error?.let { message ->
            SenalErrorCard(message = message, requestId = state.requestId, onRetry = viewModel::ask)
            Spacer(Modifier.height(12.dp))
        }

        state.result?.let { result ->
            SenalCard {
                SenalLabel(
                    result.provider + " · " + result.model + " · " +
                        result.usage.totalTokens.toString() + " tokens",
                    color = Muted,
                )
                if (result.insufficientData) {
                    Spacer(Modifier.height(8.dp))
                    SenalLabel("INSUFFICIENT DATA", color = Signal)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = result.answer,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink,
                )
                if (result.contextSummary.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    SenalLabel("Context", color = Muted)
                    Spacer(Modifier.height(2.dp))
                    FeatureHint(result.contextSummary)
                }
                if (result.toolsUsed.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    SenalLabel("Tools used: " + result.toolsUsed.joinToString(", "), color = Muted)
                }
                if (result.citations.aggregateIds.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    SenalLabel(
                        "Cited aggregates: " + result.citations.aggregateIds.joinToString(", "),
                        color = Muted,
                    )
                }
            }
            if (result.citedTransactions.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                SenalCard {
                    SenalSectionTitle("Cited transactions")
                    Spacer(Modifier.height(4.dp))
                    SenalDivider()
                    result.citedTransactions.forEachIndexed { index, tx ->
                        if (index > 0) SenalDivider()
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                            Row(Modifier.fillMaxWidth()) {
                                Text(
                                    text = tx.counterparty ?: tx.description ?: "Transaction",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Ink,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = Money.signed(tx.amountMinor, tx.currency),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (tx.amountMinor < 0) Signal else Ink,
                                )
                            }
                            Spacer(Modifier.height(2.dp))
                            SenalLabel(
                                tx.date + (tx.description?.takeIf { it.isNotBlank() }?.let { " · " + it } ?: ""),
                                color = Muted,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}
