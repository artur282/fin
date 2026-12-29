package com.artur282.fin.ui.features

import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalEmptyState
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalField
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalLoading
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.senalContentWidth
import com.artur282.fin.ui.moves.ChoiceField
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Signal

@Composable
fun ReceiptsScreen(viewModel: ReceiptsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var imagePicker by remember { mutableStateOf(false) }
    var accountPicker by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    val pickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes == null || bytes.isEmpty()) {
                    localError = "Could not read the selected image"
                } else {
                    localError = null
                    viewModel.analyze(Base64.encodeToString(bytes, Base64.NO_WRAP))
                }
            } catch (e: Exception) {
                localError = e.message ?: "Could not read the selected image"
            }
        }
    }

    LaunchedEffect(Unit) { viewModel.load() }
    LaunchedEffect(imagePicker) {
        if (imagePicker) {
            imagePicker = false
            pickerLauncher.launch("image/*")
        }
    }

    Column(
        modifier = modifier
            .senalContentWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(
            title = "Receipts · OCR",
            subtitle = "Turn a receipt photo into a transaction",
            onRefresh = viewModel::load,
            refreshing = state.loadingAccounts,
            onBack = onBack,
        )
        Spacer(Modifier.height(16.dp))
        state.error?.let { message ->
            SenalErrorCard(message = message, requestId = state.requestId, onRetry = viewModel::load)
            Spacer(Modifier.height(12.dp))
        }
        localError?.let { message ->
            ReceiptsInlineError(message)
            Spacer(Modifier.height(8.dp))
        }
        state.validationError?.let { message ->
            ReceiptsInlineError(message)
            Spacer(Modifier.height(8.dp))
        }
        state.notice?.let { message ->
            Box(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
                FeatureMessage(message)
            }
            Spacer(Modifier.height(8.dp))
        }
        SenalCard {
            SenalSectionTitle("Receipt image")
            Spacer(Modifier.height(6.dp))
            FeatureHint("Images only (JPEG, PNG or WebP). The server extracts merchant, date and total.")
            Spacer(Modifier.height(12.dp))
            SenalButton(
                text = "Choose receipt image",
                onClick = { imagePicker = true },
                enabled = !state.analyzing,
                modifier = Modifier.fillMaxWidth(),
            )
            if (state.analyzing) {
                Spacer(Modifier.height(4.dp))
                SenalLoading("Reading receipt")
            }
        }
        Spacer(Modifier.height(16.dp))

        state.result?.let { result ->
            SenalCard {
                SenalSectionTitle("Detected receipt")
                Spacer(Modifier.height(6.dp))
                SenalField(label = "Merchant", value = result.merchant.ifBlank { "—" })
                SenalDivider()
                SenalKeyValueRow(label = "Date", value = result.date.ifBlank { "—" })
                SenalDivider()
                SenalKeyValueRow(
                    label = "Amount",
                    value = Money.format(result.amountMinor, result.currency),
                )
                SenalDivider()
                SenalKeyValueRow(
                    label = "Type",
                    value = if (state.direction == "income") "Income" else "Expense",
                )
                SenalDivider()
                SenalKeyValueRow(label = "Provider", value = result.provider + " · " + result.model)
                if (result.suggestedCategoryName != null) {
                    SenalDivider()
                    SenalField(
                        label = "Suggested category",
                        value = result.suggestedCategoryName + " (" +
                            result.suggestedCategorySource + ", " +
                            result.suggestedCategoryConfidence.toString() + "%)",
                    )
                }
            }
            if (result.duplicateTransactions.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                SenalCard {
                    SenalSectionTitle("Possible duplicate")
                    Spacer(Modifier.height(4.dp))
                    result.duplicateTransactions.forEachIndexed { index, duplicate ->
                        if (index > 0) Spacer(Modifier.height(4.dp))
                        Column(
                            modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                        ) {
                            SenalLabel(
                                (duplicate.counterparty ?: duplicate.description ?: "Transaction") + " · " +
                                    duplicate.date + " · " +
                                    Money.signed(duplicate.amountMinor, duplicate.currency),
                                color = Signal,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            SenalCard {
                SenalSectionTitle("Account")
                Spacer(Modifier.height(6.dp))
                ChoiceField(
                    label = "Type",
                    value = if (state.direction == "income") "Income" else "Expense",
                    options = listOf("expense" to "Expense", "income" to "Income"),
                    onSelect = { value -> if (value != null) viewModel.setDirection(value) },
                    enabled = !state.creating,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Expenses are saved as negative amounts; income is saved as a positive amount.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
                Spacer(Modifier.height(12.dp))
                val selected = state.accounts.firstOrNull { it.id == state.accountId }
                SenalButton(
                    text = selected?.let { it.name + " · " + it.currency } ?: "Select an account",
                    onClick = { accountPicker = true },
                    enabled = state.accounts.isNotEmpty() && !state.creating,
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                when {
                    state.loadingAccounts -> SenalLoading("Loading accounts")
                    state.accounts.isEmpty() -> SenalEmptyState("No active accounts")
                    else -> SenalLabel(state.accounts.size.toString() + " active accounts", color = Muted)
                }
                Spacer(Modifier.height(12.dp))
                SenalButton(
                    text = if (state.created) "Transaction created" else "Create transaction",
                    onClick = viewModel::createTransaction,
                    enabled = !state.creating && !state.created,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (state.creating) {
                    Spacer(Modifier.height(4.dp))
                    SenalLoading("Creating")
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }

    if (accountPicker && state.accounts.isNotEmpty()) {
        PickerDialog(
            title = "Account",
            options = state.accounts.map { PickerOption(it.id, it.name + " · " + it.currency) },
            onSelect = { value ->
                if (value != null) viewModel.selectAccount(value)
                accountPicker = false
            },
            onDismiss = { accountPicker = false },
        )
    }
}

@Composable
private fun ReceiptsInlineError(message: String) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        color = Signal,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}
