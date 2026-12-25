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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.senalContentWidth
import com.artur282.fin.ui.theme.Muted

private data class MoreEntry(val id: String, val label: String, val detail: String)

private val PLANNING = listOf(
    MoreEntry(FeatureIds.BUDGETS, "Budgets", "Limits, status and monthly suggestions"),
    MoreEntry(FeatureIds.GOALS, "Goals · Savings plans", "Targets linked to an account balance"),
    MoreEntry(FeatureIds.SUBSCRIPTIONS, "Subscriptions", "Detected charges, confirm or ignore"),
    MoreEntry(FeatureIds.FORECAST, "Forecast", "Expected income and expenses"),
    MoreEntry(FeatureIds.PLAN, "Plan", "Allocation, projection, plan vs real, runway, reminders and investments"),
)

private val AI_ENTRIES = listOf(
    MoreEntry(FeatureIds.ASK, "AI Ask", "Ask questions over your ledger"),
    MoreEntry(FeatureIds.AI_PROVIDERS, "AI providers", "Keys, models and connection tests"),
    MoreEntry(FeatureIds.RECEIPTS, "Receipts · OCR", "Turn a receipt photo into a transaction"),
)

private val DATA_ENTRIES = listOf(
    MoreEntry(FeatureIds.IMPORTS, "Imports", "CSV mapping, preview and commit"),
    MoreEntry(FeatureIds.FRAMEWORK, "Framework", "Parse a financial framework .md and apply it to the ledger"),
    MoreEntry(FeatureIds.CATEGORIES, "Categories", "Create, rename, bucket or delete categories"),
)

@Composable
fun MoreScreen(local: Boolean, onOpenFeature: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .senalContentWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(title = "More", subtitle = "Planning, AI and data tools")
        Spacer(Modifier.height(16.dp))
        if (local) {
            SenalCard {
                SenalSectionTitle("Server features")
                Spacer(Modifier.height(6.dp))
                Text(
                    "Budgets, goals, subscriptions, forecast, plan, framework, AI, receipts and imports need a " +
                        "connected server. Connect to a server from Settings to use them.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Muted,
                )
            }
        } else {
            Section("Planning", PLANNING, onOpenFeature)
            Spacer(Modifier.height(12.dp))
            Section("AI", AI_ENTRIES, onOpenFeature)
            Spacer(Modifier.height(12.dp))
            Section("Data", DATA_ENTRIES, onOpenFeature)
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun Section(title: String, entries: List<MoreEntry>, onOpen: (String) -> Unit) {
    SenalCard {
        SenalSectionTitle(title)
        Spacer(Modifier.height(4.dp))
        entries.forEach { entry ->
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = entry.label,
                onClick = { onOpen(entry.id) },
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(2.dp))
            Text(entry.detail, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}
