package com.artur282.fin.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.i18n.translateUiText
import com.artur282.fin.ui.theme.Gray
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.Signal
import com.artur282.fin.ui.theme.SignalDark
import java.util.Locale

// Señal button primitives: square, bordered, flat.

private fun String.upper(): String = uppercase(Locale.ROOT)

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
    val pressedContainer = when (variant) {
        SenalButtonVariant.Primary -> SignalDark
        SenalButtonVariant.Secondary -> LightGray
        SenalButtonVariant.Danger -> Muted
    }
    val contentColor = when (variant) {
        SenalButtonVariant.Primary -> Paper
        SenalButtonVariant.Secondary -> Ink
        SenalButtonVariant.Danger -> Paper
    }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val animatedContainer by animateColorAsState(
        targetValue = if (pressed && enabled) pressedContainer else container,
        animationSpec = tween(120),
        label = "buttonContainer",
    )
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        shape = RectangleShape,
        border = BorderStroke(2.dp, Ink),
        colors = ButtonDefaults.buttonColors(
            containerColor = animatedContainer,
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
        interactionSource = interactionSource,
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
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val background by animateColorAsState(
        targetValue = if (enabled) (if (pressed) LightGray else Paper) else LightGray,
        animationSpec = tween(120),
        label = "microButtonBackground",
    )
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .background(background)
                .border(2.dp, Ink)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text(
                text = text.upper(),
                style = MaterialTheme.typography.labelSmall,
                color = if (enabled) Ink else Gray,
            )
        }
    }
}

/**
 * Square 48 dp glyph button for steppers and toolbars. The glyph is
 * decorative; [contentDescription] is the accessible name and is translated
 * before reaching semantics.
 */
@Composable
fun SenalIconButton(
    symbol: String,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val background by animateColorAsState(
        targetValue = when {
            !enabled -> LightGray
            pressed -> LightGray
            else -> Paper
        },
        animationSpec = tween(120),
        label = "iconButtonBackground",
    )
    val description = translateUiText(contentDescription)
    Box(
        modifier = modifier
            .size(48.dp)
            .background(background)
            .border(2.dp, if (enabled) Ink else Gray)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = symbol,
            style = MaterialTheme.typography.titleLarge,
            color = if (enabled) Ink else Gray,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}
