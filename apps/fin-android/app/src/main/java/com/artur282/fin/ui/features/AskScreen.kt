package com.artur282.fin.ui.features

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.data.api.AIProposedActionDto
import java.io.File
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDialog
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalInlineError
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalMicroButton
import com.artur282.fin.ui.components.SenalSectionHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalTypingIndicator
import com.artur282.fin.ui.components.senalContentWidth
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.i18n.translateUiText
import com.artur282.fin.ui.theme.FinTheme
import com.artur282.fin.ui.theme.Gray
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.Signal

@Composable
fun AskScreen(
    viewModel: AskViewModel,
    onBack: (() -> Unit)? = null,
    onOpenProviders: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var localError by remember { mutableStateOf<String?>(null) }
    var pickerTypes by remember { mutableStateOf<List<String>?>(null) }
    var showAttachDialog by remember { mutableStateOf(false) }
    var pendingCameraFile by remember { mutableStateOf<File?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val file = pendingCameraFile
        pendingCameraFile = null
        if (success && file != null) {
            try {
                val raw = file.readBytes()
                if (raw.isEmpty()) {
                    localError = "Could not read the photo"
                } else {
                    val bytes = cameraJpegBytes(raw)
                    if (bytes.size > MAX_ASK_ATTACHMENT_BYTES) {
                        localError = "Attachment is larger than 5 MiB"
                    } else {
                        localError = null
                        viewModel.addAttachment(
                            filename = file.name,
                            mediaType = "image/jpeg",
                            dataBase64 = Base64.encodeToString(bytes, Base64.NO_WRAP),
                        )
                    }
                }
            } catch (e: Exception) {
                localError = e.message ?: "Could not read the photo"
            } finally {
                file.delete()
            }
        } else {
            file?.delete()
        }
    }
    val pickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes == null || bytes.isEmpty()) {
                    localError = "Could not read the selected file"
                } else if (bytes.size > MAX_ASK_ATTACHMENT_BYTES) {
                    localError = "Attachment is larger than 5 MiB"
                } else {
                    val name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                        ?: "attachment"
                    localError = null
                    viewModel.addAttachment(
                        filename = name,
                        mediaType = attachmentMediaType(context.contentResolver.getType(uri), name),
                        dataBase64 = Base64.encodeToString(bytes, Base64.NO_WRAP),
                    )
                }
            } catch (e: Exception) {
                localError = e.message ?: "Could not read the selected file"
            }
        }
    }
    LaunchedEffect(pickerTypes) {
        val types = pickerTypes
        if (types != null) {
            pickerTypes = null
            pickerLauncher.launch(types.toTypedArray())
        }
    }

    val listState = rememberLazyListState()
    val lastTurn = state.turns.lastOrNull()
    LaunchedEffect(state.turns.size, lastTurn?.pending, lastTurn?.answer != null) {
        if (state.turns.isNotEmpty()) {
            listState.animateScrollToItem(state.turns.size)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .senalContentWidth()
            .imePadding()
            .background(Paper),
    ) {
        AskTopBar(
            hasTurns = state.turns.isNotEmpty(),
            asking = state.asking,
            onBack = onBack,
            onNewChat = viewModel::newChat,
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (state.turns.isEmpty()) {
                AskWelcome(
                    onSuggestion = { suggestion ->
                        viewModel.onQuestionChange(suggestion)
                        viewModel.ask()
                    },
                    onOpenProviders = onOpenProviders,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(state.turns, key = { it.id }) { turn ->
                        AskTurnItem(
                            turn = turn,
                            viewModel = viewModel,
                            modifier = Modifier.animateItem(),
                        )
                    }
                    item { Spacer(Modifier.height(4.dp)) }
                }
            }
        }
        AskComposer(
            question = state.question,
            attachments = state.attachments,
            asking = state.asking,
            validationError = state.validationError,
            localError = localError,
            onQuestionChange = viewModel::onQuestionChange,
            onRemoveAttachment = viewModel::removeAttachment,
            onAttachClick = {
                localError = null
                showAttachDialog = true
            },
            onCameraClick = {
                if (!state.asking && state.attachments.size < 4) {
                    localError = null
                    try {
                        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
                        val file = File(dir, cameraPhotoFilename(System.currentTimeMillis()))
                        val uri = FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            file,
                        )
                        pendingCameraFile = file
                        cameraLauncher.launch(uri)
                    } catch (e: Exception) {
                        pendingCameraFile?.delete()
                        pendingCameraFile = null
                        localError = "No camera available on this device"
                    }
                }
            },
            onSend = viewModel::ask,
        )
    }

    if (showAttachDialog) {
        SenalDialog(title = "Attach file", onDismiss = { showAttachDialog = false }) {
            Text(
                text = "Choose an image, a PDF or a text/Markdown file. Up to 4 files, 5 MiB each.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
            Spacer(Modifier.height(12.dp))
            SenalButton(
                text = "Image",
                onClick = {
                    showAttachDialog = false
                    pickerTypes = listOf("image/*")
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "PDF",
                onClick = {
                    showAttachDialog = false
                    pickerTypes = listOf("application/pdf")
                },
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Text / Markdown",
                onClick = {
                    showAttachDialog = false
                    pickerTypes = listOf("text/*")
                },
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Cancel",
                onClick = { showAttachDialog = false },
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun AskTopBar(
    hasTurns: Boolean,
    asking: Boolean,
    onBack: (() -> Unit)?,
    onNewChat: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().background(Paper)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                SenalMicroButton(text = "Back", onClick = onBack)
                Spacer(Modifier.width(8.dp))
            } else {
                AskMark(34.dp)
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Fin AI",
                    style = MaterialTheme.typography.titleLarge,
                    color = Ink,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "Your money, in conversation",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (hasTurns) {
                Spacer(Modifier.width(8.dp))
                SenalMicroButton(text = "New chat", onClick = onNewChat, enabled = !asking)
            }
        }
        Box(Modifier.fillMaxWidth().height(2.dp).background(Ink))
    }
}

@Composable
private fun AskMark(size: Dp) {
    Box(
        modifier = Modifier.size(size).background(Signal).border(2.dp, Ink),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "AI",
            style = if (size >= 48.dp) {
                MaterialTheme.typography.titleMedium
            } else {
                MaterialTheme.typography.labelLarge
            },
            color = Paper,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

@Composable
private fun AskWelcome(
    onSuggestion: (String) -> Unit,
    onOpenProviders: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 16.dp),
    ) {
        SenalCard(background = Ink, contentColor = Paper) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(Signal))
                Spacer(Modifier.width(8.dp))
                SenalLabel("Fin AI", color = Gray)
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = "Where should we start?",
                style = MaterialTheme.typography.displayLarge,
                color = Paper,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Ask anything about your money. Drafts only change your ledger after you confirm them.",
                style = MaterialTheme.typography.bodyMedium,
                color = LightGray,
            )
        }
        Spacer(Modifier.height(20.dp))
        SenalSectionHeader(title = "Try asking")
        Spacer(Modifier.height(10.dp))
        Column(
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            askSuggestions.forEach { suggestion ->
                AskSuggestionRow(text = suggestion, onClick = { onSuggestion(suggestion) })
            }
        }
        if (onOpenProviders != null) {
            Spacer(Modifier.height(16.dp))
            SenalMicroButton(text = "Configure AI providers", onClick = onOpenProviders)
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun AskSuggestionRow(text: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .background(Paper)
            .border(2.dp, Ink)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = Ink,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "›",
            style = MaterialTheme.typography.titleLarge,
            color = Signal,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

@Composable
private fun AskTurnItem(
    turn: AskTurn,
    viewModel: AskViewModel,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val hasUserContent = turn.question.isNotBlank() || turn.attachments.isNotEmpty()
        if (hasUserContent) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth(0.86f)
                        .background(Ink)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    if (turn.question.isNotBlank()) {
                        Text(text = turn.question, style = MaterialTheme.typography.bodyMedium, color = Paper)
                    }
                    turn.attachments.forEachIndexed { index, attachment ->
                        if (turn.question.isNotBlank() || index > 0) Spacer(Modifier.height(4.dp))
                        if (isImageAttachment(attachment.mediaType)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AttachmentThumbnail(attachment, 56.dp)
                                Spacer(Modifier.width(8.dp))
                                SenalLabel(attachment.filename, color = Gray)
                            }
                        } else {
                            SenalLabel("Attachment: " + attachment.filename, color = Gray)
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
            AskMark(28.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (turn.pending) {
                    SenalTypingIndicator("Thinking")
                }
                turn.error?.let { message ->
                    SenalErrorCard(message = message, requestId = turn.requestId)
                }
                turn.answer?.let { result ->
                    Column(Modifier.fillMaxWidth()) {
                        SenalLabel(
                            result.provider + " · " + result.model + " · " +
                                result.usage.totalTokens.toString() + " tokens",
                            color = Muted,
                        )
                        if (result.insufficientData) {
                            Spacer(Modifier.height(6.dp))
                            SenalLabel("INSUFFICIENT DATA", color = Signal)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = result.answer,
                            style = MaterialTheme.typography.bodyLarge,
                            color = Ink,
                        )
                        if (result.contextSummary.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            SenalLabel("Context", color = Muted)
                            Spacer(Modifier.height(2.dp))
                            FeatureHint(result.contextSummary)
                        }
                        if (result.toolsUsed.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            SenalLabel("Tools used: " + result.toolsUsed.joinToString(", "), color = Muted)
                        }
                        if (result.citations.aggregateIds.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            SenalLabel(
                                "Cited aggregates: " + result.citations.aggregateIds.joinToString(", "),
                                color = Muted,
                            )
                        }
                    }
                    if (turn.drafts.isNotEmpty()) {
                        turn.drafts.forEachIndexed { index, draft ->
                            DraftCard(
                                draft = draft,
                                onConfirm = { viewModel.confirmDraft(turn.id, index) },
                                onDismiss = { viewModel.dismissDraft(turn.id, index) },
                            )
                        }
                    }
                    if (result.citedTransactions.isNotEmpty()) {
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
                                        tx.date + (
                                            tx.description?.takeIf { it.isNotBlank() }
                                                ?.let { " · " + it } ?: ""
                                            ),
                                        color = Muted,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AskComposer(
    question: String,
    attachments: List<AskAttachment>,
    asking: Boolean,
    validationError: String?,
    localError: String?,
    onQuestionChange: (String) -> Unit,
    onRemoveAttachment: (Int) -> Unit,
    onAttachClick: () -> Unit,
    onCameraClick: () -> Unit,
    onSend: () -> Unit,
) {
    val sendEnabled = canSubmit(question, asking, attachments.isNotEmpty())
    val attachEnabled = !asking && attachments.size < 4
    val sendBackground by animateColorAsState(
        targetValue = if (sendEnabled) Signal else LightGray,
        animationSpec = tween(140),
        label = "sendBackground",
    )
    val sendContent by animateColorAsState(
        targetValue = if (sendEnabled) Paper else Muted,
        animationSpec = tween(140),
        label = "sendContent",
    )
    val attachBackground by animateColorAsState(
        targetValue = if (attachEnabled) Paper else LightGray,
        animationSpec = tween(140),
        label = "attachBackground",
    )
    val attachContent by animateColorAsState(
        targetValue = if (attachEnabled) Ink else Muted,
        animationSpec = tween(140),
        label = "attachContent",
    )
    val sendLabel = translateUiText("Send")
    val attachLabel = translateUiText("Attach file")
    val cameraLabel = translateUiText("Take photo")
    val messageLabel = translateUiText("Message")
    Column(Modifier.fillMaxWidth().background(Paper)) {
        Box(Modifier.fillMaxWidth().height(2.dp).background(Ink))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 8.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Paper)
                    .border(2.dp, Ink)
                    .padding(6.dp),
            ) {
                if (attachments.isNotEmpty()) {
                    attachments.forEachIndexed { index, attachment ->
                        AttachmentRow(
                            attachment = attachment,
                            enabled = !asking,
                            onRemove = { onRemoveAttachment(index) },
                        )
                        if (index < attachments.lastIndex) Spacer(Modifier.height(4.dp))
                    }
                    Spacer(Modifier.height(6.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .background(attachBackground)
                            .border(2.dp, Ink)
                            .clickable(
                                enabled = attachEnabled,
                                role = Role.Button,
                                onClick = onCameraClick,
                            )
                            .semantics { contentDescription = cameraLabel },
                        contentAlignment = Alignment.Center,
                    ) {
                        CameraGlyph(color = attachContent)
                    }
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .background(attachBackground)
                            .border(2.dp, Ink)
                            .clickable(
                                enabled = attachEnabled,
                                role = Role.Button,
                                onClick = onAttachClick,
                            )
                            .semantics { contentDescription = attachLabel },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "+",
                            style = MaterialTheme.typography.titleLarge,
                            color = attachContent,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    BasicTextField(
                        value = question,
                        onValueChange = onQuestionChange,
                        enabled = !asking,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp, max = 132.dp)
                            .semantics { contentDescription = messageLabel },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Ink),
                        cursorBrush = SolidColor(Signal),
                        maxLines = 5,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = { if (sendEnabled) onSend() },
                        ),
                        decorationBox = { innerTextField ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .background(if (asking) LightGray else Paper)
                                    .padding(horizontal = 10.dp, vertical = 12.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (question.isEmpty()) {
                                    Text(
                                        text = "Ask anything about your money",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = Muted,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                innerTextField()
                            }
                        },
                    )
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .background(sendBackground)
                            .border(2.dp, Ink)
                            .clickable(enabled = sendEnabled, role = Role.Button, onClick = onSend)
                            .semantics { contentDescription = sendLabel },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (asking) "…" else "↑",
                            style = MaterialTheme.typography.titleLarge,
                            color = sendContent,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                }
            }
            validationError?.let { message ->
                Spacer(Modifier.height(6.dp))
                SenalInlineError(message)
            }
            localError?.let { message ->
                Spacer(Modifier.height(6.dp))
                SenalInlineError(message)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Fin AI can make mistakes. Check important info before confirming drafts.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
        }
    }
}

@Composable
private fun CameraGlyph(color: Color) {
    Canvas(modifier = Modifier.size(22.dp)) {
        val stroke = Stroke(width = 2.dp.toPx())
        val bodyTop = size.height * 0.24f
        drawRect(
            color = color,
            topLeft = Offset(size.width * 0.06f, bodyTop),
            size = Size(size.width * 0.88f, size.height * 0.66f),
            style = stroke,
        )
        drawRect(
            color = color,
            topLeft = Offset(size.width * 0.34f, 0f),
            size = Size(size.width * 0.32f, bodyTop),
            style = stroke,
        )
        drawCircle(
            color = color,
            radius = size.minDimension * 0.15f,
            center = Offset(size.width * 0.5f, bodyTop + size.height * 0.33f),
            style = stroke,
        )
    }
}

@Composable
private fun AttachmentRow(attachment: AskAttachment, enabled: Boolean, onRemove: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Paper)
            .border(2.dp, Ink)
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isImageAttachment(attachment.mediaType)) {
            AttachmentThumbnail(attachment, 40.dp)
        }
        Text(
            text = attachment.filename,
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
private fun AttachmentThumbnail(attachment: AskAttachment, size: Dp) {
    val bitmap = remember(attachment.dataBase64) { decodeAttachmentThumbnail(attachment) }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = attachment.filename,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(size).border(1.dp, Ink),
        )
    }
}

private fun decodeAttachmentThumbnail(attachment: AskAttachment): ImageBitmap? {
    if (!isImageAttachment(attachment.mediaType)) return null
    return runCatching {
        val bytes = Base64.decode(attachment.dataBase64, Base64.DEFAULT)
        if (bytes.isEmpty()) return@runCatching null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        val maxEdge = 320
        while (
            bounds.outWidth / (sample * 2) >= maxEdge ||
            bounds.outHeight / (sample * 2) >= maxEdge
        ) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    }.getOrNull()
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
        if (action.kind != "create_category") {
            Text(
                text = action.amountFormatted.ifBlank { Money.signed(action.amountMinor, action.currency) },
                style = MaterialTheme.typography.titleLarge,
                color = Ink,
            )
        }
        Spacer(Modifier.height(8.dp))
        if (action.kind == "create_account") {
            SenalKeyValueRow(
                label = "Type",
                value = action.accountType?.takeIf { it.isNotBlank() } ?: "other",
            )
            SenalDivider()
            SenalKeyValueRow(label = "Currency", value = action.currency)
            SenalDivider()
            SenalKeyValueRow(label = "Opening balance", value = action.amountFormatted)
            SenalDivider()
        }
        if (action.kind == "create_category") {
            SenalKeyValueRow(
                label = "Kind",
                value = if (action.direction == "income") "Income" else "Expense",
            )
            SenalDivider()
            SenalKeyValueRow(
                label = "Bucket",
                value = action.bucket?.takeIf { it.isNotBlank() } ?: "None",
            )
            SenalDivider()
        }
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
            "create_planned_event", "create_subscription", "create_goal", "create_budget",
            "create_account", "create_category" ->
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
            SenalInlineError(message)
        }
        if (draft.confirmed) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = when (action.kind) {
                    "create_planned_event" -> "Scheduled."
                    "create_subscription" -> "Recurring item saved."
                    "create_goal" -> "Goal created."
                    "create_budget" -> "Budget created."
                    "create_account" -> "Account created."
                    "create_category" -> "Category created."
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
        action.kind == "create_account" -> "Account draft"
        action.kind == "create_category" -> "Category draft"
        recurring -> "Recurring " + action.direction + " draft"
        action.kind == "create_planned_event" -> "Planned " + action.direction + " draft"
        action.kind == "create_subscription" -> "Recurring " + action.direction + " draft"
        action.kind == "create_goal" -> "Savings goal draft"
        action.kind == "create_budget" -> "Budget draft"
        action.direction == "income" -> "Income draft"
        else -> "Expense draft"
    }
}

@Preview(name = "AI chat welcome", showBackground = true, widthDp = 360, heightDp = 720)
@Composable
private fun AskWelcomePreview() {
    FinTheme {
        Surface(color = Paper, contentColor = Ink) {
            Column(Modifier.fillMaxSize().background(Paper)) {
                AskTopBar(hasTurns = false, asking = false, onBack = null, onNewChat = {})
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    AskWelcome(
                        onSuggestion = {},
                        onOpenProviders = {},
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                AskComposer(
                    question = "",
                    attachments = emptyList(),
                    asking = false,
                    validationError = null,
                    localError = null,
                    onQuestionChange = {},
                    onRemoveAttachment = {},
                    onAttachClick = {},
                    onCameraClick = {},
                    onSend = {},
                )
            }
        }
    }
}

@Preview(name = "AI chat composer", showBackground = true, widthDp = 360)
@Composable
private fun AskComposerPreview() {
    FinTheme {
        Surface(color = Paper, contentColor = Ink) {
            AskComposer(
                question = "How much did I spend on coffee?",
                attachments = emptyList(),
                asking = false,
                validationError = null,
                localError = null,
                onQuestionChange = {},
                onRemoveAttachment = {},
                onAttachClick = {},
                onCameraClick = {},
                onSend = {},
            )
        }
    }
}
