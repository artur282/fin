package com.artur282.fin.ui.features

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.data.api.SubscriptionDto
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalEmptyState
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalMicroButton
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.senalContentWidth
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.Warning

@Composable
fun SubscriptionsScreen(
    viewModel: SubscriptionsViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { viewModel.load() }

    Column(
        modifier = modifier
            .senalContentWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(
            title = "Subscriptions",
            subtitle = "Recurring charges",
            onRefresh = viewModel::load,
            refreshing = state.loading,
            onBack = onBack,
        )
        Spacer(Modifier.height(16.dp))
        state.error?.let { message ->
            SenalErrorCard(message = message, requestId = state.requestId, onRetry = viewModel::load)
            Spacer(Modifier.height(12.dp))
        }
        state.notice?.let { message ->
            FeatureMessage(message)
            Spacer(Modifier.height(8.dp))
        }
        SenalButton(
            text = if (state.busy) "Detecting" else "Detect subscriptions",
            onClick = viewModel::detect,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        SenalCard {
            SenalSectionTitle("Recurring charges")
            Spacer(Modifier.height(4.dp))
            SenalDivider()
            if (state.items.isEmpty()) {
                SenalEmptyState(if (state.loading) "Loading subscriptions" else "No subscriptions yet")
            } else {
                state.items.forEachIndexed { index, item ->
                    if (index > 0) SenalDivider()
                    SubscriptionRow(
                        item = item,
                        busy = state.busy,
                        onConfirm = { viewModel.setStatus(item.id, "confirmed") },
                        onIgnore = { viewModel.setStatus(item.id, "ignored") },
                        onDelete = { viewModel.delete(item.id) },
                    )
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun SubscriptionRow(
    item: SubscriptionDto,
    busy: Boolean,
    onConfirm: () -> Unit,
    onIgnore: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = item.merchant,
                style = MaterialTheme.typography.titleMedium,
                color = Ink,
                modifier = Modifier.weight(1f),
            )
            SenalLabel(item.status.uppercase(), color = if (item.status == "confirmed") Positive else Muted)
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = Money.format(item.amountMinor, item.currency) + " · " + item.cadence +
                " · next " + item.nextRenewal,
            style = MaterialTheme.typography.bodyMedium,
            color = Ink,
        )
        Spacer(Modifier.height(2.dp))
        SenalLabel("Confidence " + item.confidence.toString() + "%", color = Muted)
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (item.status != "confirmed") {
                SenalMicroButton(text = "Confirm", onClick = onConfirm, enabled = !busy)
            }
            if (item.status != "ignored") {
                SenalMicroButton(text = "Ignore", onClick = onIgnore, enabled = !busy)
            }
            SenalMicroButton(text = "Delete", onClick = onDelete, enabled = !busy)
        }
    }
}
