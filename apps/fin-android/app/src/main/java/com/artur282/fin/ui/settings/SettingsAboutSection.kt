package com.artur282.fin.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.data.update.UpdateUiState
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalField
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.theme.Gray
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted

/** About card, explanatory footer and font license note. */
@Composable
internal fun SettingsAboutSection(
    localProfile: LocalProfile?,
    update: UpdateUiState,
) {
    SenalCard(background = LightGray) {
        SenalSectionTitle("About")
        Spacer(Modifier.height(4.dp))
        SenalKeyValueRow(label = "App", value = "Fin Android ${update.currentVersion}")
        SenalDivider()
        SenalKeyValueRow(
            label = "Tokens",
            value = if (localProfile != null) "None in local mode" else "Encrypted prefs",
        )
        SenalDivider()
        SenalKeyValueRow(label = "Ledger", value = "Room · fin.db")
        SenalDivider()
        SenalKeyValueRow(
            label = "Offline",
            value = if (localProfile != null) "Room + outbox" else "Outbox + background sync",
        )
        SenalDivider()
        SenalField(
            label = "Design",
            value = "Señal: paper, ink and one signal red. Zero radius, 2 dp borders, no shadows.",
        )
    }
    Spacer(Modifier.height(16.dp))
    Text(
        text = if (localProfile != null) {
            "Everything on these screens comes from the ledger on this device. Connect a " +
                "server to back it up or to share it with another device."
        } else {
            "Moves read and write the on-device ledger. Background and manual sync exchange " +
                "changes with the server; unresolved conflicts stay visible until you choose " +
                "a side."
        },
        style = MaterialTheme.typography.bodySmall,
        color = Muted,
    )
    Spacer(Modifier.height(24.dp))
    SenalLabel("Archivo · SIL Open Font License", color = Gray)
    Spacer(Modifier.height(32.dp))
}
