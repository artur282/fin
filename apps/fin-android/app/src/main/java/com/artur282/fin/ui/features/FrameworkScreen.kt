package com.artur282.fin.ui.features

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalEmptyState
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalField
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLoading
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.components.senalContentWidth

@Composable
fun FrameworkScreen(viewModel: FrameworkViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            }.getOrNull()
            if (text != null) {
                val name = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "framework.md" } ?: "framework.md"
                viewModel.onFilenameChange(name)
                viewModel.onContentChange(text)
            }
        }
    }

    Column(
        modifier = modifier
            .senalContentWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(
            title = "Framework",
            subtitle = "AI reads a .md or .txt and proposes ledger entities",
            onBack = onBack,
        )
        Spacer(Modifier.height(12.dp))
        state.error?.let {
            SenalErrorCard(message = it)
            Spacer(Modifier.height(8.dp))
        }
        state.notice?.let {
            Box(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
                FeatureMessage(it)
            }
            Spacer(Modifier.height(8.dp))
        }

        SenalCard {
            SenalSectionTitle("Document")
            Spacer(Modifier.height(8.dp))
            FeatureHint("Pick a markdown or text file (max 10 MiB). The server parses it with rules or your AI provider.")
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = if (state.content.isBlank()) "Choose .md or .txt file" else "Choose another file",
                onClick = {
                    picker.launch(arrayOf("text/markdown", "text/plain", "text/*", "application/octet-stream"))
                },
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            SenalTextField(
                value = state.filename,
                onValueChange = viewModel::onFilenameChange,
                label = "Filename",
                enabled = !state.loading && !state.applying,
            )
            if (state.content.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                FeatureHint("Loaded ${state.content.length} characters")
            }
            Spacer(Modifier.height(10.dp))
            SenalButton(
                text = "Parse framework",
                onClick = viewModel::parse,
                enabled = !state.loading && !state.applying && state.content.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            )
            if (state.loading) {
                Spacer(Modifier.height(4.dp))
                SenalLoading("Parsing")
            }
            if (state.document == null && !state.loading) {
                Spacer(Modifier.height(4.dp))
                SenalEmptyState("No parsed framework yet")
            }
        }
        Spacer(Modifier.height(12.dp))

        state.document?.let { document ->
            val draft = document.draft
            SenalCard {
                SenalSectionTitle("Parsed draft · ${document.status}")
                Spacer(Modifier.height(4.dp))
                FeatureHint(
                    document.provider?.let { "Provider $it · ${document.model ?: ""}" }
                        ?: "Parsed with deterministic rules",
                )
                SenalDivider()
                SenalKeyValueRow("Accounts", draft.accounts.size.toString())
                SenalKeyValueRow("Income items", draft.income.size.toString())
                SenalKeyValueRow("Expense items", draft.expenses.size.toString())
                SenalKeyValueRow("Categories", draft.categories.size.toString())
                SenalField("Goal", draft.goal?.name ?: "—")
                draft.goal?.let {
                    SenalKeyValueRow(
                        "Goal target",
                        Money.format(it.targetMinor, it.currency),
                    )
                }
                SenalKeyValueRow("Milestones", draft.milestones.size.toString())
                SenalKeyValueRow("Planned events", draft.plannedEvents.size.toString())
                SenalKeyValueRow("Investments", draft.investments.size.toString())
                SenalKeyValueRow("Reminders", draft.reminders.size.toString())
                SenalKeyValueRow("Pocket scenarios", draft.pocketScenarios.size.toString())
                draft.accounts.forEach { account ->
                    SenalDivider()
                    SenalField(
                        account.name,
                        "${Money.format(account.balanceMinor, account.currency)} · ${account.type}",
                    )
                }
                if (document.warnings.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    SenalSectionTitle("Warnings")
                    document.warnings.forEach { warning ->
                        FeatureHint("· $warning")
                    }
                }
                Spacer(Modifier.height(10.dp))
                listOf(
                    Triple("Accounts", state.applyAccounts, "accounts"),
                    Triple("Categories", state.applyCategories, "categories"),
                    Triple("Goal and milestones", state.applyGoal, "goal"),
                    Triple("Planned events", state.applyPlannedEvents, "events"),
                    Triple("Investments", state.applyInvestments, "investments"),
                    Triple("Reminders", state.applyReminders, "reminders"),
                    Triple("FX conversion rate", state.applyConversion, "conversion"),
                ).forEach { (label, enabled, key) ->
                    SenalButton(
                        text = frameworkToggleLabel(label, enabled),
                        onClick = { viewModel.toggleApply(key) },
                        enabled = !state.loading && !state.applying && document.status != "applied",
                        variant = SenalButtonVariant.Secondary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                toggleableState = if (enabled) ToggleableState.On else ToggleableState.Off
                            },
                    )
                    Spacer(Modifier.height(4.dp))
                }
                SenalButton(
                    text = "Apply to ledger",
                    onClick = viewModel::apply,
                    enabled = !state.loading && !state.applying && document.status != "applied",
                    modifier = Modifier.fillMaxWidth(),
                )
                if (state.applying) {
                    Spacer(Modifier.height(4.dp))
                    SenalLoading("Applying")
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        state.applyResult?.let { result ->
            SenalCard {
                SenalSectionTitle("Applied")
                Spacer(Modifier.height(4.dp))
                SenalKeyValueRow("Accounts created", result.createdAccounts.toString())
                SenalKeyValueRow("Categories created", result.createdCategories.toString())
                SenalKeyValueRow("Goal created", if (result.createdGoalId != null) "Yes" else "No")
                SenalKeyValueRow("Milestones created", result.createdMilestones.toString())
                SenalKeyValueRow("Planned events created", result.createdPlannedEvents.toString())
                SenalKeyValueRow("Investments created", result.createdInvestments.toString())
                SenalKeyValueRow("Reminders created", result.createdReminders.toString())
                SenalKeyValueRow("FX rate created", if (result.createdFxRateId != null) "Yes" else "No")
            }
            Spacer(Modifier.height(12.dp))
        }
        Spacer(Modifier.height(32.dp))
    }
}
