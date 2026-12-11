package project.kosh.feature.auth.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import project.kosh.core.network.DiscoveredServer
import project.kosh.core.network.ServerConfig

/**
 * Step 1: Locate server screen showing mDNS-discovered LAN nodes first and tucking manual
 * connection fields and ADB reverse shortcuts inside an expandable accordion.
 */
@Composable
internal fun LocateServerContent(
    discoveredServers: List<DiscoveredServer>,
    currentConfig: ServerConfig,
    errorMessage: String?,
    onClearError: () -> Unit,
    onConnect: (host: String, port: Int, useTls: Boolean) -> Unit,
    onConnectAdb: () -> Unit,
    onConnectEmulator: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    var showAdvancedSettings by rememberSaveable { mutableStateOf(false) }

    var hostInput by remember(currentConfig) {
        val initialHost = if (currentConfig.host.isNotBlank() &&
            currentConfig.host != ServerConfig.DEFAULT_HOST
        ) {
            currentConfig.host
        } else {
            ServerConfig.HOST_MDNS
        }
        mutableStateOf(initialHost)
    }
    var portInput by remember(currentConfig) { mutableStateOf(currentConfig.port.toString()) }
    var tlsInput by remember(currentConfig) { mutableStateOf(true) }

    val parsedPort = portInput.toIntOrNull()
    val isPortValid = parsedPort != null && parsedPort in 1..65535
    val isHostValid = hostInput.isNotBlank()

    fun submitManualConnect() {
        focusManager.clearFocus()
        if (isHostValid && parsedPort != null && parsedPort in 1..65535) {
            onConnect(hostInput, parsedPort, tlsInput)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Connect to server",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Select an auto-discovered node on your Wi-Fi or configure parameters.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(16.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            ProbeErrorBanner(errorMessage = errorMessage, onDismiss = onClearError)
            Spacer(Modifier.height(24.dp))
            NearbyServersSection(discoveredServers = discoveredServers, onConnect = onConnect)
            Spacer(Modifier.height(24.dp))
            AdvancedOptionsHeader(
                expanded = showAdvancedSettings,
                onToggle = { showAdvancedSettings = !showAdvancedSettings }
            )
            AnimatedVisibility(
                visible = showAdvancedSettings,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp)
                ) {
                    DeveloperAdbCard(
                        onConnectAdb = onConnectAdb,
                        onConnectEmulator = onConnectEmulator
                    )
                    Spacer(Modifier.height(20.dp))
                    ManualConnectionForm(
                        hostInput = hostInput,
                        portInput = portInput,
                        tlsInput = tlsInput,
                        isHostValid = isHostValid,
                        isPortValid = isPortValid,
                        onHostChange = { hostInput = it },
                        onPortChange = { portInput = it },
                        onTlsChange = { tlsInput = it },
                        onSelectPreset = { host, port ->
                            hostInput = host
                            portInput = port.toString()
                            tlsInput = true
                        },
                        onSubmitManualConnect = ::submitManualConnect
                    )
                    Spacer(Modifier.height(16.dp))
                }
            }
        }

        BottomConnectAction(
            showAdvancedSettings = showAdvancedSettings,
            discoveredServers = discoveredServers,
            canManualConnect = isHostValid && isPortValid,
            onManualConnect = ::submitManualConnect,
            onConnectPrimaryServer = { primary ->
                onConnect(primary.domain, primary.port, primary.isTls)
            },
            onShowManualOptions = { showAdvancedSettings = true }
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun LocateServerContentPreview() {
    MaterialTheme {
        LocateServerContent(
            discoveredServers = listOf(
                DiscoveredServer(
                    name = "Home NAS",
                    host = "192.168.1.42",
                    port = 23342,
                    isTls = true,
                    hostname = "kosh-nas"
                )
            ),
            currentConfig = ServerConfig("kosh.local", 23342, true),
            errorMessage = null,
            onClearError = {},
            onConnect = { _, _, _ -> },
            onConnectAdb = {},
            onConnectEmulator = {}
        )
    }
}
