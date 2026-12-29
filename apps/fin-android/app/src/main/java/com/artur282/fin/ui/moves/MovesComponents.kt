package com.artur282.fin.ui.moves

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
import com.artur282.fin.ui.i18n.translateUiText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.ui.components.SenalAppear
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalDialog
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

// Shared by the Moves list and the move detail screen so both drive the same
// form and delete flows owned by MovesViewModel.

@Composable
internal fun NoticeCard(text: String, error: Boolean = false, onDismiss: () -> Unit) {
    SenalAppear {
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
}

@Composable
internal fun MoveFormDialog(
    form: MoveFormState,
    accounts: List<AccountEntity>,
    categories: List<CategoryEntity>,
    onAccountChange: (String) -> Unit,
    onCurrencyChange: (String) -> Unit,
    onDateChange: (String) -> Unit,
    onAmountChange: (String) -> Unit,
    onCategoryChange: (String?) -> Unit,
    onCounterpartyChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onNotesChange: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    val haptic = LocalHapticFeedback.current
    val selectableAccounts = accounts.filter { it.archivedAt == null || it.id == form.accountId }
    val currencies = selectableAccounts.map { it.currency }.distinct().sorted().let { list ->
        val selected = form.currency.ifBlank {
            selectableAccounts.firstOrNull { it.id == form.accountId }?.currency.orEmpty()
        }
        if (selected.isNotBlank() && selected !in list) listOf(selected) + list else list
    }
    val selectedCurrency = form.currency.ifBlank {
        selectableAccounts.firstOrNull { it.id == form.accountId }?.currency.orEmpty()
    }
    val accountsForCurrency = selectableAccounts.filter { it.currency == selectedCurrency }
        .ifEmpty { selectableAccounts }
    val accountName = accountsForCurrency.firstOrNull { it.id == form.accountId }
        ?.let { "${translateUiText(it.name)} · ${it.currency}" }
        ?: "Select account"
    val categoryName = form.categoryId
        ?.let { id -> categories.firstOrNull { it.id == id }?.name }
        ?: "No category"
    val accountCurrency = accountsForCurrency.firstOrNull { it.id == form.accountId }
        ?.currency
        ?: selectedCurrency.ifBlank { "EUR" }

    SenalSheet(
        title = if (form.id == null) "New move" else "Edit move",
        onDismiss = onDismiss,
    ) {
        ChoiceField(
            label = "Currency",
            value = selectedCurrency.ifBlank { "Select currency" },
            options = currencies.map { it to it },
            onSelect = { value -> if (value != null) onCurrencyChange(value) },
            enabled = !form.saving && currencies.isNotEmpty(),
        )
        Spacer(Modifier.height(4.dp))
        SenalLabel(
            "Each expense can use any currency you hold; the account list matches it.",
            color = Muted,
        )
        Spacer(Modifier.height(12.dp))

        ChoiceField(
            label = "Account",
            value = accountName,
            options = accountsForCurrency.map { it.id to "${translateUiText(it.name)} · ${it.currency}" },
            onSelect = { id -> id?.let(onAccountChange) },
            enabled = !form.saving && accountsForCurrency.isNotEmpty(),
        )
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.date,
            onValueChange = onDateChange,
            label = "Date (YYYY-MM-DD)",
            placeholder = "2026-12-12",
            enabled = !form.saving,
        )
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.amount,
            onValueChange = onAmountChange,
            label = "Amount (minor units, signed)",
            placeholder = "-1250",
            keyboardType = KeyboardType.Text,
            enabled = !form.saving,
        )
        minorUnitPreview(form.amount, accountCurrency)?.let { preview ->
            Spacer(Modifier.height(4.dp))
            SenalLabel(preview, color = Muted)
        }
        Spacer(Modifier.height(12.dp))

        ChoiceField(
            label = "Category",
            value = categoryName,
            options = listOf(null to "No category") + categories.map { it.id to it.name },
            onSelect = onCategoryChange,
            enabled = !form.saving,
        )
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.counterparty,
            onValueChange = onCounterpartyChange,
            label = "Counterparty",
            placeholder = "Merchant or person",
            enabled = !form.saving,
        )
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.description,
            onValueChange = onDescriptionChange,
            label = "Description",
            placeholder = "What is this move?",
            enabled = !form.saving,
        )
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.notes,
            onValueChange = onNotesChange,
            label = "Notes",
            placeholder = "Optional",
            enabled = !form.saving,
        )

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
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                    onSave()
                },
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
        if (onDelete != null) {
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Delete move",
                onClick = onDelete,
                enabled = !form.saving,
                variant = SenalButtonVariant.Danger,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun TransferBadge() {
    Box(
        modifier = Modifier
            .border(2.dp, Signal)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = "TRANSFER",
            style = MaterialTheme.typography.labelSmall,
            color = Signal,
        )
    }
}

