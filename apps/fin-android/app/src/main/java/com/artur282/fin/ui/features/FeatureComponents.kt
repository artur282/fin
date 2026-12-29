package com.artur282.fin.ui.features

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalDialog
import com.artur282.fin.ui.components.SenalInlineError
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Positive

object FeatureIds {
    const val BUDGETS = "budgets"
    const val GOALS = "goals"
    const val SUBSCRIPTIONS = "subscriptions"
    const val FORECAST = "forecast"
    const val ASK = "ask"
    const val AI_PROVIDERS = "ai_providers"
    const val RECEIPTS = "receipts"
    const val IMPORTS = "imports"
    const val PLAN = "plan"
    const val FRAMEWORK = "framework"
    const val CATEGORIES = "categories"
}

data class PickerOption(val value: String?, val label: String)

@Composable
fun PickerDialog(
    title: String,
    options: List<PickerOption>,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    SenalDialog(title = title, onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    isTraversalGroup = true
                    collectionInfo = CollectionInfo(rowCount = options.size + 1, columnCount = 1)
                },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { option ->
                SenalButton(
                    text = option.label,
                    onClick = { onSelect(option.value) },
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SenalButton(
                text = "Cancel",
                onClick = onDismiss,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
fun FeatureMessage(text: String, isError: Boolean = false) {
    if (isError) {
        SenalInlineError(text)
    } else {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = Positive,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Composable
fun FeatureHint(text: String) {
    Text(text = text, style = MaterialTheme.typography.bodySmall, color = Muted)
}
