package com.artur282.fin.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalField
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.theme.Muted

/** Local-mode profile card: identity, currency, language, tour, connect, sign out. */
@Composable
internal fun SettingsLocalProfileSection(
    localProfile: LocalProfile,
    onOpenCurrencyDialog: () -> Unit,
    onOpenLanguageDialog: () -> Unit,
    onReplayOnboarding: () -> Unit,
    onConnectServer: () -> Unit,
    onSignOut: () -> Unit,
) {
    SenalCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SenalSectionTitle("Local profile")
            SenalLabel("On this device", color = Muted)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "No server and no tokens. The ledger lives in Room on this device.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(8.dp))
        SenalField(label = "Profile id", value = localProfile.profileId)
        SenalDivider()
        SenalKeyValueRow(
            label = "Preferred language",
            value = if (localProfile.preferredLanguage == "es") "Español" else "English",
        )
        SenalDivider()
        SenalKeyValueRow(label = "Default currency", value = localProfile.baseCurrency)
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Default currency is used for reports and new accounts. It is never fixed: " +
                "each account or expense can use another currency.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(12.dp))
        SenalButton(
            text = "Change default currency",
            onClick = onOpenCurrencyDialog,
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        SenalButton(
            text = "Change preferred language",
            onClick = onOpenLanguageDialog,
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        SenalButton(
            text = "Run setup tour",
            onClick = onReplayOnboarding,
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        SenalButton(
            text = "Connect to a server",
            onClick = onConnectServer,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Uploads this ledger to an empty server account. A server that " +
                "already has data is never overwritten.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(16.dp))
        SenalButton(
            text = "Sign out",
            onClick = onSignOut,
            variant = SenalButtonVariant.Danger,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Signing out keeps the ledger on this device. Use on this device " +
                "opens it again.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
    }
}

/** Server-mode session card: stored email, base URL and sign out. */
@Composable
internal fun SettingsSessionSection(
    email: String?,
    baseUrl: String,
    onSignOut: () -> Unit,
) {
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
}
