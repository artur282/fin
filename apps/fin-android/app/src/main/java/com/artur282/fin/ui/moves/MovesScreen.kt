package com.artur282.fin.ui.moves

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted

@Composable
fun MovesScreen(onOpenReports: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(title = "Moves", subtitle = "Transactions")
        Spacer(Modifier.height(16.dp))

        SenalCard(background = LightGray) {
            SenalSectionTitle("Read-only scaffold")
            Spacer(Modifier.height(8.dp))
            Text(
                text = "The move list is not part of this milestone. This build reads account balances and the monthly report only. Creating, editing and categorising moves arrives with the Android sync milestone (Room + WorkManager).",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink,
            )
            Spacer(Modifier.height(16.dp))
            SenalButton(
                text = "Open reports",
                onClick = onOpenReports,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(16.dp))

        SenalCard {
            SenalSectionTitle("In this build")
            Spacer(Modifier.height(4.dp))
            SenalDivider()
            Text(
                text = "Available: sign in, token refresh, account balances and the monthly report.",
                style = MaterialTheme.typography.bodyMedium,
                color = Muted,
                modifier = Modifier.padding(vertical = 10.dp),
            )
            SenalDivider()
            Text(
                text = "Missing: transaction list, filters, editing, offline queue and background sync.",
                style = MaterialTheme.typography.bodyMedium,
                color = Muted,
                modifier = Modifier.padding(vertical = 10.dp),
            )
        }
        Spacer(Modifier.height(24.dp))
        SenalLabel("No data is cached on the device", color = Muted)
        Spacer(Modifier.height(32.dp))
    }
}
