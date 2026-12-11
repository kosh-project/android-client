package project.kosh.feature.auth.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import project.kosh.core.network.DiscoveredServer
import project.kosh.core.network.ServerConfig
import project.kosh.feature.auth.ServerSetupStage
import project.kosh.feature.auth.ServerSetupUiState

/**
 * Stateless presentation view for [project.kosh.feature.auth.ServerSetupScreen].
 */
@Composable
internal fun ServerSetupScreenContent(
    uiState: ServerSetupUiState,
    discoveredServers: List<DiscoveredServer>,
    serverConfig: ServerConfig,
    showBackButton: Boolean,
    onBackClick: () -> Unit,
    onClearError: () -> Unit,
    onConnect: (host: String, port: Int, useTls: Boolean) -> Unit,
    onConnectAdb: () -> Unit,
    onConnectEmulator: () -> Unit,
    onConfirmVerification: () -> Unit,
    onScanQr: () -> Unit
) {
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
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
            ) {
                ServerSetupTopRow(showBackButton = showBackButton, onBackClick = onBackClick)

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    when (val stage = uiState.stage) {
                        is ServerSetupStage.Locating -> LocateServerContent(
                            discoveredServers = discoveredServers,
                            currentConfig = serverConfig,
                            errorMessage = uiState.probeError,
                            onClearError = onClearError,
                            onConnect = onConnect,
                            onConnectAdb = onConnectAdb,
                            onConnectEmulator = onConnectEmulator
                        )
                        is ServerSetupStage.Probing -> ProbingServerContent(
                            host = stage.host,
                            port = stage.port,
                            isTls = stage.isTls,
                            onCancel = onBackClick
                        )
                        is ServerSetupStage.Verification -> VerificationContent(
                            probeResult = stage.result,
                            onConfirm = onConfirmVerification,
                            onScanQr = onScanQr,
                            onBack = onBackClick
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerSetupTopRow(showBackButton: Boolean, onBackClick: () -> Unit) {
    if (!showBackButton) {
        Spacer(Modifier.statusBarsPadding())
        return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBackClick, modifier = Modifier.size(36.dp)) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun ServerSetupScreenContentPreview() {
    MaterialTheme {
        ServerSetupScreenContent(
            uiState = ServerSetupUiState(),
            discoveredServers = listOf(
                DiscoveredServer(
                    name = "Home NAS",
                    host = "192.168.1.42",
                    port = 23342,
                    isTls = true,
                    hostname = "kosh-nas"
                )
            ),
            serverConfig = ServerConfig("kosh.local", 23342, true),
            showBackButton = true,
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