@Composable
internal fun TransferFormDialog(
    form: TransferForm,
    accounts: List<AccountEntity>,
    onFromAccountChange: (String) -> Unit,
    onToAccountChange: (String) -> Unit,
    onDateChange: (String) -> Unit,
    onAmountChange: (String) -> Unit,
    onToAmountChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onNotesChange: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val activeAccounts = accounts.filter { it.archivedAt == null }
    val fromAccount = activeAccounts.firstOrNull { it.id == form.fromAccountId }
    val toAccount = activeAccounts.firstOrNull { it.id == form.toAccountId }
    val fromName = fromAccount?.let { "${translateUiText(it.name)} · ${it.currency}" } ?: "Select account"
    val toName = toAccount?.let { "${translateUiText(it.name)} · ${it.currency}" } ?: "Select account"
    val fromCurrency = fromAccount?.currency ?: "EUR"
    val toCurrency = toAccount?.currency ?: fromCurrency
    val crossCurrency = fromAccount != null && toAccount != null &&
        fromAccount.currency != toAccount.currency

    SenalSheet(title = "New transfer", onDismiss = onDismiss) {
        if (activeAccounts.size < 2) {
            Text(
                text = "Create a second account to transfer between accounts.",
                style = MaterialTheme.typography.bodyMedium,
                color = Signal,
            )
            Spacer(Modifier.height(12.dp))
        }

        ChoiceField(
            label = "From account",
            value = fromName,
            options = activeAccounts.map { it.id to "${translateUiText(it.name)} · ${it.currency}" },
            onSelect = { id -> id?.let(onFromAccountChange) },
            enabled = !form.saving && activeAccounts.isNotEmpty(),
        )
        Spacer(Modifier.height(12.dp))

        ChoiceField(
            label = "To account",
            value = toName,
            options = activeAccounts.map { it.id to "${translateUiText(it.name)} · ${it.currency}" },
            onSelect = { id -> id?.let(onToAccountChange) },
            enabled = !form.saving && activeAccounts.isNotEmpty(),
        )
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.date,
            onValueChange = onDateChange,
            label = "Date (YYYY-MM-DD)",
            placeholder = "2026-12-12",
            enabled = !form.saving,
        )
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.amountRaw,
            onValueChange = onAmountChange,
            label = "Amount (minor units)",
            placeholder = "1000",
            keyboardType = KeyboardType.Number,
            enabled = !form.saving,
        )
        minorUnitPreview(form.amountRaw, fromCurrency, signed = false)?.let { preview ->
            Spacer(Modifier.height(4.dp))
            SenalLabel(preview, color = Muted)
        }
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.toAmountRaw,
            onValueChange = onToAmountChange,
            label = "To amount (optional, minor units)",
            placeholder = if (crossCurrency) "Required for $toCurrency" else "Same as amount",
            keyboardType = KeyboardType.Number,
            enabled = !form.saving,
        )
        if (crossCurrency) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Required when the accounts use different currencies.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
        }
        minorUnitPreview(form.toAmountRaw, toCurrency, signed = false)?.let { preview ->
            Spacer(Modifier.height(4.dp))
            SenalLabel(preview, color = Muted)
        }
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.description,
            onValueChange = onDescriptionChange,
            label = "Description",
            placeholder = "Optional",
            enabled = !form.saving,
        )
        Spacer(Modifier.height(12.dp))

        SenalTextField(
            value = form.notes,
            onValueChange = onNotesChange,
            label = "Notes",
            placeholder = "Optional",
            enabled = !form.saving,
        )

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
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                    onSave()
                },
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
internal fun ChoiceField(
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

@Composable
internal fun ConfirmDeleteDialog(
    item: MoveItem,
    showSync: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isTransfer = item.transferId != null
    val name = item.counterparty ?: item.description
        ?: if (isTransfer) "this transfer" else "this move"
    val haptic = LocalHapticFeedback.current
    val title = if (isTransfer) "Delete transfer" else "Delete move"
    val message = if (isTransfer) {
        "Delete transfer? Both linked transactions will be deleted."
    } else {
        when {
            !showSync -> "Delete $name? This removes it from this device."
            item.unsyncedCreate ->
                "Delete $name? It has not reached the server, so it will be removed from this device."
            else -> "Delete $name? It stays in the outbox until the server confirms the delete."
        }
    }
    SenalDialog(title = title, onDismiss = onDismiss) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = Ink,
        )
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth()) {
            SenalButton(
                text = "Delete",
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                    onConfirm()
                },
                variant = SenalButtonVariant.Danger,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            SenalButton(
                text = "Cancel",
                onClick = onDismiss,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
