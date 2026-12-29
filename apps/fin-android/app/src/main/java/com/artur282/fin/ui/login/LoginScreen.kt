package com.artur282.fin.ui.login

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
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.ui.rememberLocalNetworkAccess
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalMicroButton
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.components.SenalTextField
import com.artur282.fin.ui.theme.Gray
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.Signal

@Composable
fun LoginScreen(
    viewModel: LoginViewModel,
    modifier: Modifier = Modifier,
    expired: Boolean = false,
    onBack: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val requireLocalNetwork = rememberLocalNetworkAccess()
    val submit = {
        requireLocalNetwork(
            state.baseUrl,
            { viewModel.submit() },
            { viewModel.onLocalNetworkDenied() },
        )
    }
    val sendReset = {
        requireLocalNetwork(
            state.baseUrl,
            { viewModel.requestPasswordReset() },
            { viewModel.onLocalNetworkDenied() },
        )
    }
    val submitReset = {
        requireLocalNetwork(
            state.baseUrl,
            { viewModel.submitPasswordReset() },
            { viewModel.onLocalNetworkDenied() },
        )
    }

    Column(
        modifier = modifier
            .senalContentWidth()
            .background(Paper)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(28.dp))

        if (onBack != null) {
            SenalMicroButton(text = "Back", onClick = onBack)
            Spacer(Modifier.height(12.dp))
        }

        Row(
            verticalAlignment = Alignment.Bottom,
            modifier = Modifier.semantics(mergeDescendants = true) { heading() },
        ) {
            Text(
                text = "FIN",
                style = MaterialTheme.typography.displayLarge,
                color = Ink,
            )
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

        if (expired) {
            SenalErrorCard(message = "Session expired. Sign in again.")
            Spacer(Modifier.height(16.dp))
        }

        when (state.passwordResetStep) {
            PasswordResetStep.REQUEST -> {
                SenalCard {
                    SenalSectionTitle("Reset password")
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Enter your account email. If it is registered, the server sends a " +
                            "reset link with a token. The response is always the same.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                    Spacer(Modifier.height(16.dp))

                    SenalTextField(
                        value = state.baseUrl,
                        onValueChange = viewModel::onBaseUrlChange,
                        label = "API base URL",
                        placeholder = "https://fin.example.com",
                        keyboardType = KeyboardType.Uri,
                        enabled = !state.submitting,
                    )
                    Spacer(Modifier.height(12.dp))
                    SenalTextField(
                        value = state.email,
                        onValueChange = viewModel::onEmailChange,
                        label = "Email",
                        placeholder = "you@example.com",
                        keyboardType = KeyboardType.Email,
                        imeAction = ImeAction.Done,
                        enabled = !state.submitting,
                        onSubmit = sendReset,
                    )

                    if (state.error != null) {
                        InlineLoginError(message = state.error.orEmpty(), requestId = state.requestId)
                    }

                    Spacer(Modifier.height(20.dp))
                    SenalButton(
                        text = if (state.submitting) "Sending" else "Send reset email",
                        onClick = sendReset,
                        enabled = !state.submitting,
                        modifier = Modifier.fillMaxWidth().busyLiveRegion(state.submitting),
                    )
                    Spacer(Modifier.height(10.dp))
                    SenalButton(
                        text = "Back to sign in",
                        onClick = viewModel::backToLogin,
                        enabled = !state.submitting,
                        variant = SenalButtonVariant.Secondary,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            PasswordResetStep.RESET -> {
                SenalCard {
                    SenalSectionTitle("Set a new password")
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Paste the token from the reset email and choose a new password of " +
                            "8 to 128 characters.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                    state.resetMessage?.let { message ->
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ink,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    Spacer(Modifier.height(16.dp))

                    SenalTextField(
                        value = state.baseUrl,
                        onValueChange = viewModel::onBaseUrlChange,
                        label = "API base URL",
                        placeholder = "https://fin.example.com",
                        keyboardType = KeyboardType.Uri,
                        enabled = !state.submitting,
                    )
                    Spacer(Modifier.height(12.dp))
                    SenalTextField(
                        value = state.resetToken,
                        onValueChange = viewModel::onResetTokenChange,
                        label = "Reset token",
                        placeholder = "Token from the reset email",
                        enabled = !state.submitting,
                    )
                    Spacer(Modifier.height(12.dp))
                    SenalTextField(
                        value = state.newPassword,
                        onValueChange = viewModel::onNewPasswordChange,
                        label = "New password",
                        isPassword = true,
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                        enabled = !state.submitting,
                        onSubmit = submitReset,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "8 to 128 characters.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )

                    if (state.error != null) {
                        InlineLoginError(message = state.error.orEmpty(), requestId = state.requestId)
                    }

                    Spacer(Modifier.height(20.dp))
                    SenalButton(
                        text = if (state.submitting) "Resetting" else "Reset password",
                        onClick = submitReset,
                        enabled = !state.submitting,
                        modifier = Modifier.fillMaxWidth().busyLiveRegion(state.submitting),
                    )
                    Spacer(Modifier.height(10.dp))
                    SenalButton(
                        text = "Back to sign in",
                        onClick = viewModel::backToLogin,
                        enabled = !state.submitting,
                        variant = SenalButtonVariant.Secondary,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            null -> {
                SenalCard {
                    SenalSectionTitle(if (state.registerMode) "Create owner account" else "Sign in")
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (state.registerMode) {
                            "One-time setup for this personal instance. Tokens are stored encrypted on this device."
                        } else {
                            "Access and refresh tokens are stored encrypted on this device and never logged."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                    Spacer(Modifier.height(16.dp))

                    SenalTextField(
                        value = state.baseUrl,
                        onValueChange = viewModel::onBaseUrlChange,
                        label = "API base URL",
                        placeholder = "https://fin.example.com",
                        keyboardType = KeyboardType.Uri,
                        enabled = !state.submitting,
                    )
                    Spacer(Modifier.height(12.dp))

                    SenalTextField(
                        value = state.email,
                        onValueChange = viewModel::onEmailChange,
                        label = "Email",
                        placeholder = "you@example.com",
                        keyboardType = KeyboardType.Email,
                        enabled = !state.submitting,
                    )
                    Spacer(Modifier.height(12.dp))

                    SenalTextField(
                        value = state.password,
                        onValueChange = viewModel::onPasswordChange,
                        label = "Password",
                        isPassword = true,
                        keyboardType = KeyboardType.Password,
                        imeAction = if (state.registerMode) ImeAction.Next else ImeAction.Done,
                        enabled = !state.submitting,
                        onSubmit = submit,
                    )

                    if (state.registerMode) {
                        Spacer(Modifier.height(12.dp))
                        SenalTextField(
                            value = state.defaultCurrency,
                            onValueChange = viewModel::onDefaultCurrencyChange,
                            label = "Default currency",
                            placeholder = "USD, EUR or USDC",
                            enabled = !state.submitting,
                            keyboardType = KeyboardType.Ascii,
                            imeAction = ImeAction.Done,
                            onSubmit = submit,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "3-10 character code. Only a default for reports and new accounts; " +
                                "each expense can use another currency.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                        )
                    }

                    if (state.notice != null) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = state.notice.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Positive,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }

                    if (state.error != null) {
                        InlineLoginError(message = state.error.orEmpty(), requestId = state.requestId)
                    }

                    Spacer(Modifier.height(20.dp))
                    SenalButton(
                        text = when {
                            state.registerMode && state.submitting -> "Creating account"
                            state.registerMode -> "Create account"
                            state.submitting -> "Signing in"
                            else -> "Sign in"
                        },
                        onClick = submit,
                        enabled = !state.submitting,
                        modifier = Modifier.fillMaxWidth().busyLiveRegion(state.submitting),
                    )
                    Spacer(Modifier.height(10.dp))
                    if (state.registerMode) {
                        SenalButton(
                            text = "Back to sign in",
                            onClick = viewModel::backToLogin,
                            enabled = !state.submitting,
                            variant = SenalButtonVariant.Secondary,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        if (state.registrationStatus?.registrationOpen != false) {
                            SenalButton(
                                text = "Create owner account",
                                onClick = viewModel::prepareRegister,
                                enabled = !state.submitting && !state.checkingRegistration,
                                variant = SenalButtonVariant.Secondary,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else if (state.registrationStatus?.registrationOpen == false) {
                            Text(
                                text = "Personal instance · registration is closed because the owner account already exists.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        SenalMicroButton(
                            text = "Forgot password?",
                            onClick = viewModel::startPasswordReset,
                            enabled = !state.submitting && !state.checkingRegistration,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            text = "Release builds only allow HTTPS servers. Debug builds can reach the " +
                "emulator host at http://10.0.2.2:8000; on a physical device use an https:// " +
                "URL. Android asks for local network access the first time.",
            style = MaterialTheme.typography.bodySmall,
            color = Gray,
        )
        Spacer(Modifier.height(24.dp))
        SenalLabel(
            "Tokens encrypted with the Android Keystore · Offline ledger synced with your server",
            color = Gray,
        )
        Spacer(Modifier.height(32.dp))
    }
}

private fun Modifier.busyLiveRegion(busy: Boolean): Modifier =
    if (busy) semantics { liveRegion = LiveRegionMode.Polite } else this

@Composable
private fun InlineLoginError(message: String, requestId: String?) {
    Spacer(Modifier.height(12.dp))
    Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = Signal,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    if (!requestId.isNullOrBlank()) {
        Spacer(Modifier.height(4.dp))
        SenalLabel("Ref $requestId", color = Gray)
    }
}
