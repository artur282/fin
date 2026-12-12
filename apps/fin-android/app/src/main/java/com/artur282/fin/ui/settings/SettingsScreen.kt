package com.artur282.fin.ui.settings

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
import com.artur282.fin.ui.components.SenalField
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.theme.Gray
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted

@Composable
fun SettingsScreen(
    email: String?,
    baseUrl: String,
    versionName: String,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(title = "Settings", subtitle = "Account and app")
        Spacer(Modifier.height(16.dp))

        SenalCard {
            SenalSectionTitle("Session")
            Spacer(Modifier.height(4.dp))
            SenalField(label = "Email", value = email ?: "Not stored on this device")
            SenalDivider()
            SenalField(label = "API base URL", value = baseUrl)
            Spacer(Modifier.height(16.dp))
            SenalButton(
                text = "Sign out",
                onClick = onSignOut,
                variant = SenalButtonVariant.Danger,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(16.dp))

        SenalCard(background = LightGray) {
            SenalSectionTitle("About")
            Spacer(Modifier.height(4.dp))
            SenalKeyValueRow(label = "App", value = "Fin Android $versionName")
            SenalDivider()
            SenalKeyValueRow(label = "Storage", value = "Encrypted prefs")
            SenalDivider()
            SenalKeyValueRow(label = "Offline", value = "No cache")
            SenalDivider()
            SenalField(
                label = "Design",
                value = "Señal: paper, ink and one signal red. Zero radius, 2 dp borders, no shadows.",
            )
        }
        Spacer(Modifier.height(16.dp))

        Text(
            text = "Requests go straight to the API. When the API is unreachable every screen reports it instead of showing stale numbers.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(24.dp))
        SenalLabel("Archivo · SIL Open Font License", color = Gray)
        Spacer(Modifier.height(32.dp))
    }
}
