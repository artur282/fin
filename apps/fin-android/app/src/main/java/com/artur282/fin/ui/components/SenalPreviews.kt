package com.artur282.fin.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.artur282.fin.ui.FinTab
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.theme.FinTheme
import com.artur282.fin.ui.theme.Gray
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.SenalNumberLarge
import com.artur282.fin.ui.theme.Signal

// Catalogue of Compose previews for the Señal primitives. Each preview is
// wrapped in FinTheme so typography, colors and square shapes match the app.

@Composable
private fun SenalPreviewContainer(content: @Composable () -> Unit) {
    FinTheme {
        Surface(color = Paper, contentColor = Ink) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                content()
            }
        }
    }
}

@Preview(name = "Page header", showBackground = true, widthDp = 360)
@Composable
private fun SenalPageHeaderPreview() {
    SenalPreviewContainer {
        SenalPageHeader(
            title = "Accounts",
            subtitle = "Local ledger",
            onRefresh = {},
            onBack = {},
        )
    }
}

@Preview(name = "Card", showBackground = true, widthDp = 360)
@Composable
private fun SenalCardPreview() {
    SenalPreviewContainer {
        SenalCard {
            SenalLabel("Total balance")
            Spacer(Modifier.height(6.dp))
            SenalMoney("€1,250.00")
            Spacer(Modifier.height(12.dp))
            SenalDivider()
            Spacer(Modifier.height(8.dp))
            SenalKeyValueRow(label = "Currency", value = "EUR")
        }
    }
}

@Preview(name = "Label", showBackground = true)
@Composable
private fun SenalLabelPreview() {
    SenalPreviewContainer {
        SenalLabel("Monthly budget")
    }
}

@Preview(name = "Section title", showBackground = true, widthDp = 360)
@Composable
private fun SenalSectionTitlePreview() {
    SenalPreviewContainer {
        SenalSectionTitle("Recent moves")
    }
}

@Preview(name = "Key-value row", showBackground = true, widthDp = 360)
@Composable
private fun SenalKeyValueRowPreview() {
    SenalPreviewContainer {
        SenalKeyValueRow(label = "Institution", value = "Local bank")
    }
}

@Preview(name = "Field", showBackground = true, widthDp = 360)
@Composable
private fun SenalFieldPreview() {
    SenalPreviewContainer {
        SenalField(label = "Email", value = "demo@example.com")
    }
}

@Preview(name = "Primary button", showBackground = true)
@Composable
private fun SenalPrimaryButtonPreview() {
    SenalPreviewContainer {
        SenalButton(text = "Save", onClick = {})
    }
}

@Preview(name = "Secondary button", showBackground = true)
@Composable
private fun SenalSecondaryButtonPreview() {
    SenalPreviewContainer {
        SenalButton(
            text = "Cancel",
            onClick = {},
            variant = SenalButtonVariant.Secondary,
        )
    }
}

@Preview(name = "Danger button", showBackground = true)
@Composable
private fun SenalDangerButtonPreview() {
    SenalPreviewContainer {
        SenalButton(
            text = "Delete",
            onClick = {},
            variant = SenalButtonVariant.Danger,
        )
    }
}

@Preview(name = "Micro button", showBackground = true)
@Composable
private fun SenalMicroButtonPreview() {
    SenalPreviewContainer {
        SenalMicroButton(text = "Refresh", onClick = {})
    }
}

@Preview(name = "Text field", showBackground = true, widthDp = 360)
@Composable
private fun SenalTextFieldPreview() {
    SenalPreviewContainer {
        SenalTextField(
            value = "Wallet",
            onValueChange = {},
            label = "Account name",
            placeholder = "Wallet",
        )
    }
}

@Preview(name = "Error card", showBackground = true, widthDp = 360)
@Composable
private fun SenalErrorCardPreview() {
    SenalPreviewContainer {
        SenalErrorCard(
            message = "The server rejected the request",
            requestId = "abc123",
            onRetry = {},
        )
    }
}

