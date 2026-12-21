package com.artur282.fin.ui.components

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Phone layouts fill the screen; wide/landscape layouts keep a readable
 * 720dp column (centered by the parent Box's TopCenter alignment).
 */
fun Modifier.senalContentWidth(): Modifier = this
    .fillMaxHeight()
    .widthIn(max = 720.dp)
    .fillMaxWidth()
