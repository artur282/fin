package com.artur282.fin.ui.moves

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalDialog
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalMicroButton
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
        ?.let { "${it.name} · ${it.currency}" }
        ?: "Select account"
    val categoryName = form.categoryId
        ?.let { id -> categories.firstOrNull { it.id == id }?.name }
        ?: "No category"
    val accountCurrency = accountsForCurrency.firstOrNull { it.id == form.accountId }
        ?.currency
        ?: selectedCurrency.ifBlank { "EUR" }

    SenalDialog(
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
            options = accountsForCurrency.map { it.id to "${it.name} · ${it.currency}" },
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
                .clickable(enabled = enabled) { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 14.dp),
        ) {
            Text(value, style = MaterialTheme.typography.bodyLarge, color = Ink)
        }
        if (expanded && enabled) {
            Spacer(Modifier.height(4.dp))
            Column(Modifier.fillMaxWidth().border(2.dp, Ink)) {
                options.forEach { (id, text) ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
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
    val name = item.counterparty ?: item.description ?: "this move"
    val message = when {
        !showSync -> "Delete $name? This removes it from this device."
        item.unsyncedCreate ->
            "Delete $name? It has not reached the server, so it will be removed from this device."
        else -> "Delete $name? It stays in the outbox until the server confirms the delete."
    }
    SenalDialog(title = "Delete move", onDismiss = onDismiss) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = Ink,
        )
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth()) {
            SenalButton(
                text = "Delete",
                onClick = onConfirm,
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
