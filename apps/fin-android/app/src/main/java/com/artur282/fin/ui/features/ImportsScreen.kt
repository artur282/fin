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
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.Signal
import com.artur282.fin.ui.theme.WarningInk

private const val MAX_IMPORT_BYTES = 10 * 1024 * 1024
private const val PREVIEW_ROWS_SHOWN = 8

@Composable
fun ImportsScreen(viewModel: ImportsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var picker by remember { mutableStateOf(false) }
    var accountPicker by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    var pendingAction by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.busy) {
        if (!state.busy) pendingAction = null
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            var isPdf = false
            try {
                val name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                isPdf = name?.endsWith(".pdf", ignoreCase = true) == true ||
                    context.contentResolver.getType(uri) == "application/pdf"
                if (isPdf) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    if (bytes == null || bytes.isEmpty()) {
                        localError = "Could not read the selected PDF file"
                    } else if (bytes.size > MAX_IMPORT_BYTES) {
                        localError = "Import is larger than 10 MiB"
                    } else {
                        val pdfName = name?.let {
                            if (it.endsWith(".pdf", ignoreCase = true)) it else "$it.pdf"
                        } ?: "import.pdf"
                        localError = null
                        viewModel.setPdfFile(
                            pdfName,
                            Base64.encodeToString(bytes, Base64.NO_WRAP),
                        )
                    }
                } else {
                    val text = context.contentResolver.openInputStream(uri)?.use { stream ->
                        stream.bufferedReader(Charsets.UTF_8).readText()
                    }
                    if (text == null || text.isBlank()) {
                        localError = "Could not read the selected CSV file"
                    } else {
                        localError = null
                        viewModel.setFile(name ?: "import.csv", text)
                    }
                }
            } catch (e: Exception) {
                localError = e.message ?: if (isPdf) {
                    "Could not read the selected PDF file"
                } else {
                    "Could not read the selected CSV file"
                }
            }
        }
    }

    LaunchedEffect(Unit) { viewModel.load() }
    LaunchedEffect(picker) {
        if (picker) {
            picker = false
            launcher.launch(
                arrayOf(
                    "text/*",
                    "application/csv",
                    "application/vnd.ms-excel",
                    "application/pdf",
                ),
            )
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
            title = "Imports",
            subtitle = "CSV or PDF import with inferred mapping",
            onRefresh = viewModel::load,
            refreshing = state.loadingAccounts,
            onBack = onBack,
        )
        Spacer(Modifier.height(16.dp))
        state.error?.let { message ->
            SenalErrorCard(message = message, requestId = state.requestId, onRetry = viewModel::previewImport)
            Spacer(Modifier.height(12.dp))
        }
        localError?.let { message ->
            ImportsInlineError(message)
            Spacer(Modifier.height(8.dp))
        }
        state.validationError?.let { message ->
            ImportsInlineError(message)
            Spacer(Modifier.height(8.dp))
        }
        state.notice?.let { message ->
            Box(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
                FeatureMessage(message)
            }
            Spacer(Modifier.height(8.dp))
        }

        SenalCard {
            SenalSectionTitle("File and account")
            Spacer(Modifier.height(6.dp))
            SenalField(
                label = "File",
                value = state.filename.ifBlank { "No file selected" },
            )
            if (state.isPdf) {
                SenalDivider()
                SenalKeyValueRow(label = "Type", value = "PDF")
            }
            SenalDivider()
            val account = state.accounts.firstOrNull { it.id == state.accountId }
            SenalField(
                label = "Account",
                value = account?.let { it.name + " · " + it.currency } ?: "Select an account",
            )
            Spacer(Modifier.height(12.dp))
            SenalButton(
                text = "Choose CSV or PDF",
                onClick = { picker = true },
                enabled = !state.busy,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Choose account",
                onClick = { accountPicker = true },
                enabled = !state.busy && state.accounts.isNotEmpty(),
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
            if (state.loadingAccounts) {
                Spacer(Modifier.height(4.dp))
                SenalLoading("Loading accounts")
            } else if (state.accounts.isEmpty()) {
                Spacer(Modifier.height(4.dp))
                SenalEmptyState("No active accounts")
            }
        }
        Spacer(Modifier.height(16.dp))

        SenalButton(
            text = "Infer mapping",
            onClick = {
                pendingAction = "infer"
                viewModel.inferMapping()
            },
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.busy && pendingAction == "infer") {
            Spacer(Modifier.height(4.dp))
            SenalLoading("Inferring")
        }

        state.infer?.let { infer ->
            Spacer(Modifier.height(12.dp))
            SenalCard {
                SenalSectionTitle("Inferred mapping")
                Spacer(Modifier.height(6.dp))
                SenalKeyValueRow(label = "Delimiter", value = infer.mapping.delimiter)
                SenalDivider()
                SenalKeyValueRow(label = "Date column", value = infer.mapping.dateColumn)
                SenalDivider()
                SenalKeyValueRow(label = "Amount column", value = infer.mapping.amountColumn)
                infer.mapping.descriptionColumn?.let {
                    SenalDivider()
                    SenalKeyValueRow(label = "Description column", value = it)
                }
                infer.mapping.counterpartyColumn?.let {
                    SenalDivider()
                    SenalKeyValueRow(label = "Counterparty column", value = it)
                }
                SenalDivider()
                SenalKeyValueRow(label = "Date format", value = infer.mapping.dateFormat)
                SenalDivider()
                SenalKeyValueRow(
                    label = "Source",
                    value = infer.source + " · " + infer.confidence.toString() + "%",
                )
            }
            Spacer(Modifier.height(12.dp))
            SenalButton(
                text = "Preview import",
                onClick = {
                    pendingAction = "preview"
                    viewModel.previewImport()
                },
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth(),
            )
            if (state.busy && pendingAction == "preview") {
                Spacer(Modifier.height(4.dp))
                SenalLoading("Previewing")
            }
        }

        state.preview?.let { preview ->
            Spacer(Modifier.height(12.dp))
            SenalCard {
                SenalSectionTitle("Preview")
                Spacer(Modifier.height(6.dp))
                SenalKeyValueRow(label = "Rows OK", value = preview.rowsOk.toString())
                SenalDivider()
                SenalKeyValueRow(label = "Rows with errors", value = preview.rowsError.toString(), valueColor = if (preview.rowsError > 0) Signal else Ink)
                SenalDivider()
                SenalKeyValueRow(label = "Duplicates", value = preview.duplicates.toString())
                val fallbackCurrency = state.accounts.firstOrNull { it.id == state.accountId }?.currency.orEmpty()
                preview.rows.take(PREVIEW_ROWS_SHOWN).forEach { row ->
                    val summary = importPreviewRowSummary(row, fallbackCurrency)
                    SenalDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                            .semantics(mergeDescendants = true) {},
                    ) {
                        Text(
                            text = summary.title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ink,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (summary.detail.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = summary.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        SenalLabel(
                            text = summary.statusLabel,
                            color = when (summary.status) {
                                ImportPreviewRowStatus.Error -> Signal
                                ImportPreviewRowStatus.Duplicate -> WarningInk
                                ImportPreviewRowStatus.Ok -> Positive
                            },
                        )
                    }
                }
                if (preview.rows.size > PREVIEW_ROWS_SHOWN) {
                    SenalDivider()
                    Spacer(Modifier.height(4.dp))
                    FeatureHint("Showing first $PREVIEW_ROWS_SHOWN of ${preview.rows.size} rows")
                }
            }
            Spacer(Modifier.height(12.dp))
            SenalButton(
                text = "Commit import",
                onClick = {
                    pendingAction = "commit"
                    viewModel.commitImport()
                },
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth(),
            )
            if (state.busy && pendingAction == "commit") {
                Spacer(Modifier.height(4.dp))
                SenalLoading("Committing")
            }
        }

        state.commit?.let { commit ->
            Spacer(Modifier.height(12.dp))
            SenalCard {
                SenalSectionTitle("Committed")
                Spacer(Modifier.height(6.dp))
                SenalKeyValueRow(label = "Created", value = commit.created.toString())
                SenalDivider()
                SenalKeyValueRow(label = "Skipped", value = commit.skipped.toString())
                SenalDivider()
                SenalKeyValueRow(label = "Errors", value = commit.errors.toString(), valueColor = if (commit.errors > 0) Signal else Ink)
                SenalDivider()
                SenalKeyValueRow(label = "Status", value = commit.status)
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
private fun ImportsInlineError(message: String) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        color = Signal,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}
