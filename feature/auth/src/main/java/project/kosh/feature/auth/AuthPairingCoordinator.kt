package project.kosh.feature.auth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import project.kosh.core.auth.AuthRepository
import project.kosh.core.auth.DevicePairingManager
import project.kosh.core.auth.PairingState
import project.kosh.core.crypto.MasterVaultKey
import project.kosh.core.model.ActivePairingSession
import project.kosh.core.model.NetworkResult
import project.kosh.core.model.PairingQrPayload
import project.kosh.core.network.ServerConfigurationStore

/**
 * Coordinates Flow A/B device pairing jobs, QR/code fulfillment, and session telemetry for
 * [AuthViewModel].
 */
internal class AuthPairingCoordinator(
    private val scope: CoroutineScope,
    private val authRepository: AuthRepository,
    private val devicePairingManager: DevicePairingManager,
    serverConfigStore: ServerConfigurationStore,
    private val onAccountTransition: suspend (MasterVaultKey?, Boolean) -> Unit,
    private val onRefreshCredentials: () -> Unit,
    private val readAuthState: () -> AuthUiState,
    private val writeAuthState: (AuthUiState) -> Unit
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val qrFulfiller = PairingQrFulfiller(devicePairingManager, serverConfigStore)
    private var pairingJob: Job? = null

    private val _pairingState = MutableStateFlow<PairingState?>(null)
    val pairingState: StateFlow<PairingState?> = _pairingState.asStateFlow()

    private val _activePairingSession = MutableStateFlow<ActivePairingSession?>(null)
    val activePairingSession: StateFlow<ActivePairingSession?> =
        _activePairingSession.asStateFlow()

    private val _lastRegistrationTicket = MutableStateFlow<String?>(null)
    val lastRegistrationTicket: StateFlow<String?> = _lastRegistrationTicket.asStateFlow()

    fun startDevicePairing() {
        pairingJob?.cancel()
        pairingJob = scope.launch {
            _pairingState.value = null
            _activePairingSession.value = null
            val pendingUnlock = readAuthState() as? AuthUiState.VaultUnlockRequired
            val wasVaultUnlock = pendingUnlock != null
            if (!wasVaultUnlock) {
                writeAuthState(AuthUiState.Idle)
            }

            try {
                collectPairingFlow(
                    flow = devicePairingManager.startReceiverFlow(),
                    wasVaultUnlock = wasVaultUnlock,
                    pendingUnlock = pendingUnlock
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _pairingState.value = PairingState.Error("Device pairing failed: ${e.message}", e)
                emitPairingFailure(pendingUnlock, "Pairing failed: ${e.message}")
            }
        }
    }

    fun linkWithScannedQr(qrJson: String) {
        pairingJob?.cancel()
        pairingJob = scope.launch {
            val pendingUnlock = readAuthState() as? AuthUiState.VaultUnlockRequired
            val wasVaultUnlock = pendingUnlock != null
            writeAuthState(AuthUiState.Loading("Processing pairing code..."))

            try {
                val payload = json.decodeFromString<PairingQrPayload>(qrJson)
                if (authRepository.hasVaultKey()) {
                    writeAuthState(
                        when (val result = qrFulfiller.fulfill(payload)) {
                            is NetworkResult.Success -> {
                                AuthUiState.Success(isNewRegistration = false)
                            }
                            is NetworkResult.Failure -> AuthUiState.Error(
                                "Failed to fulfill pairing: ${result.userMessage}"
                            )
                        }
                    )
                } else {
                    _pairingState.value = PairingState.AwaitingFulfillment
                    collectPairingFlow(
                        flow = devicePairingManager.startJoinFlow(
                            mailboxId = payload.mailboxId,
                            host = payload.host,
                            port = payload.port,
                            fingerprint = payload.fingerprint
                        ),
                        wasVaultUnlock = wasVaultUnlock,
                        pendingUnlock = pendingUnlock
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val normalizedCode = normalizePairingCode(qrJson)
                if (normalizedCode.length == PAIRING_CODE_LENGTH) {
                    linkWithPairingCode(normalizedCode)
                } else {
                    emitPairingFailure(pendingUnlock, "Invalid pairing QR code: ${e.message}")
                }
            }
        }
    }

    fun linkWithPairingCode(code: String) {
        val cleanCode = normalizePairingCode(code)
        val pendingUnlock = readAuthState() as? AuthUiState.VaultUnlockRequired
        if (cleanCode.length != PAIRING_CODE_LENGTH) {
            emitPairingFailure(pendingUnlock, "Pairing code must be 8 characters")
            return
        }

        pairingJob?.cancel()
        pairingJob = scope.launch {
            if (authRepository.hasVaultKey()) {
                writeAuthState(AuthUiState.Loading("Fulfilling pairing session..."))
                writeAuthState(
                    when (val result = devicePairingManager.fulfillSenderWithCode(cleanCode)) {
                        is NetworkResult.Success -> AuthUiState.Success(isNewRegistration = false)
                        is NetworkResult.Failure -> AuthUiState.Error(
                            "Failed to fulfill pairing: ${result.userMessage}"
                        )
                    }
                )
            } else {
                _pairingState.value = PairingState.AwaitingFulfillment
                collectPairingFlow(
                    flow = devicePairingManager.startJoinFlow(mailboxId = cleanCode),
                    wasVaultUnlock = pendingUnlock != null,
                    pendingUnlock = pendingUnlock
                )
            }
        }
    }

    fun cancelDevicePairing() {
        cancelActiveJob()
        _activePairingSession.value = null
        if (readAuthState() !is AuthUiState.VaultUnlockRequired) {
            writeAuthState(AuthUiState.Idle)
        }
    }

    fun cancelActiveJob() {
        pairingJob?.cancel()
        pairingJob = null
        val currentPairing = _pairingState.value
        if (currentPairing is PairingState.Success) {
            currentPairing.vaultKey.close()
        }
        _pairingState.value = null
    }

    private suspend fun collectPairingFlow(
        flow: Flow<PairingState>,
        wasVaultUnlock: Boolean,
        pendingUnlock: AuthUiState.VaultUnlockRequired?
    ) {
        flow.collect { stateUpdate ->
            publishActiveSessionIfPresent(stateUpdate)
            _pairingState.value = stateUpdate

            when (stateUpdate) {
                is PairingState.Success -> {
                    stateUpdate.registrationTicket?.let { _lastRegistrationTicket.value = it }
                    onAccountTransition(stateUpdate.vaultKey, false)
                    onRefreshCredentials()
                    val isNewDevice =
                        !wasVaultUnlock && !stateUpdate.registrationTicket.isNullOrBlank()
                    writeAuthState(AuthUiState.Success(isNewRegistration = isNewDevice))
                }
                is PairingState.Error -> {
                    emitPairingFailure(pendingUnlock, "Pairing error: ${stateUpdate.message}")
                }
                else -> Unit
            }
        }
    }

    private fun publishActiveSessionIfPresent(stateUpdate: PairingState) {
        when (stateUpdate) {
            is PairingState.Ready -> {
                _activePairingSession.value = ActivePairingSession(
                    mailboxId = stateUpdate.mailboxId,
                    qrPayloadJson = stateUpdate.qrPayloadJson,
                    expiresInSeconds = stateUpdate.expiresInSeconds
                )
            }
            is PairingState.AwaitingJoin -> {
                _activePairingSession.value = ActivePairingSession(
                    mailboxId = stateUpdate.mailboxId,
                    qrPayloadJson = stateUpdate.qrPayloadJson,
                    expiresInSeconds = stateUpdate.expiresInSeconds
                )
            }
            else -> Unit
        }
    }

    private fun emitPairingFailure(
        pendingUnlock: AuthUiState.VaultUnlockRequired?,
        message: String
    ) {
        writeAuthState(
            pendingUnlock?.copy(errorMessage = message) ?: AuthUiState.Error(message)
        )
    }

    private fun normalizePairingCode(raw: String): String =
        raw.trim().replace("-", "").replace(" ", "").lowercase()

    private companion object {
        const val PAIRING_CODE_LENGTH = 8
    }
}
