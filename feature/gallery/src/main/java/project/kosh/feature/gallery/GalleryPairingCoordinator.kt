package project.kosh.feature.gallery

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import project.kosh.core.auth.DevicePairingManager
import project.kosh.core.auth.PairingState
import project.kosh.core.model.ActivePairingSession
import project.kosh.core.model.NetworkResult
import project.kosh.core.model.PairingQrPayload
import project.kosh.core.network.ServerConfig
import project.kosh.core.network.ServerConfigurationStore

/**
 * Coordinates out-of-band ECDH pairing ceremonies initiated from the authenticated gallery
 * device (Flow B host QR generation and Flow A peer QR/code fulfillment).
 */
internal class GalleryPairingCoordinator(
    private val scope: CoroutineScope,
    private val devicePairingManager: DevicePairingManager,
    private val serverConfigStore: ServerConfigurationStore?
) {
    private val json = Json { ignoreUnknownKeys = true }
    private var pairingJob: Job? = null

    private val _pairingState = MutableStateFlow<PairingState?>(null)
    val pairingState: StateFlow<PairingState?> = _pairingState.asStateFlow()

    private val _activePairingSession = MutableStateFlow<ActivePairingSession?>(null)
    val activePairingSession: StateFlow<ActivePairingSession?> =
        _activePairingSession.asStateFlow()

    private val _pairingSuccessMessage = MutableStateFlow<String?>(null)
    val pairingSuccessMessage: StateFlow<String?> = _pairingSuccessMessage.asStateFlow()

    fun startHostPairing() {
        pairingJob?.cancel()
        pairingJob = scope.launch {
            _pairingState.value = null
            _activePairingSession.value = null
            _pairingSuccessMessage.value = null
            try {
                devicePairingManager.startHostFlow().collect { stateUpdate ->
                    publishActiveSessionIfPresent(stateUpdate)
                    _pairingState.value = stateUpdate
                    if (stateUpdate is PairingState.Success) {
                        _pairingSuccessMessage.value = LINKED_SUCCESS_MESSAGE
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _pairingState.value = PairingState.Error("Host pairing failed: ${e.message}", e)
            }
        }
    }

    fun fulfillReceiverQr(qrJson: String) {
        pairingJob?.cancel()
        pairingJob = scope.launch {
            try {
                val payload = json.decodeFromString<PairingQrPayload>(qrJson)
                _pairingState.value = PairingState.AwaitingFulfillment
                val result = fulfillWithOptionalFallback(payload)
                when (result) {
                    is NetworkResult.Success -> {
                        _pairingSuccessMessage.value = LINKED_SUCCESS_MESSAGE
                        _pairingState.value = null
                    }
                    is NetworkResult.Failure -> {
                        _pairingState.value =
                            PairingState.Error("Failed to link device: ${result.userMessage}")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val cleanCode = normalizePairingCode(qrJson)
                if (cleanCode.length == PAIRING_CODE_LENGTH) {
                    fulfillReceiverCode(cleanCode)
                } else {
                    _pairingState.value = PairingState.Error("Invalid QR code: ${e.message}", e)
                }
            }
        }
    }

    fun fulfillReceiverCode(code: String) {
        val cleanCode = normalizePairingCode(code)
        if (cleanCode.length != PAIRING_CODE_LENGTH) {
            _pairingState.value = PairingState.Error("Pairing code must be 8 characters")
            return
        }
        pairingJob?.cancel()
        pairingJob = scope.launch {
            _pairingState.value = PairingState.AwaitingFulfillment
            when (val result = devicePairingManager.fulfillSenderWithCode(cleanCode)) {
                is NetworkResult.Success -> {
                    _pairingSuccessMessage.value = LINKED_SUCCESS_MESSAGE
                    _pairingState.value = null
                }
                is NetworkResult.Failure -> {
                    _pairingState.value =
                        PairingState.Error("Failed to link device: ${result.userMessage}")
                }
            }
        }
    }

    fun stopHostPairing() {
        pairingJob?.cancel()
        pairingJob = null
        val current = _pairingState.value
        if (current is PairingState.Success) {
            current.vaultKey.close()
        }
        _pairingState.value = null
        _activePairingSession.value = null
        _pairingSuccessMessage.value = null
    }

    private fun publishActiveSessionIfPresent(stateUpdate: PairingState) {
        when (stateUpdate) {
            is PairingState.AwaitingJoin -> {
                _activePairingSession.value = ActivePairingSession(
                    mailboxId = stateUpdate.mailboxId,
                    qrPayloadJson = stateUpdate.qrPayloadJson,
                    expiresInSeconds = stateUpdate.expiresInSeconds
                )
            }
            is PairingState.Ready -> {
                _activePairingSession.value = ActivePairingSession(
                    mailboxId = stateUpdate.mailboxId,
                    qrPayloadJson = stateUpdate.qrPayloadJson,
                    expiresInSeconds = stateUpdate.expiresInSeconds
                )
            }
            else -> Unit
        }
    }

    private suspend fun fulfillWithOptionalFallback(
        payload: PairingQrPayload
    ): NetworkResult<Unit> {
        var result = attemptFulfill(payload)
        val payloadHost = payload.host
        val store = serverConfigStore

        if (result !is NetworkResult.Failure || payloadHost.isNullOrBlank() || store == null) {
            return result
        }

        val currentConfig = store.getServerConfig()
        val isAlternateServer = payloadHost != currentConfig.host ||
            (payload.port != null && payload.port != currentConfig.port)
        if (!isAlternateServer) return result

        applyQrServerConfig(store, payloadHost, payload, currentConfig)
        result = attemptFulfill(payload)
        if (result is NetworkResult.Failure) {
            store.updateServer(
                host = currentConfig.host,
                port = currentConfig.port,
                useTls = currentConfig.useTls,
                pinnedCertFingerprintSha256 = currentConfig.pinnedCertFingerprintSha256
            )
        }
        return result
    }

    private suspend fun attemptFulfill(payload: PairingQrPayload): NetworkResult<Unit> {
        val receiverPubKeyHex = payload.publicKeyHex.orEmpty()
        return if (receiverPubKeyHex.isNotBlank()) {
            devicePairingManager.fulfillSenderSession(
                mailboxId = payload.mailboxId,
                receiverPublicKeyHex = receiverPubKeyHex,
                token = payload.token
            )
        } else {
            devicePairingManager.fulfillSenderWithCode(
                mailboxId = payload.mailboxId,
                token = payload.token
            )
        }
    }

    private fun applyQrServerConfig(
        store: ServerConfigurationStore,
        host: String,
        payload: PairingQrPayload,
        fallbackConfig: ServerConfig
    ) {
        val fingerprintBytes = payload.fingerprint?.let {
            ServerConfigurationStore.parseFingerprint(it)
        } ?: fallbackConfig.pinnedCertFingerprintSha256

        store.updateServer(
            host = host,
            port = payload.port ?: DEFAULT_SERVER_PORT,
            useTls = payload.fingerprint != null || store.isTlsEnabled(),
            pinnedCertFingerprintSha256 = fingerprintBytes
        )
    }

    private fun normalizePairingCode(raw: String): String =
        raw.trim().replace("-", "").replace(" ", "").lowercase()

    private companion object {
        const val PAIRING_CODE_LENGTH = 8
        const val DEFAULT_SERVER_PORT = 23342
        const val LINKED_SUCCESS_MESSAGE = "Device successfully linked!"
    }
}
