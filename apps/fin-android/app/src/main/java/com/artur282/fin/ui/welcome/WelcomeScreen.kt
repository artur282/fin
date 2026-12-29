package com.artur282.fin.ui.welcome

import com.artur282.fin.ui.components.senalContentWidth
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import com.artur282.fin.ui.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.theme.Gray
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper

/**
 * First run with no server session and no local profile (S1). A plain browser
 * keeps the login page; only the app shows this choice.
 */
@Composable
fun WelcomeScreen(
    viewModel: WelcomeViewModel,
    onConnectServer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    Column(
        modifier = modifier
            .senalContentWidth()
            .background(Paper)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(28.dp))

        Row(
            verticalAlignment = Alignment.Bottom,
            modifier = Modifier.semantics(mergeDescendants = true) { heading() },
        ) {
            Text(text = "FIN", style = MaterialTheme.typography.displayLarge, color = Ink)
            Text(
                text = "ANDROID",
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
                modifier = Modifier.padding(start = 8.dp, bottom = 5.dp),
            )
        }
        Text(
            text = "SIGNAL-FIRST PERSONAL FINANCE",
            style = MaterialTheme.typography.labelSmall,
            color = Muted,
        )
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(4.dp).background(Ink))
        Spacer(Modifier.height(24.dp))

        state.error?.let { message ->
            SenalErrorCard(message = message)
            Spacer(Modifier.height(16.dp))
        }

        SenalCard {
            SenalSectionTitle("Start")
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Fin runs on this device. A server is optional: connect one when you " +
                    "want the same ledger on more than one device.",
                style = MaterialTheme.typography.bodyMedium,
                color = Muted,
            )
            Spacer(Modifier.height(20.dp))
            SenalButton(
                text = if (state.starting) "Starting" else "Use on this device",
                onClick = viewModel::useOnThisDevice,
                enabled = !state.starting,
                modifier = Modifier.fillMaxWidth().busyLiveRegion(state.starting),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Creates a local profile with a Cash account and starter categories. " +
                    "No account, no password, no network.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
            Spacer(Modifier.height(16.dp))
            SenalButton(
                text = "Connect to a server",
                onClick = onConnectServer,
                enabled = !state.starting,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Sign in to your Fin API, or create the user there.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
        }

        Spacer(Modifier.height(24.dp))
        SenalLabel("Local mode · Ledger in Room · No network required", color = Gray)
        Spacer(Modifier.height(32.dp))
    }
}

private fun Modifier.busyLiveRegion(busy: Boolean): Modifier =
    if (busy) semantics { liveRegion = LiveRegionMode.Polite } else this