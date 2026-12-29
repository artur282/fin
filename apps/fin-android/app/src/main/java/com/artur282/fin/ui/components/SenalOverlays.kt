package com.artur282.fin.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Paper

// Señal overlay primitives.

/** Square Señal dialog; content scrolls inside a bounded height. */
@Composable
fun SenalDialog(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        SenalAppear(expand = false) {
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
}