@Preview(name = "Dialog", showBackground = true, widthDp = 360)
@Composable
private fun SenalDialogPreview() {
    FinTheme {
        SenalDialog(title = "Delete move", onDismiss = {}) {
            SenalLabel("This action cannot be undone.")
            Spacer(Modifier.height(12.dp))
            SenalButton(text = "Delete", onClick = {})
        }
    }
}

@Preview(name = "Loading", showBackground = true, widthDp = 360)
@Composable
private fun SenalLoadingPreview() {
    SenalPreviewContainer {
        SenalLoading()
    }
}

@Preview(name = "Empty state", showBackground = true, widthDp = 360)
@Composable
private fun SenalEmptyStatePreview() {
    SenalPreviewContainer {
        SenalEmptyState("No moves on this account")
    }
}

@Preview(name = "Skeleton", showBackground = true, widthDp = 360)
@Composable
private fun SenalSkeletonPreview() {
    SenalPreviewContainer {
        SenalSkeleton("Loading moves")
    }
}

@Preview(name = "Inline error", showBackground = true, widthDp = 360)
@Composable
private fun SenalInlineErrorPreview() {
    SenalPreviewContainer {
        SenalInlineError("Enter an amount")
    }
}

@Preview(name = "Money", showBackground = true)
@Composable
private fun SenalMoneyPreview() {
    SenalPreviewContainer {
        Column {
            SenalMoney(text = "€1,250.00")
            Spacer(Modifier.height(4.dp))
            SenalMoney(text = "+€320.00", color = Positive)
            Spacer(Modifier.height(4.dp))
            SenalMoney(text = "−€42.50", color = Signal)
        }
    }
}

@Preview(name = "Bottom bar", showBackground = true, widthDp = 360)
@Composable
private fun SenalBottomBarPreview() {
    FinTheme {
        Surface(color = Paper, contentColor = Ink) {
            SenalBottomBar(selected = FinTab.HOME, onSelect = {})
        }
    }
}

@Preview(name = "Navigation rail", showBackground = true, widthDp = 120, heightDp = 360)
@Composable
private fun SenalNavigationRailPreview() {
    FinTheme {
        Surface(color = Paper, contentColor = Ink) {
            SenalNavigationRail(selected = FinTab.HOME, onSelect = {})
        }
    }
}

@Preview(name = "Section header", showBackground = true, widthDp = 360)
@Composable
private fun SenalSectionHeaderPreview() {
    SenalPreviewContainer {
        SenalSectionHeader(title = "This month", trailing = "2026-12")
        Spacer(Modifier.height(12.dp))
        SenalSectionHeader(title = "Monthly cashflow", trailing = "12")
    }
}

@Preview(name = "Monogram", showBackground = true, widthDp = 360)
@Composable
private fun SenalMonogramPreview() {
    SenalPreviewContainer {
        SenalMonogram(text = "EF")
    }
}

@Preview(name = "Icon button", showBackground = true)
@Composable
private fun SenalIconButtonPreview() {
    SenalPreviewContainer {
        SenalIconButton(symbol = "‹", contentDescription = "Previous month", onClick = {})
    }
}

@Preview(name = "Split bar", showBackground = true, widthDp = 360)
@Composable
private fun SenalSplitBarPreview() {
    SenalPreviewContainer {
        SenalSplitBar(fraction = 0.65f)
    }
}

@Preview(name = "Typing indicator", showBackground = true, widthDp = 360)
@Composable
private fun SenalTypingIndicatorPreview() {
    SenalPreviewContainer {
        SenalTypingIndicator("Thinking")
    }
}

@Preview(name = "Ink statement card", showBackground = true, widthDp = 360)
@Composable
private fun SenalInkCardPreview() {
    SenalPreviewContainer {
        SenalCard(background = Ink, contentColor = Paper) {
            SenalSectionHeader(
                title = "Total balance",
                color = Paper,
                ruleColor = Paper,
                trailing = "EUR",
                trailingColor = Gray,
            )
            Spacer(Modifier.height(10.dp))
            Text(text = "€1,475.50", style = SenalNumberLarge, color = Paper)
        }
    }
}
