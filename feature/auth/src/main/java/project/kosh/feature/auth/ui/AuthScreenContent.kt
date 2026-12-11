package project.kosh.feature.auth.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import project.kosh.core.auth.PairingState
import project.kosh.core.network.ServerConfig
import project.kosh.feature.auth.AuthUiState
import project.kosh.feature.auth.RegistrationProgressBar

/**
 * Stateless presentation hierarchy for [project.kosh.feature.auth.AuthScreen].
 *
 * Separates authentication UI rendering from ViewModel flows, permission launchers, and
 * system focus/context hooks so all landing, linking, and recovery states remain previewable.
 */
@Composable
internal fun AuthScreenContent(
    state: AuthUiState,
    serverConfig: ServerConfig,
    hasStoredCredentials: Boolean,
    isLinkingMode: Boolean,
    isRecoveryMode: Boolean,
    isVaultUnlockIntent: Boolean,
    isVaultUnlockSession: Boolean,
    pairingState: PairingState?,
    activeMailboxId: String?,
    activeQrPayloadJson: String?,
    isSessionExpired: Boolean,
    blurRadius: Dp,
    expiredOverlayAlpha: Float,
    showManualCodeEntry: Boolean,
    manualPairingCode: String,
    showManualPhraseInput: Boolean,
    unlockPassphrase: String,
    unlockVisible: Boolean,
    recoveryPassphrase: String,
    onBackClick: () -> Unit,
    onChangeServer: () -> Unit,
    onDismissError: () -> Unit,
    onRetryPairing: () -> Unit,
    onManualCodeChange: (String) -> Unit,
    onShowManualCodeEntry: (Boolean) -> Unit,
    onSubmitManualCode: () -> Unit,
    onShowManualPhraseInput: (Boolean) -> Unit,
    onUnlockPassphraseChange: (String) -> Unit,
    onToggleUnlockVisibility: () -> Unit,
    onUnlockVault: (wrappedVaultKey: String, passphrase: String) -> Unit,
    onScanQr: () -> Unit,
    onRecoveryPassphraseChange: (String) -> Unit,
    onRecoverClick: () -> Unit,
    onSignBackIn: () -> Unit,
    onLinkDevice: () -> Unit,
    onCreateAccount: () -> Unit,
    onRecoverAccount: () -> Unit
) {
    val unlockRequiredState = state as? AuthUiState.VaultUnlockRequired
    val loadingMessage = (state as? AuthUiState.Loading)?.message
    val isSubmitting = state is AuthUiState.Loading

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                AuthTopBar(
                    showBackButton = isLinkingMode || isRecoveryMode,
                    serverConfig = serverConfig,
                    onBackClick = onBackClick,
                    onChangeServer = onChangeServer
                )

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (isRegistrationInProgress(loadingMessage)) {
                        RegistrationProgressBar(
                            currentStep = 1,
                            totalSteps = 4,
                            modifier = Modifier.padding(bottom = 12.dp)
                        )
                    }

                    AuthErrorBanner(
                        visible = state is AuthUiState.Error,
                        errorMessage = (state as? AuthUiState.Error)?.message.orEmpty(),
                        onDismiss = onDismissError
                    )

                    if (loadingMessage != null) {
                        AuthLoadingIndicator(message = loadingMessage)
                    }

                    when {
                        isLinkingMode -> AuthDeviceLinkingContent(
                            isVaultUnlockIntent = isVaultUnlockIntent,
                            isVaultUnlockSession = isVaultUnlockSession,
                            hasStoredCredentials = hasStoredCredentials,
                            pairingState = pairingState,
                            currentMailboxId = activeMailboxId,
                            currentQrJson = activeQrPayloadJson,
                            isSessionExpired = isSessionExpired,
                            blurRadius = blurRadius,
                            expiredOverlayAlpha = expiredOverlayAlpha,
                            showManualCodeEntry = showManualCodeEntry,
                            manualPairingCode = manualPairingCode,
                            unlockRequiredState = unlockRequiredState,
                            showManualPhraseInput = showManualPhraseInput,
                            unlockPassphrase = unlockPassphrase,
                            unlockVisible = unlockVisible,
                            onRetryPairing = onRetryPairing,
                            onManualCodeChange = onManualCodeChange,
                            onShowManualCodeEntry = onShowManualCodeEntry,
                            onSubmitManualCode = onSubmitManualCode,
                            onShowManualPhraseInput = onShowManualPhraseInput,
                            onUnlockPassphraseChange = onUnlockPassphraseChange,
                            onToggleUnlockVisibility = onToggleUnlockVisibility,
                            onUnlockVault = onUnlockVault,
                            onScanQr = onScanQr,
                            onBack = onBackClick
                        )
                        isRecoveryMode -> AuthRecoveryContent(
                            recoveryPassphrase = recoveryPassphrase,
                            isSubmitting = isSubmitting,
                            onPassphraseChange = onRecoveryPassphraseChange,
                            onRecoverClick = onRecoverClick
                        )
                        else -> AuthLandingContent(
                            hasStoredCredentials = hasStoredCredentials,
                            isSubmitting = isSubmitting,
                            onSignBackIn = onSignBackIn,
                            onLinkDevice = onLinkDevice,
                            onCreateAccount = onCreateAccount,
                            onRecoverAccount = onRecoverAccount
                        )
                    }
                }
            }
        }
    }
}

private fun isRegistrationInProgress(loadingMessage: String?): Boolean {
    if (loadingMessage == null) return false
    return loadingMessage.contains("vault", ignoreCase = true) ||
        loadingMessage.contains("recovery", ignoreCase = true) ||
        loadingMessage.contains("account", ignoreCase = true) ||
        loadingMessage.contains("PoW", ignoreCase = true)
}

@Preview(showBackground = true)
@Composable
private fun AuthScreenContentLandingPreview() {
    MaterialTheme {
        AuthScreenContent(
            state = AuthUiState.Idle,
            serverConfig = ServerConfig("kosh.local", 23342, true),
            hasStoredCredentials = true,
            isLinkingMode = false,
            isRecoveryMode = false,
            isVaultUnlockIntent = false,
            isVaultUnlockSession = false,
            pairingState = null,
            activeMailboxId = null,
            activeQrPayloadJson = null,
            isSessionExpired = false,
            blurRadius = 0.dp,
            expiredOverlayAlpha = 0f,
            showManualCodeEntry = false,
            manualPairingCode = "",
            showManualPhraseInput = false,
            unlockPassphrase = "",
            unlockVisible = false,
            recoveryPassphrase = "",
            onBackClick = {},
            onChangeServer = {},
            onDismissError = {},
            onRetryPairing = {},
            onManualCodeChange = {},
            onShowManualCodeEntry = {},
            onSubmitManualCode = {},
            onShowManualPhraseInput = {},
            onUnlockPassphraseChange = {},
            onToggleUnlockVisibility = {},
            onUnlockVault = { _, _ -> },
            onScanQr = {},
            onRecoveryPassphraseChange = {},
            onRecoverClick = {},
            onSignBackIn = {},
            onLinkDevice = {},
            onCreateAccount = {},
            onRecoverAccount = {}
        )
    }
}
