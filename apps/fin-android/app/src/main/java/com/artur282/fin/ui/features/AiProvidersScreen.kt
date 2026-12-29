package com.artur282.fin.ui.features

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.i18n.translateUiText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.data.api.AIProviderDto
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDialog
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalEmptyState
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalLoading
import com.artur282.fin.ui.components.SenalMicroButton
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.components.senalContentWidth
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.Signal

private val PROVIDERS = listOf(
    "mock", "opencode", "openai", "anthropic", "gemini", "openrouter", "groq", "deepseek",
    "mistral", "together",
)

@Composable
fun AiProvidersScreen(
    viewModel: AiProvidersViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showForm by remember { mutableStateOf(false) }
    var deleteCandidate by remember { mutableStateOf<AIProviderDto?>(null) }

    LaunchedEffect(Unit) { viewModel.load() }
    LaunchedEffect(state.notice) {
        if (state.notice != null) showForm = false
    }

    Column(
        modifier = modifier
            .senalContentWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(
            title = "AI providers",
            subtitle = "Keys stay encrypted on the server",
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
            Box(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
                FeatureMessage(message)
            }
            Spacer(Modifier.height(8.dp))
        }
        state.status?.let { status ->
            SenalCard {
                SenalSectionTitle("Availability")
                Spacer(Modifier.height(6.dp))
                SenalKeyValueRow(
                    label = "Available",
                    value = if (status.available) "Yes" else "No",
                    valueColor = if (status.available) Positive else Signal,
                )
                SenalDivider()
                SenalKeyValueRow(label = "Providers", value = status.providers.toString())
                SenalDivider()
                SenalKeyValueRow(
                    label = "Master key",
                    value = if (status.masterKey) "Configured" else "Missing",
                    valueColor = if (status.masterKey) Ink else Signal,
                )
            }
            Spacer(Modifier.height(16.dp))
        }
        SenalButton(
            text = "Add provider",
            onClick = {
                viewModel.clearValidationError()
                showForm = true
            },
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        SenalCard {
            SenalSectionTitle("Providers")
            Spacer(Modifier.height(4.dp))
            SenalDivider()
            if (state.providers.isEmpty()) {
                if (state.loading) {
                    SenalLoading("Loading providers")
                } else {
                    SenalEmptyState("No providers yet")
                }
            } else {
                state.providers.forEachIndexed { index, provider ->
                    if (index > 0) SenalDivider()
                    ProviderRow(
                        provider = provider,
                        testResult = state.testResults[provider.id],
                        busy = state.busy,
                        onTest = { viewModel.testProvider(provider.id) },
                        onDelete = { deleteCandidate = provider },
                    )
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }

    if (showForm) {
        AddProviderDialog(
            validationError = state.validationError,
            saving = state.busy,
            onDismiss = {
                showForm = false
                viewModel.clearValidationError()
            },
            onSave = { provider, model, apiKey, baseUrl, enabled ->
                viewModel.addProvider(provider, model, apiKey, baseUrl, enabled)
            },
        )
    }

    deleteCandidate?.let { provider ->
        SenalDialog(title = "Remove provider?", onDismiss = { deleteCandidate = null }) {
            Text(
                text = "Remove the " + provider.provider + " provider? Its stored key is deleted too.",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink,
            )
            Spacer(Modifier.height(16.dp))
            SenalButton(
                text = "Remove",
                onClick = {
                    viewModel.deleteProvider(provider.id)
                    deleteCandidate = null
                },
                variant = SenalButtonVariant.Danger,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Cancel",
                onClick = { deleteCandidate = null },
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ProviderRow(
    provider: AIProviderDto,
    testResult: String?,
    busy: Boolean,
    onTest: () -> Unit,
    onDelete: () -> Unit,
) {
    val testLabel = translateUiText("Test") + " " + provider.provider
    val removeLabel = translateUiText("Remove") + " " + provider.provider
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = provider.provider.uppercase() + " · " + provider.model,
                    style = MaterialTheme.typography.titleMedium,
                    color = Ink,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                SenalLabel(
                    providerStatusLabel(provider.enabled),
                    color = if (provider.enabled) Positive else Muted,
                )
            }
            provider.baseUrl?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            provider.lastError?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(2.dp))
                SenalLabel("Last error: " + it, color = Signal)
            }
        }
        testResult?.let {
            Spacer(Modifier.height(2.dp))
            Box(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
                FeatureMessage(it, isError = providerTestFailed(it))
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            SenalMicroButton(
                text = "Test",
                onClick = onTest,
                enabled = !busy,
                modifier = Modifier.semantics { contentDescription = testLabel },
            )
            SenalMicroButton(
                text = "Remove",
                onClick = onDelete,
                enabled = !busy,
                modifier = Modifier.semantics { contentDescription = removeLabel },
            )
        }
    }
}

@Composable
private fun AddProviderDialog(
    validationError: String?,
    saving: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String, Boolean) -> Unit,
) {
    var provider by remember { mutableStateOf("mock") }
    var model by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var baseUrl by remember { mutableStateOf("") }
    var enabled by remember { mutableStateOf(true) }
    var picker by remember { mutableStateOf(false) }

    SenalDialog(title = "Add provider", onDismiss = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            SenalLabel("Provider")
            Spacer(Modifier.height(4.dp))
            SenalButton(
                text = provider,
                onClick = { picker = true },
                enabled = !saving,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = model,
                onValueChange = { model = it },
                label = "Model",
                placeholder = "mock-1",
                enabled = !saving,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = "API key (optional)",
                placeholder = "Stored encrypted and never shown again",
                enabled = !saving,
                isPassword = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                label = "Base URL (optional)",
                placeholder = "https://api.example.com",
                enabled = !saving,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            SenalButton(
                text = if (enabled) "Enabled: ON" else "Enabled: OFF",
                onClick = { enabled = !enabled },
                enabled = !saving,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics {
                        toggleableState = if (enabled) ToggleableState.On else ToggleableState.Off
                    },
            )
            validationError?.let { message ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = Signal,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SenalButton(
                    text = "Add",
                    onClick = { onSave(provider, model, apiKey, baseUrl, enabled) },
                    enabled = !saving,
                    modifier = Modifier.weight(1f),
                )
                SenalButton(
                    text = "Cancel",
                    onClick = onDismiss,
                    enabled = !saving,
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.weight(1f),
                )
            }
            if (saving) {
                Spacer(Modifier.height(8.dp))
                SenalLoading("Adding")
            }
        }
    }

    if (picker) {
        PickerDialog(
            title = "Provider",
            options = PROVIDERS.map { PickerOption(it, it) },
            onSelect = { value ->
                if (value != null) provider = value
                picker = false
            },
            onDismiss = { picker = false },
        )
    }
}
