package com.artur282.fin.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.SenalNumber

// Señal money primitives.

@Composable
fun SenalMoney(
    text: String,
    color: Color = Ink,
    modifier: Modifier = Modifier,
    style: TextStyle = SenalNumber,
) {
    Text(text = text, style = style, color = color, modifier = modifier)
}
