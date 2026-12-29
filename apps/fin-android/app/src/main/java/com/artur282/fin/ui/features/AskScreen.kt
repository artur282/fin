package com.artur282.fin.ui.features

import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.data.api.AIProposedActionDto
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalLoading
import com.artur282.fin.ui.components.SenalMicroButton
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.components.senalContentWidth
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.Signal

private const val MAX_ATTACHMENT_BYTES = 5 * 1024 * 1024

@Composable
fun AskScreen(viewModel: AskViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var localError by remember { mutableStateOf<String?>(null) }
    var pickerMime by remember { mutableStateOf<String?>(null) }
    val pickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes == null || bytes.isEmpty()) {
                    localError = "Could not read the selected file"
                } else if (bytes.size > MAX_ATTACHMENT_BYTES) {
                    localError = "Attachment is larger than 5 MiB"
                } else {
                    val resolvedType = context.contentResolver.getType(uri)
                        ?.replace("image/jpg", "image/jpeg")
                    val name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                        ?: "attachment"
                    val fallbackType = when {
                        name.endsWith(".pdf", ignoreCase = true) -> "application/pdf"
                        name.endsWith(".png", ignoreCase = true) -> "image/png"
                        name.endsWith(".webp", ignoreCase = true) -> "image/webp"
                        else -> "image/jpeg"
                    }
                    localError = null
                    viewModel.addAttachment(
                        filename = name,
                        mediaType = resolvedType ?: fallbackType,
                        dataBase64 = Base64.encodeToString(bytes, Base64.NO_WRAP),
                    )
                }
            } catch (e: Exception) {
                localError = e.message ?: "Could not read the selected file"
            }
        }
    }
    LaunchedEffect(pickerMime) {
        val mime = pickerMime
        if (mime != null) {
            pickerMime = null
            pickerLauncher.launch(mime)
        }
    }

    val scrollState = rememberScrollState()
    LaunchedEffect(state.turns.size) {
        if (state.turns.isNotEmpty()) {
            // Let the new turn lay out before reading the scroll range.
            withFrameNanos { }
            if (scrollState.maxValue > 0) {
                scrollState.animateScrollTo(scrollState.maxValue)
            }
        }
    }

    Column(
        modifier = modifier
            .senalContentWidth()
            .imePadding()
            .navigationBarsPadding()
            .verticalScroll(scrollState)
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(
            title = "AI Ask",
            subtitle = "Chat over your ledger with attachments and drafts",
            onBack = onBack,
        )
        Spacer(Modifier.height(16.dp))

        if (state.turns.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                SenalMicroButton(
                    text = "New chat",
                    onClick = viewModel::newChat,
                    enabled = !state.asking,
                )
            }
            Spacer(Modifier.height(8.dp))
        }

        if (state.turns.isEmpty()) {
            AskEmptyState(onSuggestion = viewModel::onQuestionChange)
            Spacer(Modifier.height(12.dp))
        }

        state.turns.forEach { turn ->
            AskTurnCard(turn = turn, viewModel = viewModel)
            Spacer(Modifier.height(12.dp))
        }

        SenalCard {
            SenalSectionTitle("Message")
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Ask about your ledger or attach a receipt, invoice or transfer proof. " +
                    "Drafts are suggestions and only create records after you confirm them.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = state.question,
                onValueChange = viewModel::onQuestionChange,
                label = "Message",
                placeholder = "Register a $12 expense at Bodega today",
                enabled = !state.asking,
                modifier = Modifier.fillMaxWidth(),
            )
            state.validationError?.let { message ->
                Spacer(Modifier.height(6.dp))
                InlineError(message)
            }
            localError?.let { message ->
                Spacer(Modifier.height(6.dp))
                InlineError(message)
            }
            if (state.attachments.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                SenalLabel("Attachments (" + state.attachments.size + "/4)", color = Muted)
                state.attachments.forEachIndexed { index, attachment ->
                    Spacer(Modifier.height(4.dp))
                    AttachmentRow(
                        filename = attachment.filename,
                        enabled = !state.asking,
                        onRemove = { viewModel.removeAttachment(index) },
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Up to 4 images or PDFs, 5 MiB each.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SenalButton(
                    text = "Attach image",
                    onClick = { pickerMime = "image/*" },
                    enabled = !state.asking && state.attachments.size < 4,
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.weight(1f),
                )
                SenalButton(
                    text = "Attach PDF",
                    onClick = { pickerMime = "application/pdf" },
                    enabled = !state.asking && state.attachments.size < 4,
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(12.dp))
            SenalButton(
                text = if (state.asking) "Sending" else "Send",
                onClick = viewModel::ask,
                enabled = canSubmit(state.question, state.asking, state.attachments.isNotEmpty()),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun AskEmptyState(onSuggestion: (String) -> Unit) {
    SenalCard {
        SenalSectionTitle("Try asking")
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Ask about your spending, budgets or upcoming bills.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            askSuggestions.forEach { suggestion ->
                SenalButton(
                    text = suggestion,
                    onClick = { onSuggestion(suggestion) },
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun InlineError(message: String) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        color = Signal,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun AttachmentRow(filename: String, enabled: Boolean, onRemove: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Paper)
            .border(2.dp, Ink)
            .padding(start = 12.dp, end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = filename,
            style = MaterialTheme.typography.bodySmall,
            color = Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        SenalMicroButton(
            text = "Remove",
            onClick = onRemove,
            enabled = enabled,
        )
    }
}

@Composable
private fun AskTurnCard(turn: AskTurn, viewModel: AskViewModel) {
    SenalCard(background = LightGray) {
        SenalLabel("You", color = Muted)
        if (turn.question.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(text = turn.question, style = MaterialTheme.typography.bodyMedium, color = Ink)
        }
        turn.attachments.forEach { attachment ->
            Spacer(Modifier.height(4.dp))
            SenalLabel("Attachment: " + attachment.filename, color = Muted)
        }
        if (turn.pending) {
            Spacer(Modifier.height(4.dp))
            SenalLoading("Asking")
        }
    }
    turn.error?.let { message ->
        Spacer(Modifier.height(8.dp))
        SenalErrorCard(message = message, requestId = turn.requestId)
    }
    turn.answer?.let { result ->
        Spacer(Modifier.height(8.dp))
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
            SenalDivider()
            Spacer(Modifier.height(10.dp))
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
        if (turn.drafts.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            turn.drafts.forEachIndexed { index, draft ->
                DraftCard(
                    draft = draft,
                    onConfirm = { viewModel.confirmDraft(turn.id, index) },
                    onDismiss = { viewModel.dismissDraft(turn.id, index) },
                )
                if (index < turn.drafts.lastIndex) Spacer(Modifier.height(8.dp))
            }
        }
        if (result.citedTransactions.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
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
}

@Composable
private fun DraftCard(
    draft: AskDraftState,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val action = draft.action
    SenalCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(Modifier.weight(1f)) {
                SenalSectionTitle(draftTitle(action))
            }
            SenalLabel(
                if (draft.confirmed) "CONFIRMED" else if (draft.dismissed) "DISMISSED" else "DRAFT",
                color = if (draft.confirmed) Positive else Muted,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = action.amountFormatted.ifBlank { Money.signed(action.amountMinor, action.currency) },
            style = MaterialTheme.typography.titleLarge,
            color = Ink,
        )
        Spacer(Modifier.height(8.dp))
        action.accountName?.takeIf { it.isNotBlank() }?.let {
            SenalKeyValueRow(label = "Account", value = it)
            SenalDivider()
        }
        action.date?.takeIf { it.isNotBlank() }?.let {
            SenalKeyValueRow(label = "Date", value = it)
            SenalDivider()
        }
        action.categoryName?.takeIf { it.isNotBlank() }?.let {
            SenalKeyValueRow(label = "Category", value = it)
            SenalDivider()
        }
        if (action.kind == "create_planned_event") {
            SenalKeyValueRow(
                label = "Recurrence",
                value = action.recurrence.ifBlank { "none" },
            )
            SenalDivider()
        }
        if (action.kind == "create_subscription") {
            SenalKeyValueRow(
                label = "Cadence",
                value = action.recurrence.ifBlank { "monthly" },
            )
            SenalDivider()
        }
        if (action.kind == "create_budget") {
            SenalKeyValueRow(
                label = "Period",
                value = action.period?.ifBlank { "month" } ?: "month",
            )
            SenalDivider()
        }
        val detail = when (action.kind) {
            "create_planned_event", "create_subscription", "create_goal", "create_budget" ->
                action.name ?: action.counterparty ?: action.notes
            else -> action.counterparty ?: action.description ?: action.notes
        }
        detail?.takeIf { it.isNotBlank() }?.let {
            SenalKeyValueRow(label = "Detail", value = it)
            SenalDivider()
        }
        if (action.duplicateTransactions.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Possible duplicate already in your ledger",
                style = MaterialTheme.typography.bodySmall,
                color = Signal,
            )
            action.duplicateTransactions.forEach { duplicate ->
                Spacer(Modifier.height(2.dp))
                SenalLabel(
                    (duplicate.counterparty ?: duplicate.description ?: "Transaction") + " · " +
                        duplicate.date + " · " + Money.signed(duplicate.amountMinor, duplicate.currency),
                    color = Signal,
                )
            }
        }
        draft.error?.let { message ->
            Spacer(Modifier.height(6.dp))
            InlineError(message)
        }
        if (draft.confirmed) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = when (action.kind) {
                    "create_planned_event" -> "Scheduled."
                    "create_subscription" -> "Recurring item saved."
                    "create_goal" -> "Goal created."
                    "create_budget" -> "Budget created."
                    else -> "Registered."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = Positive,
            )
        } else if (draft.dismissed) {
            Spacer(Modifier.height(8.dp))
            SenalLabel("Dismissed", color = Muted)
        } else {
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SenalButton(
                    text = if (draft.confirming) "Saving" else "Confirm",
                    onClick = onConfirm,
                    enabled = !draft.confirming,
                    modifier = Modifier.weight(1f),
                )
                SenalButton(
                    text = "Dismiss",
                    onClick = onDismiss,
                    enabled = !draft.confirming,
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private fun draftTitle(action: AIProposedActionDto): String {
    val recurring = action.kind == "create_planned_event" && action.recurrence != "none"
    return when {
        recurring -> "Recurring " + action.direction + " draft"
        action.kind == "create_planned_event" -> "Planned " + action.direction + " draft"
        action.kind == "create_subscription" -> "Recurring " + action.direction + " draft"
        action.kind == "create_goal" -> "Savings goal draft"
        action.kind == "create_budget" -> "Budget draft"
        action.direction == "income" -> "Income draft"
        else -> "Expense draft"
    }
}
