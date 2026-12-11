package project.kosh.feature.auth

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import project.kosh.core.auth.PairingState
import project.kosh.core.network.ServerConfig
import project.kosh.feature.auth.ui.AuthScreenContent
import project.kosh.feature.auth.ui.rememberPairingExpiryVisualState

/**
 * Primary authentication route orchestrating sign-in, account creation, recovery, and device
 * pairing workflows, delegating stateless rendering to [AuthScreenContent].
 */
@Composable
fun AuthScreen(
    viewModel: AuthViewModel = hiltViewModel(),
    onChangeServer: () -> Unit = {},
    onAuthSuccess: () -> Unit,
    onRegisterSuccess: () -> Unit = onAuthSuccess
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val serverConfig by viewModel.serverConfig.collectAsStateWithLifecycle()
    val hasStoredCredentials by viewModel.hasStoredCredentials.collectAsStateWithLifecycle()
    val pairingState by viewModel.pairingState.collectAsStateWithLifecycle()
    val activePairingSession by viewModel.activePairingSession.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val unlockRequiredState = state as? AuthUiState.VaultUnlockRequired
    val isVaultUnlockIntent = unlockRequiredState != null

    var isRecoveryMode by remember { mutableStateOf(false) }
    var isLinkingMode by remember { mutableStateOf(false) }
    var isVaultUnlockSession by remember { mutableStateOf(false) }
    var recoveryPassphrase by remember { mutableStateOf("") }
    var showScannerDialog by remember { mutableStateOf(false) }
    var showManualPhraseInput by remember { mutableStateOf(false) }
    var showManualCodeEntry by remember { mutableStateOf(false) }
    var manualPairingCode by remember { mutableStateOf("") }
    var unlockPassphrase by remember { mutableStateOf("") }
    var unlockVisible by remember { mutableStateOf(false) }

    val expiryVisuals = rememberPairingExpiryVisualState(activePairingSession, pairingState)

    fun exitSubMode() {
        if (isLinkingMode) {
            isLinkingMode = false
            showManualPhraseInput = false
            showManualCodeEntry = false
            manualPairingCode = ""
            if (isVaultUnlockIntent || isVaultUnlockSession) {
                isVaultUnlockSession = false
                viewModel.cancelVaultUnlock()
            }
            viewModel.cancelDevicePairing()
        } else if (isRecoveryMode) {
            isRecoveryMode = false
            viewModel.resetState()
        }
    }

    LaunchedEffect(Unit) {
        viewModel.refreshStoredCredentials()
    }

    LaunchedEffect(state) {
        when (val current = state) {
            is AuthUiState.VaultUnlockRequired -> {
                isVaultUnlockSession = true
                if (!isLinkingMode) {
                    isLinkingMode = true
                    viewModel.startDevicePairing()
                }
            }
            is AuthUiState.Success -> {
                if (current.isNewRegistration && !isVaultUnlockSession) {
                    if (current.recoveryWords == null) onRegisterSuccess()
                } else {
                    onAuthSuccess()
                }
            }
            else -> Unit
        }
    }

    BackHandler(isLinkingMode || isRecoveryMode, onBack = ::exitSubMode)

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            showScannerDialog = true
        } else {
            Toast.makeText(
                context,
                "Camera permission is required to scan pairing QR code",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val successState = state as? AuthUiState.Success
    if (successState != null &&
        successState.isNewRegistration &&
        successState.recoveryWords != null
    ) {
        RecoveryBackupScreen(
            words = successState.recoveryWords,
            serverHost = serverConfig.baseUrl,
            onProceed = onRegisterSuccess
        )
        return
    }

    val activeMailboxId = activePairingSession?.mailboxId
        ?: (pairingState as? PairingState.Ready)?.mailboxId
        ?: (pairingState as? PairingState.AwaitingJoin)?.mailboxId
    val activeQrPayloadJson = activePairingSession?.qrPayloadJson
        ?: (pairingState as? PairingState.Ready)?.qrPayloadJson
        ?: (pairingState as? PairingState.AwaitingJoin)?.qrPayloadJson

    AuthScreenContent(
        state = state,
        serverConfig = serverConfig,
        hasStoredCredentials = hasStoredCredentials,
        isLinkingMode = isLinkingMode,
        isRecoveryMode = isRecoveryMode,
        isVaultUnlockIntent = isVaultUnlockIntent,
        isVaultUnlockSession = isVaultUnlockSession,
        pairingState = pairingState,
        activeMailboxId = activeMailboxId,
        activeQrPayloadJson = activeQrPayloadJson,
        isSessionExpired = expiryVisuals.isExpired,
        blurRadius = expiryVisuals.blurRadius,
        expiredOverlayAlpha = expiryVisuals.overlayAlpha,
        showManualCodeEntry = showManualCodeEntry,
        manualPairingCode = manualPairingCode,
        showManualPhraseInput = showManualPhraseInput,
        unlockPassphrase = unlockPassphrase,
        unlockVisible = unlockVisible,
        recoveryPassphrase = recoveryPassphrase,
        onBackClick = ::exitSubMode,
        onChangeServer = onChangeServer,
        onDismissError = { viewModel.resetState() },
        onRetryPairing = { viewModel.startDevicePairing() },
        onManualCodeChange = { manualPairingCode = it },
        onShowManualCodeEntry = { showManualCodeEntry = it },
        onSubmitManualCode = {
            viewModel.linkWithPairingCode(manualPairingCode)
            showManualCodeEntry = false
            manualPairingCode = ""
        },
        onShowManualPhraseInput = { showManualPhraseInput = it },
        onUnlockPassphraseChange = { unlockPassphrase = it },
        onToggleUnlockVisibility = { unlockVisible = !unlockVisible },
        onUnlockVault = { wrappedKey, phrase ->
            focusManager.clearFocus()
            viewModel.unlockVault(wrappedKey, phrase)
        },
        onScanQr = {
            val hasPermission = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
            if (hasPermission) {
                showScannerDialog = true
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        },
        onRecoveryPassphraseChange = { recoveryPassphrase = it },
        onRecoverClick = {
            focusManager.clearFocus()
            viewModel.recoverWithPassphrase(recoveryPassphrase)
        },
        onSignBackIn = {
            focusManager.clearFocus()
            viewModel.loginWithPasskey(activityContext = context)
        },
        onLinkDevice = {
            focusManager.clearFocus()
            viewModel.resetState()
            isLinkingMode = true
            viewModel.startDevicePairing()
        },
        onCreateAccount = {
            focusManager.clearFocus()
            viewModel.registerWithPasskey(activityContext = context)
        },
        onRecoverAccount = {
            viewModel.resetState()
            isRecoveryMode = true
        }
    )

    if (showScannerDialog) {
        QrCameraScannerDialog(
            onDismiss = { showScannerDialog = false },
            onScanned = { _, rawValue ->
                showScannerDialog = false
                if (rawValue != null) {
                    viewModel.linkWithScannedQr(rawValue)
                }
            }
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun AuthScreenPreview() {
    MaterialTheme {
        AuthScreenContent(
            state = AuthUiState.Idle,
            serverConfig = ServerConfig("kosh.local", 23342, true),
            hasStoredCredentials = false,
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
