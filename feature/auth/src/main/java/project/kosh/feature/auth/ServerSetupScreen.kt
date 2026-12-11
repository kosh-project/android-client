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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import project.kosh.core.network.ServerConfig
import project.kosh.feature.auth.ui.ServerFingerprintMismatchDialog
import project.kosh.feature.auth.ui.ServerSetupScreenContent

/**
 * Route orchestrating server discovery and Trust-On-First-Use (TOFU) certificate verification,
 * delegating stateless rendering to [ServerSetupScreenContent].
 */
@Composable
fun ServerSetupScreen(
    viewModel: ServerSetupViewModel = hiltViewModel(),
    onServerVerified: () -> Unit,
    onBack: (() -> Unit)? = null
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val discoveredServers by viewModel.discoveredServers.collectAsStateWithLifecycle()
    val serverConfig by viewModel.serverConfig.collectAsStateWithLifecycle()

    val context = LocalContext.current
    var showScannerDialog by rememberSaveable { mutableStateOf(false) }

    fun handleBack() {
        if (uiState.stage !is ServerSetupStage.Locating) {
            viewModel.backToLocating()
        } else {
            onBack?.invoke()
        }
    }

    BackHandler(onBack = ::handleBack)

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            showScannerDialog = true
        } else {
            Toast.makeText(
                context,
                "Camera permission is required to scan the server pairing QR code",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    LaunchedEffect(uiState.isVerified) {
        if (uiState.isVerified) {
            onServerVerified()
        }
    }

    ServerSetupScreenContent(
        uiState = uiState,
        discoveredServers = discoveredServers,
        serverConfig = serverConfig,
        showBackButton = uiState.stage !is ServerSetupStage.Locating || onBack != null,
        onBackClick = ::handleBack,
        onClearError = { viewModel.clearError() },
        onConnect = { host, port, tls -> viewModel.selectAndProbeServer(host, port, tls) },
        onConnectAdb = { viewModel.connectAdb() },
        onConnectEmulator = { viewModel.connectEmulator() },
        onConfirmVerification = { viewModel.confirmVerification() },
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
        }
    )

    if (uiState.showMismatchDialog) {
        ServerFingerprintMismatchDialog(
            scannedText = uiState.mismatchScannedText,
            onDismiss = { viewModel.dismissMismatchDialog() },
            onChooseAnotherServer = { viewModel.backToLocating() }
        )
    }

    if (showScannerDialog) {
        QrCameraScannerDialog(
            onDismiss = { showScannerDialog = false },
            onScanned = { rawBytes, rawValue ->
                showScannerDialog = false
                viewModel.verifyScannedFingerprint(rawBytes, rawValue)
            }
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun ServerSetupScreenPreview() {
    MaterialTheme {
        ServerSetupScreenContent(
            uiState = ServerSetupUiState(),
            discoveredServers = emptyList(),
            serverConfig = ServerConfig("kosh.local", 23342, true),
            showBackButton = false,
            onBackClick = {},
            onClearError = {},
            onConnect = { _, _, _ -> },
            onConnectAdb = {},
            onConnectEmulator = {},
            onConfirmVerification = {},
            onScanQr = {}
        )
    }
}
