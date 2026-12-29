package com.artur282.fin.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.clearAndSetSemantics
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

/**
 * Square Señal bottom sheet for creation and editing flows. Slides in from the
 * bottom, can be swiped or dismissed down, and keeps the same 16 dp padding,
 * scrollable content and ink framing as [SenalDialog] without rounding.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SenalSheet(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RectangleShape,
        containerColor = Paper,
        contentColor = Ink,
        tonalElevation = 0.dp,
        scrimColor = Ink.copy(alpha = 0.5f),
        dragHandle = { SenalSheetHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
        ) {
            SenalSectionTitle(title)
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun SenalSheetHandle() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics {},
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().height(2.dp).background(Ink))
        Box(
            modifier = Modifier.padding(top = 10.dp, bottom = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .width(40.dp)
                    .height(4.dp)
                    .background(Ink),
            )
        }
    }
}
