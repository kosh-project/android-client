package project.kosh.feature.auth

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import project.kosh.core.auth.AuthRepository
import project.kosh.core.auth.DevicePairingManager
import project.kosh.core.auth.PairingState
import project.kosh.core.auth.PasskeyAuthManager
import project.kosh.core.auth.SessionManager
import project.kosh.core.crypto.IdentityManager
import project.kosh.core.crypto.MasterVaultKey
import project.kosh.core.database.UserDataPurgeCoordinator
import project.kosh.core.network.DiscoveredServer
import project.kosh.core.network.MdnsDiscoveryManager
import project.kosh.core.network.PingResult
import project.kosh.core.network.ServerConfig
import project.kosh.core.network.ServerConfigurationStore
import project.kosh.core.network.ServerHealthPinger
import javax.inject.Inject

/**
 * ViewModel orchestrating password, passkey, recovery-phrase, and device-pairing authentication.
 *
 * Implements Unidirectional Data Flow (UDF) via [state], delegating credential flows to
 * [AuthAccountCoordinator], [AuthPasskeyCoordinator], and [AuthPairingCoordinator].
 */
@HiltViewModel
class AuthViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    @Suppress("unused") private val identityManager: IdentityManager,
    private val passkeyAuthManager: PasskeyAuthManager,
    private val serverConfigStore: ServerConfigurationStore,
    mdnsDiscoveryManager: MdnsDiscoveryManager,
    private val serverHealthPinger: ServerHealthPinger,
    devicePairingManager: DevicePairingManager,
    sessionManager: SessionManager? = null,
    userDataPurgeCoordinator: UserDataPurgeCoordinator? = null
) : ViewModel() {

    /** Dispatcher used for CPU-heavy Argon2id vault key unwrapping; exposed internal for tests. */
    internal var defaultDispatcher: CoroutineDispatcher = Dispatchers.Default

    private val _state = MutableStateFlow<AuthUiState>(AuthUiState.Idle)
    val state: StateFlow<AuthUiState> = _state.asStateFlow()

    private val _pingState = MutableStateFlow<PingUiState>(PingUiState.Idle)
    val pingState: StateFlow<PingUiState> = _pingState.asStateFlow()

    val serverConfig: StateFlow<ServerConfig> = serverConfigStore.serverConfig

    val discoveredServers: StateFlow<List<DiscoveredServer>> =
        mdnsDiscoveryManager.discoverServers().stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    private val _hasStoredCredentials = MutableStateFlow(computeHasStoredCredentials())
    val hasStoredCredentials: StateFlow<Boolean> = _hasStoredCredentials.asStateFlow()

    private val accountCoordinator = AuthAccountCoordinator(
        scope = viewModelScope,
        authRepository = authRepository,
        passkeyAuthManager = passkeyAuthManager,
        sessionManager = sessionManager,
        userDataPurgeCoordinator = userDataPurgeCoordinator,
        onRefreshCredentials = ::refreshStoredCredentials,
        writeAuthState = { _state.value = it }
    )

    private val passkeyCoordinator = AuthPasskeyCoordinator(
        scope = viewModelScope,
        defaultDispatcherProvider = { defaultDispatcher },
        authRepository = authRepository,
        passkeyAuthManager = passkeyAuthManager,
        onAccountTransition = ::handleAccountTransition,
        onClearLocalPasskeys = accountCoordinator::clearLocalPasskeys,
        onRefreshCredentials = ::refreshStoredCredentials,
        readAuthState = { _state.value },
        writeAuthState = { _state.value = it }
    )

    private val pairingCoordinator = AuthPairingCoordinator(
        scope = viewModelScope,
        authRepository = authRepository,
        devicePairingManager = devicePairingManager,
        serverConfigStore = serverConfigStore,
        onAccountTransition = ::handleAccountTransition,
        onRefreshCredentials = ::refreshStoredCredentials,
        readAuthState = { _state.value },
        writeAuthState = { _state.value = it }
    )

    val pairingState: StateFlow<PairingState?> = pairingCoordinator.pairingState
    val activePairingSession: StateFlow<ActivePairingSession?> =
        pairingCoordinator.activePairingSession
    val lastRegistrationTicket: StateFlow<String?> = pairingCoordinator.lastRegistrationTicket

    fun refreshStoredCredentials() {
        _hasStoredCredentials.value = computeHasStoredCredentials()
    }

    internal suspend fun handleAccountTransition(
        vaultKey: MasterVaultKey?,
        isNewAccount: Boolean
    ) = accountCoordinator.handleAccountTransition(vaultKey, isNewAccount)

    fun login(username: String, passphrase: String) =
        accountCoordinator.login(username, passphrase)

    fun register(username: String, passphrase: String) =
        accountCoordinator.register(username, passphrase)

    fun recoverWithPassphrase(recoveryPassphrase: String) =
        accountCoordinator.recoverWithPassphrase(recoveryPassphrase)

    fun loginWithPasskey(activityContext: Context, passphrase: String? = null) =
        passkeyCoordinator.loginWithPasskey(activityContext, passphrase)

    fun registerWithPasskey(
        activityContext: Context,
        @Suppress("UNUSED_PARAMETER") deviceNickname: String? = null
    ) = passkeyCoordinator.registerWithPasskey(activityContext)

    fun unlockVault(wrappedVaultKey: String, passphrase: String) =
        passkeyCoordinator.unlockVault(wrappedVaultKey, passphrase)

    fun enrollPasskeyWithTicket(
        activityContext: Context,
        registrationTicket: String,
        deviceNickname: String? = null
    ) = passkeyCoordinator.enrollPasskeyWithTicket(
        activityContext,
        registrationTicket,
        deviceNickname
    )

    fun cancelVaultUnlock() {
        pairingCoordinator.cancelActiveJob()
        if (_state.value is AuthUiState.VaultUnlockRequired) {
            authRepository.logout()
        }
        _state.value = AuthUiState.Idle
    }

    fun updateServerConfig(host: String, port: Int, useTls: Boolean) {
        serverConfigStore.updateServer(host.trim(), port, useTls)
    }

    fun resetServerConfigToDefault() {
        serverConfigStore.updateServer(
            ServerConfig.DEFAULT_HOST,
            ServerConfig.DEFAULT_PORT,
            ServerConfig.DEFAULT_USE_TLS
        )
    }

    fun pingServer(host: String, port: Int, useTls: Boolean) {
        val cleanHost = host.trim()
        if (cleanHost.isBlank() || port !in 1..65535) {
            _pingState.value = PingUiState.Error("Invalid host or port", useTls)
            return
        }

        viewModelScope.launch {
            _pingState.value = PingUiState.Pinging
            val result = serverHealthPinger.ping(cleanHost, port, useTls)
            _pingState.value = when (result) {
                is PingResult.Success -> PingUiState.Success(
                    latencyMs = result.latencyMs,
                    statusCode = result.statusCode,
                    isTls = result.isTls
                )
                is PingResult.Failure -> PingUiState.Error(
                    message = result.error,
                    isTls = result.isTls
                )
            }
        }
    }

    fun resetPingState() {
        _pingState.value = PingUiState.Idle
    }

    fun resetState() {
        _state.value = AuthUiState.Idle
    }

    fun startDevicePairing() = pairingCoordinator.startDevicePairing()

    fun linkWithScannedQr(qrJson: String) = pairingCoordinator.linkWithScannedQr(qrJson)

    fun linkWithPairingCode(code: String) = pairingCoordinator.linkWithPairingCode(code)

    fun cancelDevicePairing() = pairingCoordinator.cancelDevicePairing()

    override fun onCleared() {
        super.onCleared()
        pairingCoordinator.cancelActiveJob()
    }

    private fun computeHasStoredCredentials(): Boolean =
        passkeyAuthManager.hasEnrolledPasskeys() || authRepository.hasStoredCredentials()
}

/**
 * Snapshot of an active ephemeral pairing session for display and animated blur lifecycle.
 */
typealias ActivePairingSession = project.kosh.core.model.ActivePairingSession
