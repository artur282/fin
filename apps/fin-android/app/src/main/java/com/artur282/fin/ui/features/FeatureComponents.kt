package com.artur282.fin.ui.features

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalDialog
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.Signal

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
        androidx.compose.foundation.layout.Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        ) {
            options.forEach { option ->
                SenalButton(
                    text = option.label,
                    onClick = { onSelect(option.value) },
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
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
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (isError) Signal else Positive,
    )
}

@Composable
fun FeatureHint(text: String) {
    Text(text = text, style = MaterialTheme.typography.bodySmall, color = Muted)
}
