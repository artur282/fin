package com.artur282.fin.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.Signal
import java.util.Locale

// Señal surfaces and typography primitives: square, bordered, flat. No
// elevation anywhere, so callers cannot accidentally reintroduce shadows.

private fun String.upper(): String = uppercase(Locale.ROOT)

@Composable
fun SenalCard(
    modifier: Modifier = Modifier,
    background: Color = Paper,
    contentColor: Color = Ink,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RectangleShape,
        color = background,
        contentColor = contentColor,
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
    Text(
        text = text.upper(),
        style = MaterialTheme.typography.headlineMedium,
        color = color,
        modifier = Modifier.semantics { heading() },
    )
}

/**
 * Editorial section header in Áurea's "Cabecera" tradition adapted to Señal:
 * a small signal square, the uppercase heading, a 1 dp hairline filling the
 * row and an optional trailing figure or count. Works on paper and on ink
 * cards through [color], [ruleColor] and [trailingColor].
 */
@Composable
fun SenalSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: String? = null,
    color: Color = Ink,
    ruleColor: Color = Ink,
    trailingColor: Color = Muted,
    marker: Boolean = true,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (marker) {
            Box(Modifier.size(8.dp).background(Signal))
            Spacer(Modifier.width(10.dp))
        }
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title.upper(),
                style = MaterialTheme.typography.headlineMedium,
                color = color,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.width(10.dp))
            Box(
                Modifier
                    .weight(1f)
                    .height(1.dp)
                    .background(ruleColor),
            )
        }
        if (!trailing.isNullOrBlank()) {
            Spacer(Modifier.width(10.dp))
            Text(
                text = trailing.upper(),
                style = MaterialTheme.typography.labelSmall,
                color = trailingColor,
            )
        }
    }
}

/** Square monogram plate used as the visual anchor of account, move and tool rows. */
@Composable
fun SenalMonogram(
    text: String,
    modifier: Modifier = Modifier,
    background: Color = LightGray,
    size: Dp = 40.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .background(background)
            .border(2.dp, Ink)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text.upper(),
            style = MaterialTheme.typography.labelSmall,
            color = Ink,
        )
    }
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
