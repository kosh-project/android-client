package project.kosh.feature.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import project.kosh.core.network.CertificateProbeResult
import project.kosh.core.network.CertificateProber
import project.kosh.core.network.DiscoveredServer
import project.kosh.core.network.MdnsDiscoveryManager
import project.kosh.core.network.ServerConfig
import project.kosh.core.network.ServerConfigurationStore
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.net.ssl.SSLException

/**
 * Discrete progression steps for server discovery and TOFU certificate verification.
 */
sealed interface ServerSetupStage {
    /** Step 1: User locates the server via mDNS discovery or manual configuration. */
    data object Locating : ServerSetupStage

    /** Active probing in flight to GET `/health` and capture the leaf X.509 certificate. */
    data class Probing(val host: String, val port: Int, val isTls: Boolean) : ServerSetupStage

    /** Step 2: Server responded. Display certificate fingerprint and SAS words for check. */
    data class Verification(val result: CertificateProbeResult) : ServerSetupStage
}

/**
 * Immutable UI state for the server discovery and TOFU verification screen.
 */
data class ServerSetupUiState(
    val stage: ServerSetupStage = ServerSetupStage.Locating,
    val probeError: String? = null,
    val showMismatchDialog: Boolean = false,
    val mismatchScannedText: String? = null,
    val isVerified: Boolean = false
)

/**
 * ViewModel orchestrating initial server discovery, connectivity probing, and Trust-On-First-Use
 * (TOFU) X.509 certificate fingerprint pinning.
 */
