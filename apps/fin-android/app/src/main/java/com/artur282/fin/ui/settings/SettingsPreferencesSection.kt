package com.artur282.fin.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.Signal

/** Server-mode preferences card: interface language and default currency. */
@Composable
internal fun SettingsPreferencesSection(
    preferences: PreferencesViewModel,
    state: PreferencesUiState,
    onReplayOnboarding: () -> Unit,
) {
    SenalCard {
        SenalSectionTitle("Preferences")
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Language is used for AI answers; default currency is used for reports and " +
                "new accounts. It is never fixed: each account or expense can use another currency.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(12.dp))
        SettingsChoiceField(
            label = "Preferred language",
            value = if (state.language == "es") "Español" else "English",
            options = listOf("en" to "English", "es" to "Español"),
            onSelect = { value -> if (value != null) preferences.onLanguageChange(value) },
            enabled = !state.saving,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Used for the whole interface and AI answers.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(12.dp))
        SenalTextField(
            value = state.currency,
            onValueChange = preferences::onCurrencyChange,
            label = "Default currency",
            placeholder = "USD, EUR or USDC",
            enabled = !state.saving,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "3-10 character code. Only a default; each expense can use another currency.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        state.error?.let { message ->
            Spacer(Modifier.height(8.dp))
            Text(text = message, style = MaterialTheme.typography.bodyMedium, color = Signal)
        }
        state.notice?.let { message ->
            Spacer(Modifier.height(8.dp))
            Text(text = message, style = MaterialTheme.typography.bodyMedium, color = Positive)
        }
        Spacer(Modifier.height(12.dp))
        SenalButton(
            text = if (state.saving) "Saving" else "Save preferences",
            onClick = preferences::save,
            enabled = !state.saving,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        SenalButton(
            text = "Run setup tour",
            onClick = onReplayOnboarding,
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
