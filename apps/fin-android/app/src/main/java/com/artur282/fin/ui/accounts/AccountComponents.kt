package com.artur282.fin.ui.accounts

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import com.artur282.fin.ui.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.artur282.fin.data.ACCOUNT_TYPES
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalMicroButton
import com.artur282.fin.ui.components.SenalSheet
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.minorUnitPreview
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.Signal

fun accountTypeLabel(type: String): String = when (type) {
    "checking" -> "Checking"
    "savings" -> "Savings"
    "cash" -> "Cash"
    "credit_card" -> "Credit card"
    "loan" -> "Loan"
    "other" -> "Other"
    else -> type.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

@Composable
internal fun AccountNoticeCard(text: String, error: Boolean = false, onDismiss: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RectangleShape,
        color = Paper,
        contentColor = Ink,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = BorderStroke(2.dp, if (error) Signal else Ink),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (error) Signal else Ink,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            SenalMicroButton(text = "Dismiss", onClick = onDismiss)
        }
    }
}

@Composable
internal fun AccountFormDialog(
    form: AccountFormState,
    onNameChange: (String) -> Unit,
    onTypeChange: (String) -> Unit,
    onCurrencyChange: (String) -> Unit,
    onInstitutionChange: (String) -> Unit,
    onOpeningBalanceChange: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    SenalSheet(
        title = if (form.id == null) "New account" else "Edit account",
        onDismiss = onDismiss,
    ) {
        SenalTextField(
            value = form.name,
            onValueChange = onNameChange,
            label = "Name",
            placeholder = "Checking",
            enabled = !form.saving,
        )
        Spacer(Modifier.height(12.dp))

        AccountChoiceField(
            label = "Type",
            value = accountTypeLabel(form.type),
            options = ACCOUNT_TYPES.map { it to accountTypeLabel(it) },
            onSelect = { selected -> selected?.let(onTypeChange) },
            enabled = !form.saving,
        )
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.currency,
            onValueChange = onCurrencyChange,
            label = "Currency (3-10 letters or digits)",
            placeholder = "USD, EUR or USDC",
            enabled = !form.saving,
        )
        Spacer(Modifier.height(4.dp))
        SenalLabel(
            "Defaults to your default currency; change it for this account. Each expense uses its account currency.",
            color = Muted,
        )
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.institution,
            onValueChange = onInstitutionChange,
            label = "Institution",
            placeholder = "Optional",
            enabled = !form.saving,
        )
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.openingBalance,
            onValueChange = onOpeningBalanceChange,
            label = "Opening balance (minor units)",
            placeholder = "0",
            enabled = !form.saving,
        )
        minorUnitPreview(form.openingBalance, form.currency, signed = false)?.let { preview ->
            Spacer(Modifier.height(4.dp))
            SenalLabel(preview, color = Muted)
        }

        form.error?.let { message ->
            Spacer(Modifier.height(12.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = Signal,
            )
        }

        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth()) {
            SenalButton(
                text = if (form.saving) "Saving" else "Save",
                onClick = onSave,
                enabled = !form.saving,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            SenalButton(
                text = "Cancel",
                onClick = onDismiss,
                enabled = !form.saving,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun AccountChoiceField(
    label: String,
    value: String,
    options: List<Pair<String?, String>>,
    onSelect: (String?) -> Unit,
    enabled: Boolean,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        SenalLabel(label)
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (enabled) Paper else LightGray)
                .border(2.dp, Ink)
                .heightIn(min = 48.dp)
                .clickable(enabled = enabled, role = Role.Button) { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 14.dp),
        ) {
            Text(value, style = MaterialTheme.typography.bodyLarge, color = Ink)
        }
        AnimatedVisibility(
            visible = expanded && enabled,
            enter = expandVertically(tween(180)) + fadeIn(tween(120)),
            exit = fadeOut(tween(90)),
        ) {
            Column(
                Modifier
                    .padding(top = 4.dp)
                    .fillMaxWidth()
                    .border(2.dp, Ink),
            ) {
                options.forEach { (id, text) ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(role = Role.Button) {
                                expanded = false
                                onSelect(id)
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(text, style = MaterialTheme.typography.bodyMedium, color = Ink)
                    }
                }
            }
        }
    }
}
