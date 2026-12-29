package com.artur282.fin.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalLoading
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.components.senalContentWidth
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.i18n.UiLanguage
import com.artur282.fin.ui.i18n.translateUiText
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper

private val ACCOUNT_TYPES = listOf(
    "checking" to "Checking",
    "savings" to "Savings",
    "cash" to "Cash",
    "credit_card" to "Credit card",
    "loan" to "Loan",
    "other" to "Other",
)

private fun Modifier.busyLiveRegion(busy: Boolean): Modifier =
    if (busy) semantics { liveRegion = LiveRegionMode.Polite } else this

@Composable
fun OnboardingScreen(viewModel: OnboardingViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.language) {
        UiLanguage.set(state.language)
    }
    val progress = onboardingProgress(state.step)
    val progressDescription = translateUiText(progress.label)

    Column(
        modifier = modifier
            .senalContentWidth()
            .fillMaxSize()
            .background(Paper)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(20.dp))
        Row(
            verticalAlignment = Alignment.Bottom,
            modifier = Modifier.semantics(mergeDescendants = true) { heading() },
        ) {
            Text(text = "FIN", style = MaterialTheme.typography.displayLarge, color = Ink)
            Text(
                text = "SETUP",
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
                modifier = Modifier.padding(start = 8.dp, bottom = 5.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        SenalLabel(progress.label, color = Muted)
        Spacer(Modifier.height(10.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .background(Ink)
                .semantics {
                    stateDescription = progressDescription
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = progress.stepNumber.toFloat(),
                        range = 0f..progress.total.toFloat(),
                    )
                },
        )
        Spacer(Modifier.height(16.dp))

        state.error?.let { message ->
            SenalErrorCard(message = message, requestId = state.requestId)
            Spacer(Modifier.height(12.dp))
        }

        when (state.step) {
            OnboardingStep.WELCOME -> WelcomeStep(viewModel, state)
            OnboardingStep.CURRENCY -> CurrencyStep(viewModel, state)
            OnboardingStep.AI -> AiStep(viewModel, state)
            OnboardingStep.ACCOUNT -> AccountStep(viewModel, state)
            OnboardingStep.DONE -> DoneStep(viewModel, state)
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun WelcomeStep(viewModel: OnboardingViewModel, state: OnboardingUiState) {
    SenalCard {
        SenalSectionTitle("Welcome")
        Spacer(Modifier.height(4.dp))
        Text(
            text = "A short tour to record your language, default currency, AI key and first account. " +
                "Everything can be changed later in Settings.",
            style = MaterialTheme.typography.bodyMedium,
            color = Muted,
        )
        Spacer(Modifier.height(16.dp))
        OnboardingChoiceField(
            label = "Language",
            value = if (state.language == "es") "Español" else "English",
            options = listOf("en" to "English", "es" to "Español"),
            onSelect = { value -> if (value != null) viewModel.onLanguageChange(value) },
            enabled = !state.busy,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Used for AI answers and the whole interface. You can change it later in Settings.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(16.dp))
        SenalButton(
            text = "Get started",
            onClick = viewModel::continueFromWelcome,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        SenalButton(
            text = "Skip tour",
            onClick = viewModel::skipTour,
            enabled = !state.busy,
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun CurrencyStep(viewModel: OnboardingViewModel, state: OnboardingUiState) {
    SenalCard {
        SenalSectionTitle("Default currency")
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Fin uses it as the default for reports and new accounts. It is never fixed: " +
                "every account and every expense can use another currency.",
            style = MaterialTheme.typography.bodyMedium,
            color = Muted,
        )
        Spacer(Modifier.height(12.dp))
        SenalTextField(
            value = state.defaultCurrency,
            onValueChange = viewModel::onDefaultCurrencyChange,
            label = "Default currency",
            placeholder = "USD, EUR or USDC",
            enabled = !state.busy,
            keyboardType = KeyboardType.Ascii,
            imeAction = ImeAction.Done,
            onSubmit = viewModel::saveCurrency,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "3-10 character code. Only a default; each expense can use another currency.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Spacer(Modifier.height(16.dp))
        SenalButton(
            text = if (state.busy) "Saving" else "Save and continue",
            onClick = viewModel::saveCurrency,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth().busyLiveRegion(state.busy),
        )
        Spacer(Modifier.height(8.dp))
        SenalButton(
            text = "Back",
            onClick = viewModel::back,
            enabled = !state.busy,
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun AiStep(viewModel: OnboardingViewModel, state: OnboardingUiState) {
    SenalCard {
        SenalSectionTitle("AI assistant")
        if (state.loading) {
            Spacer(Modifier.height(12.dp))
            SenalLoading("Checking AI providers")
        } else if (state.existingProviders.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "AI is already configured with ${state.existingProviders.size} provider" +
                    (if (state.existingProviders.size == 1) "" else "s") + ". Continue to keep them.",
                style = MaterialTheme.typography.bodyMedium,
                color = Muted,
            )
            Spacer(Modifier.height(16.dp))
            SenalButton(
                text = "Continue",
                onClick = viewModel::continueFromAi,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Add an API key to power Ask, receipt OCR and AI drafts. You can skip and configure it later.",
                style = MaterialTheme.typography.bodyMedium,
                color = Muted,
            )
            Spacer(Modifier.height(12.dp))
            OnboardingChoiceField(
                label = "Provider",
                value = state.provider,
                options = ONBOARDING_PROVIDERS.map { it to it },
                onSelect = { value -> if (value != null) viewModel.onProviderChange(value) },
                enabled = !state.busy,
            )
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = state.model,
                onValueChange = viewModel::onModelChange,
                label = "Model",
                enabled = !state.busy,
                imeAction = ImeAction.Next,
            )
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = state.apiKey,
                onValueChange = viewModel::onApiKeyChange,
                label = "API key",
                placeholder = if (state.local) {
                    "Encrypted on this device and never shown again"
                } else {
                    "Encrypted on the server and never shown again"
                },
                enabled = !state.busy,
                isPassword = true,
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Next,
            )
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = state.baseUrl,
                onValueChange = viewModel::onBaseUrlChange,
                label = "Base URL (optional)",
                placeholder = "Leave empty for the provider default",
                enabled = !state.busy,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
                onSubmit = viewModel::continueFromAi,
            )
            Spacer(Modifier.height(16.dp))
            SenalButton(
                text = if (state.busy) "Saving" else "Save and continue",
                onClick = viewModel::continueFromAi,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth().busyLiveRegion(state.busy),
            )
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Skip for now",
                onClick = viewModel::skipAi,
                enabled = !state.busy,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(8.dp))
        SenalButton(
            text = "Back",
            onClick = viewModel::back,
            enabled = !state.busy,
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun AccountStep(viewModel: OnboardingViewModel, state: OnboardingUiState) {
    SenalCard {
        SenalSectionTitle("First account")
        if (state.local) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Your local ledger already includes a Cash account and starter categories. " +
                    "You can add or edit accounts on the Accounts page.",
                style = MaterialTheme.typography.bodyMedium,
                color = Muted,
            )
            Spacer(Modifier.height(16.dp))
            SenalButton(
                text = "Continue",
                onClick = viewModel::continueFromAccount,
                modifier = Modifier.fillMaxWidth(),
            )
        } else if (state.loading) {
            Spacer(Modifier.height(12.dp))
            SenalLoading("Checking your accounts")
        } else if (state.existingAccounts.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Your ledger already has ${state.existingAccounts.size} account" +
                    (if (state.existingAccounts.size == 1) "" else "s") + ": " +
                    state.existingAccounts.joinToString(", ") { it.name } + ". Continue to keep them.",
                style = MaterialTheme.typography.bodyMedium,
                color = Muted,
            )
            Spacer(Modifier.height(16.dp))
            SenalButton(
                text = "Continue",
                onClick = viewModel::continueFromAccount,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "An account is where Fin tracks balances and transactions, such as a bank account, " +
                    "cash or a savings wallet.",
                style = MaterialTheme.typography.bodyMedium,
                color = Muted,
            )
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = state.accountName,
                onValueChange = viewModel::onAccountNameChange,
                label = "Account name",
                placeholder = "e.g. Everyday checking",
                enabled = !state.busy,
                imeAction = ImeAction.Next,
            )
            Spacer(Modifier.height(12.dp))
            OnboardingChoiceField(
                label = "Account type",
                value = ACCOUNT_TYPES.firstOrNull { it.first == state.accountType }?.second ?: state.accountType,
                options = ACCOUNT_TYPES,
                onSelect = { value -> if (value != null) viewModel.onAccountTypeChange(value) },
                enabled = !state.busy,
            )
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = state.accountCurrency,
                onValueChange = viewModel::onAccountCurrencyChange,
                label = "Currency",
                placeholder = state.defaultCurrency,
                enabled = !state.busy,
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Next,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Defaults to your default currency; you can use another currency for any account or expense.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
            Spacer(Modifier.height(12.dp))
            SenalTextField(
                value = state.accountOpening,
                onValueChange = viewModel::onAccountOpeningChange,
                label = "Opening balance",
                placeholder = "0",
                enabled = !state.busy,
                imeAction = ImeAction.Done,
                onSubmit = viewModel::continueFromAccount,
            )
            Spacer(Modifier.height(16.dp))
            SenalButton(
                text = if (state.busy) "Creating" else "Create account and continue",
                onClick = viewModel::continueFromAccount,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth().busyLiveRegion(state.busy),
            )
            Spacer(Modifier.height(8.dp))
            SenalButton(
                text = "Skip for now",
                onClick = viewModel::skipAccount,
                enabled = !state.busy,
                variant = SenalButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(8.dp))
        SenalButton(
            text = "Back",
            onClick = viewModel::back,
            enabled = !state.busy,
            variant = SenalButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun DoneStep(viewModel: OnboardingViewModel, state: OnboardingUiState) {
    SenalCard {
        SenalSectionTitle("You're ready to use Fin")
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Review your setup and finish. You can change any of this later in Settings.",
            style = MaterialTheme.typography.bodyMedium,
            color = Muted,
        )
        Spacer(Modifier.height(12.dp))
        SenalKeyValueRow(label = "Language", value = if (state.language == "es") "Español" else "English")
        SenalDivider()
        SenalKeyValueRow(label = "Default currency", value = state.defaultCurrency)
        SenalDivider()
        SenalKeyValueRow(
            label = "AI assistant",
            value = when {
                state.aiConfigured || state.existingProviders.isNotEmpty() -> "Configured"
                state.aiSkipped -> "Skipped"
                else -> "Skipped"
            },
        )
        SenalDivider()
        SenalKeyValueRow(
            label = "First account",
            value = when {
                state.local -> "Starter Cash account ready"
                state.accountCreated != null -> state.accountCreated + " created"
                state.existingAccounts.isNotEmpty() -> state.existingAccounts.size.toString() + " ready"
                else -> "Skipped"
            },
        )
        Spacer(Modifier.height(16.dp))
        SenalButton(
            text = if (state.busy) "Finishing" else "Finish setup",
            onClick = viewModel::finish,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth().busyLiveRegion(state.busy),
        )
    }
}

@Composable
private fun OnboardingChoiceField(
    label: String,
    value: String,
    options: List<Pair<String?, String>>,
    onSelect: (String?) -> Unit,
    enabled: Boolean,
) {
    var expanded by remember { mutableStateOf(false) }
    val description = translateUiText(choiceFieldDescription(label, value))
    Column(Modifier.fillMaxWidth()) {
        SenalLabel(label)
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .background(if (enabled) Paper else LightGray)
                .border(2.dp, Ink)
                .clickable(enabled = enabled, role = Role.Button) { expanded = !expanded }
                .semantics(mergeDescendants = true) {
                    contentDescription = description
                }
                .padding(horizontal = 12.dp, vertical = 14.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) Ink else Muted,
            )
        }
        if (expanded && enabled) {
            Spacer(Modifier.height(4.dp))
            Column(Modifier.fillMaxWidth().border(2.dp, Ink)) {
                options.forEach { (id, text) ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(role = Role.Button) {
                                expanded = false
                                onSelect(id)
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(text, style = MaterialTheme.typography.bodyMedium, color = Ink)
                    }
                }
            }
        }
    }
}
