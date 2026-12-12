package com.artur282.fin.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.artur282.fin.ui.FinTab
import com.artur282.fin.ui.theme.Gray
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.SenalNumber
import com.artur282.fin.ui.theme.Signal
import java.util.Locale

// Señal primitives: square, bordered, flat. No elevation anywhere, so callers
// cannot accidentally reintroduce Material shadows.

private fun String.upper(): String = uppercase(Locale.ROOT)

@Composable
fun SenalPageHeader(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    onRefresh: (() -> Unit)? = null,
    refreshing: Boolean = false,
    onBack: (() -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth()) {
        if (onBack != null) {
            SenalMicroButton(text = "Back", onClick = onBack)
            Spacer(Modifier.height(10.dp))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title.upper(),
                style = MaterialTheme.typography.displayLarge,
                color = Ink,
                modifier = Modifier.weight(1f),
            )
            if (onRefresh != null) {
                SenalMicroButton(
                    text = if (refreshing) "Loading" else "Refresh",
                    onClick = onRefresh,
                    enabled = !refreshing,
                )
            }
        }
        if (subtitle != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle.upper(),
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
            )
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(2.dp).background(Ink))
    }
}

@Composable
fun SenalCard(
    modifier: Modifier = Modifier,
    background: Color = Paper,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RectangleShape,
        color = background,
        contentColor = Ink,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = BorderStroke(2.dp, Ink),
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

@Composable
fun SenalLabel(text: String, color: Color = Muted) {
    Text(text = text.upper(), style = MaterialTheme.typography.labelSmall, color = color)
}

@Composable
fun SenalSectionTitle(text: String, color: Color = Ink) {
    Text(text = text.upper(), style = MaterialTheme.typography.headlineMedium, color = color)
}

@Composable
fun SenalDivider(color: Color = LightGray) {
    Box(Modifier.fillMaxWidth().height(1.dp).background(color))
}

/** Label on the left, value on the right. Values wrap instead of clipping. */
@Composable
fun SenalKeyValueRow(
    label: String,
    value: String,
    valueColor: Color = Ink,
    valueStyle: TextStyle? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label.upper(),
            style = MaterialTheme.typography.labelSmall,
            color = Muted,
            modifier = Modifier.padding(end = 12.dp),
        )
        Text(
            text = value,
            style = valueStyle ?: MaterialTheme.typography.bodyLarge,
            color = valueColor,
        )
    }
}

/** Stacked label/value, used when the value is long (emails, URLs, notes). */
@Composable
fun SenalField(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        SenalLabel(label)
        Spacer(Modifier.height(4.dp))
        Text(text = value, style = MaterialTheme.typography.bodyLarge, color = Ink)
    }
}

enum class SenalButtonVariant { Primary, Secondary, Danger }

@Composable
fun SenalButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    variant: SenalButtonVariant = SenalButtonVariant.Primary,
) {
    val container = when (variant) {
        SenalButtonVariant.Primary -> Signal
        SenalButtonVariant.Secondary -> Paper
        SenalButtonVariant.Danger -> Ink
    }
    val contentColor = when (variant) {
        SenalButtonVariant.Primary -> Paper
        SenalButtonVariant.Secondary -> Ink
        SenalButtonVariant.Danger -> Paper
    }
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        shape = RectangleShape,
        border = BorderStroke(2.dp, Ink),
        colors = ButtonDefaults.buttonColors(
            containerColor = container,
            contentColor = contentColor,
            disabledContainerColor = LightGray,
            disabledContentColor = Gray,
        ),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            focusedElevation = 0.dp,
            hoveredElevation = 0.dp,
            disabledElevation = 0.dp,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(text = text.upper(), style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
fun SenalMicroButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(
        modifier = modifier
            .background(if (enabled) Paper else LightGray)
            .border(2.dp, Ink)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(
            text = text.upper(),
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) Ink else Gray,
        )
    }
}

@Composable
fun SenalTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    enabled: Boolean = true,
    isPassword: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    onSubmit: (() -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth()) {
        SenalLabel(label)
        Spacer(Modifier.height(6.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = Ink),
            cursorBrush = SolidColor(Signal),
            visualTransformation = if (isPassword) {
                PasswordVisualTransformation()
            } else {
                VisualTransformation.None
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = keyboardType,
                imeAction = imeAction,
            ),
            keyboardActions = KeyboardActions(
                onDone = { onSubmit?.invoke() },
                onSend = { onSubmit?.invoke() },
            ),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { innerTextField ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (enabled) Paper else LightGray)
                        .border(2.dp, Ink)
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty() && placeholder != null) {
                        Text(
                            text = placeholder,
                            style = MaterialTheme.typography.bodyLarge,
                            color = Gray,
                        )
                    }
                    innerTextField()
                }
            },
        )
    }
}

@Composable
fun SenalErrorCard(
    message: String,
    modifier: Modifier = Modifier,
    requestId: String? = null,
    onRetry: (() -> Unit)? = null,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RectangleShape,
        color = Paper,
        contentColor = Signal,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = BorderStroke(2.dp, Signal),
    ) {
        Column(Modifier.padding(16.dp)) {
            SenalLabel("Error", color = Signal)
            Spacer(Modifier.height(6.dp))
            Text(text = message, style = MaterialTheme.typography.bodyMedium, color = Signal)
            if (!requestId.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "REF $requestId",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
            }
            if (onRetry != null) {
                Spacer(Modifier.height(12.dp))
                SenalButton(
                    text = "Retry",
                    onClick = onRetry,
                    variant = SenalButtonVariant.Secondary,
                )
            }
        }
    }
}

/** Square Señal dialog; content scrolls inside a bounded height. */
@Composable
fun SenalDialog(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RectangleShape,
            color = Paper,
            contentColor = Ink,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            border = BorderStroke(2.dp, Ink),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
            ) {
                SenalSectionTitle(title)
                Spacer(Modifier.height(12.dp))
                content()
            }
        }
    }
}

@Composable
fun SenalLoading(text: String = "Loading", modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(16.dp),
            color = Ink,
            strokeWidth = 2.dp,
        )
        Spacer(Modifier.width(10.dp))
        SenalLabel(text)
    }
}

@Composable
fun SenalMoney(
    text: String,
    color: Color = Ink,
    modifier: Modifier = Modifier,
    style: TextStyle = SenalNumber,
) {
    Text(text = text, style = style, color = color, modifier = modifier)
}

@Composable
fun SenalEmptyState(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.upper(),
        style = MaterialTheme.typography.labelSmall,
        color = Muted,
        textAlign = TextAlign.Start,
        modifier = modifier.fillMaxWidth().padding(vertical = 10.dp),
    )
}

@Composable
fun SenalBottomBar(
    selected: FinTab,
    onSelect: (FinTab) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Ink)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .height(60.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FinTab.entries.forEach { tab ->
            val isSelected = tab == selected
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable { onSelect(tab) },
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = tab.label.upper(),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isSelected) Paper else Gray,
                )
                Spacer(Modifier.height(4.dp))
                Box(
                    Modifier
                        .width(18.dp)
                        .height(2.dp)
                        .background(if (isSelected) Signal else Color.Transparent),
                )
            }
        }
    }
}