@HiltViewModel
class ServerSetupViewModel @Inject constructor(
    private val certificateProber: CertificateProber,
    private val serverConfigStore: ServerConfigurationStore,
    mdnsDiscoveryManager: MdnsDiscoveryManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(ServerSetupUiState())
    val uiState: StateFlow<ServerSetupUiState> = _uiState.asStateFlow()

    val serverConfig: StateFlow<ServerConfig> = serverConfigStore.serverConfig

    val discoveredServers: StateFlow<List<DiscoveredServer>> =
        mdnsDiscoveryManager.discoverServers().stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    /**
     * Initiates probing against the chosen server endpoint.
     */
    fun selectAndProbeServer(host: String, port: Int, useTls: Boolean) {
        val cleanHost = host.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .trimEnd('/')

        if (cleanHost.isBlank() || port !in 1..65535) {
            _uiState.value = _uiState.value.copy(
                stage = ServerSetupStage.Locating,
                probeError = "Please enter a valid host and port (1 - 65535)."
            )
            return
        }

        registerMatchedMdnsHost(cleanHost)
        launchProbe(
            host = cleanHost,
            port = port,
            isTls = useTls,
            probe = { certificateProber.probeServer(cleanHost, port, useTls) },
            mapError = { error -> mapDirectProbeError(cleanHost, port, error) }
        )
    }

    /**
     * Connects to a local server over ADB port-forwarding (`127.0.0.1:23342`).
     */
    fun connectAdb(port: Int = ServerConfig.PORT_DEV) {
        val host = ServerConfig.HOST_LOCALHOST
        launchProbe(
            host = host,
            port = port,
            isTls = false,
            probe = { certificateProber.autoProbe(host, port) },
            mapError = { error -> mapAdbError(host, port, error) }
        )
    }

    /**
     * Connects to a host machine server from inside an Android Emulator (`10.0.2.2:23342`).
     */
    fun connectEmulator(port: Int = ServerConfig.PORT_DEV) {
        val host = ServerConfig.HOST_EMULATOR
        launchProbe(
            host = host,
            port = port,
            isTls = false,
            probe = { certificateProber.autoProbe(host, port) },
            mapError = { error -> mapEmulatorError(host, port, error) }
        )
    }

    /**
     * Verifies a scanned QR payload or SAS word sequence against the active probed fingerprint.
     */
    fun verifyScannedFingerprint(rawBytes: ByteArray?, rawValue: String?) {
        val currentStage = _uiState.value.stage as? ServerSetupStage.Verification ?: return
        val actual = currentStage.result.fingerprintBytes
        if (actual.size != 32) return

        val outcome = ScannedFingerprintMatcher.evaluate(
            expectedFingerprint = actual,
            expectedSasWords = currentStage.result.sasWords,
            rawBytes = rawBytes,
            rawValue = rawValue
        )
        when (outcome) {
            is FingerprintMatchOutcome.Matched -> confirmVerification()
            is FingerprintMatchOutcome.Mismatched -> {
                _uiState.value = _uiState.value.copy(
                    showMismatchDialog = true,
                    mismatchScannedText = outcome.scannedPreview
                )
            }
        }
    }

    /**
     * Confirms certificate authenticity and persists the pinned SHA-256 fingerprint.
     */
    fun confirmVerification() {
        val currentStage = _uiState.value.stage as? ServerSetupStage.Verification ?: return
        val probe = currentStage.result

        serverConfigStore.updateServer(
            host = probe.host,
            port = probe.port,
            useTls = probe.isTls,
            pinnedCertFingerprintSha256 = if (probe.isTls) probe.fingerprintBytes else null
        )
        _uiState.value = _uiState.value.copy(
            isVerified = true,
            showMismatchDialog = false
        )
    }

    fun backToLocating() {
        _uiState.value = ServerSetupUiState(
            stage = ServerSetupStage.Locating,
            probeError = null,
            showMismatchDialog = false
        )
    }

    fun dismissMismatchDialog() {
        _uiState.value = _uiState.value.copy(showMismatchDialog = false)
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(probeError = null)
    }

    private fun launchProbe(
        host: String,
        port: Int,
        isTls: Boolean,
        probe: suspend () -> Result<CertificateProbeResult>,
        mapError: (Throwable) -> String
    ) {
        _uiState.value = ServerSetupUiState(
            stage = ServerSetupStage.Probing(host, port, isTls),
            probeError = null
        )

        viewModelScope.launch {
            val result = probe()
            result.onSuccess { probeResult ->
                _uiState.value = ServerSetupUiState(
                    stage = ServerSetupStage.Verification(probeResult),
                    probeError = null
                )
            }.onFailure { error ->
                if (error is CancellationException) throw error
                _uiState.value = ServerSetupUiState(
                    stage = ServerSetupStage.Locating,
                    probeError = mapError(error)
                )
            }
        }
    }

    private fun registerMatchedMdnsHost(cleanHost: String) {
        val matchedServer = discoveredServers.value.firstOrNull { server ->
            server.domain.equals(cleanHost, ignoreCase = true) ||
                server.name.equals(cleanHost, ignoreCase = true) ||
                "${server.name}.local".equals(cleanHost, ignoreCase = true) ||
                server.host.equals(cleanHost, ignoreCase = true)
        } ?: return

        serverConfigStore.registerHostIp(cleanHost, matchedServer.host)
        serverConfigStore.registerHostIp(matchedServer.domain, matchedServer.host)
        serverConfigStore.registerHostIp(matchedServer.name, matchedServer.host)
        matchedServer.hostname?.takeIf { it.isNotBlank() }?.let { hostname ->
            serverConfigStore.registerHostIp(hostname, matchedServer.host)
        }
    }

    private fun mapDirectProbeError(host: String, port: Int, error: Throwable): String =
        when (error) {
            is ConnectException ->
                "Connection refused at $host:$port. Verify the server is running."
            is SocketTimeoutException ->
                "Connection timed out connecting to $host:$port."
            is UnknownHostException ->
                "Host unresolvable: $host. Ensure your device is on the same Wi-Fi network."
            is SSLException ->
                "TLS handshake failure: ${error.message ?: error.javaClass.simpleName}"
            else -> error.message ?: "Failed to connect to server."
        }

    private fun mapAdbError(host: String, port: Int, error: Throwable): String =
        when (error) {
            is ConnectException ->
                "Connection refused at $host:$port. Run 'adb reverse tcp:$port tcp:$port' on host."
            is SocketTimeoutException ->
                "Connection timed out at $host:$port via ADB. Check USB cable and port forward."
            else -> error.message ?: "Failed to connect to local server via ADB."
        }

    private fun mapEmulatorError(host: String, port: Int, error: Throwable): String =
        when (error) {
            is ConnectException ->
                "Connection refused at $host:$port. " +
                    "Verify host server listens on 0.0.0.0/127.0.0.1."
            else -> error.message ?: "Failed to connect to emulator host."
        }
}
