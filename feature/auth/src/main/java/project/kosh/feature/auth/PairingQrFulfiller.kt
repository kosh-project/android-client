package project.kosh.feature.auth

import project.kosh.core.auth.DevicePairingManager
import project.kosh.core.model.NetworkResult
import project.kosh.core.model.PairingQrPayload
import project.kosh.core.network.ServerConfig
import project.kosh.core.network.ServerConfigurationStore

/**
 * Fulfills a scanned receiver pairing QR payload, temporarily falling back to an alternate
 * server endpoint embedded in the QR payload when the active server cannot fulfill it.
 */
internal class PairingQrFulfiller(
    private val devicePairingManager: DevicePairingManager,
    private val serverConfigStore: ServerConfigurationStore
) {
    suspend fun fulfill(payload: PairingQrPayload): NetworkResult<Unit> {
        val originalConfig = serverConfigStore.getServerConfig()
        var result = attemptSenderFulfill(payload)

        val payloadHost = payload.host
        val isAlternateServer = !payloadHost.isNullOrBlank() &&
            (payloadHost != originalConfig.host ||
                (payload.port != null && payload.port != originalConfig.port))

        if (result is NetworkResult.Failure && !payloadHost.isNullOrBlank() && isAlternateServer) {
            applyServerFromPayload(payloadHost, payload, originalConfig)
            result = attemptSenderFulfill(payload)
            if (result is NetworkResult.Failure) {
                serverConfigStore.updateServer(
                    host = originalConfig.host,
                    port = originalConfig.port,
                    useTls = originalConfig.useTls,
                    pinnedCertFingerprintSha256 = originalConfig.pinnedCertFingerprintSha256
                )
            }
        }
        return result
    }

    private suspend fun attemptSenderFulfill(payload: PairingQrPayload): NetworkResult<Unit> {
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

    private fun applyServerFromPayload(
        host: String,
        payload: PairingQrPayload,
        fallbackConfig: ServerConfig
    ) {
        val fingerprintBytes = payload.fingerprint?.let {
            ServerConfigurationStore.parseFingerprint(it)
        } ?: fallbackConfig.pinnedCertFingerprintSha256

        serverConfigStore.updateServer(
            host = host,
            port = payload.port ?: ServerConfig.PORT_DEV,
            useTls = payload.fingerprint != null || serverConfigStore.isTlsEnabled(),
            pinnedCertFingerprintSha256 = fingerprintBytes
        )
    }
}
