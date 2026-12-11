package project.kosh.feature.auth.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import project.kosh.core.auth.PairingState
import project.kosh.feature.auth.AuthUiState

/**
 * Out-of-band ECDH device pairing and vault key retrieval screen.
 *
 * Displays the ephemeral Crockford Base32 mailbox code and pairing QR code with animated expiry
 * blurring, plus optional manual code entry and recovery-phrase fallback when unlocking a passkey
 * session on a new device.
 */
@Composable
internal fun AuthDeviceLinkingContent(
    isVaultUnlockIntent: Boolean,
    isVaultUnlockSession: Boolean,
    hasStoredCredentials: Boolean,
    pairingState: PairingState?,
    currentMailboxId: String?,
    currentQrJson: String?,
    isSessionExpired: Boolean,
    blurRadius: Dp,
    expiredOverlayAlpha: Float,
    showManualCodeEntry: Boolean,
    manualPairingCode: String,
    unlockRequiredState: AuthUiState.VaultUnlockRequired?,
    showManualPhraseInput: Boolean,
    unlockPassphrase: String,
    unlockVisible: Boolean,
    onRetryPairing: () -> Unit,
    onManualCodeChange: (String) -> Unit,
    onShowManualCodeEntry: (Boolean) -> Unit,
    onSubmitManualCode: () -> Unit,
    onShowManualPhraseInput: (Boolean) -> Unit,
    onUnlockPassphraseChange: (String) -> Unit,
    onToggleUnlockVisibility: () -> Unit,
    onUnlockVault: (wrappedVaultKey: String, passphrase: String) -> Unit,
    onScanQr: () -> Unit,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            LinkingHeader(
                isVaultUnlockIntent = isVaultUnlockIntent,
                hasStoredCredentials = hasStoredCredentials
            )
            Spacer(Modifier.height(12.dp))

            val isPairingError = pairingState is PairingState.Error && !isSessionExpired
            when {
                isPairingError -> {
                    PairingErrorCard(
                        message = pairingState.message,
                        onRetry = onRetryPairing
                    )
                }
                currentMailboxId != null && currentQrJson != null -> {
                    PairingCodeAndQrDisplay(
                        mailboxId = currentMailboxId,
                        qrJson = currentQrJson,
                        pairingState = pairingState,
                        isSessionExpired = isSessionExpired,
                        blurRadius = blurRadius,
                        expiredOverlayAlpha = expiredOverlayAlpha,
                        onRecreateMailbox = onRetryPairing
                    )
                }
                else -> PreparingPairingSpinner()
            }

            Spacer(Modifier.height(16.dp))

            if (showManualCodeEntry) {
                ManualPairingCodeCard(
                    manualPairingCode = manualPairingCode,
                    onCodeChange = onManualCodeChange,
                    onCancel = {
                        onShowManualCodeEntry(false)
                        onManualCodeChange("")
                    },
                    onJoin = onSubmitManualCode
                )
            }

            if (unlockRequiredState != null && showManualPhraseInput) {
                VaultUnlockPhraseCard(
                    unlockRequiredState = unlockRequiredState,
                    unlockPassphrase = unlockPassphrase,
                    unlockVisible = unlockVisible,
                    onPassphraseChange = onUnlockPassphraseChange,
                    onToggleVisibility = onToggleUnlockVisibility,
                    onUnlock = {
                        onUnlockVault(unlockRequiredState.wrappedVaultKey, unlockPassphrase)
                    }
                )
            }
        }

        LinkingBottomActions(
            showManualCodeEntry = showManualCodeEntry,
            canEnterRecoveryPhrase = unlockRequiredState != null && !showManualPhraseInput,
            isVaultUnlockSession = isVaultUnlockIntent || isVaultUnlockSession,
            onScanQr = onScanQr,
            onEnterCodeClick = { onShowManualCodeEntry(true) },
            onEnterPhraseClick = { onShowManualPhraseInput(true) },
            onBack = onBack
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun AuthDeviceLinkingContentReadyPreview() {
    MaterialTheme {
        AuthDeviceLinkingContent(
            isVaultUnlockIntent = false,
            isVaultUnlockSession = false,
            hasStoredCredentials = false,
            pairingState = PairingState.Ready(
                mailboxId = "ABCD2345",
                qrPayloadJson = """{"mailbox_id":"ABCD2345","mode":"receiver"}""",
                expiresInSeconds = 300
            ),
            currentMailboxId = "ABCD2345",
            currentQrJson = """{"mailbox_id":"ABCD2345","mode":"receiver"}""",
            isSessionExpired = false,
            blurRadius = 0.dp,
            expiredOverlayAlpha = 0f,
            showManualCodeEntry = false,
            manualPairingCode = "",
            unlockRequiredState = null,
            showManualPhraseInput = false,
            unlockPassphrase = "",
            unlockVisible = false,
            onRetryPairing = {},
            onManualCodeChange = {},
            onShowManualCodeEntry = {},
            onSubmitManualCode = {},
            onShowManualPhraseInput = {},
            onUnlockPassphraseChange = {},
            onToggleUnlockVisibility = {},
            onUnlockVault = { _, _ -> },
            onScanQr = {},
            onBack = {}
        )
    }
}
