package project.kosh.core.auth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.FlowCollector
import project.kosh.core.crypto.EcdhPairingCrypto
import project.kosh.core.crypto.MasterVaultKey
import project.kosh.core.crypto.PairingBundle
import project.kosh.core.crypto.X25519KeyPair
import project.kosh.core.model.MailboxPollState
import project.kosh.core.model.NetworkResult
import project.kosh.core.network.MailboxClient

/**
 * Handles mailbox polling, exponential/bounded retry, and E2EE bundle pickup for
 * [DevicePairingManager].
 */
internal class PairingPollingCoordinator(
    private val mailboxClient: MailboxClient,
    private val sessionManager: SessionManager
) {

    suspend fun fulfillWithCodeRetry(
        mailboxId: String,
        token: String?,
        maxRetries: Int,
        retryDelayMillis: Long,
        onPeerReady: suspend (normalizedId: String, peerPublicKeyHex: String) -> NetworkResult<Unit>
    ): NetworkResult<Unit> {
        val normalizedId = mailboxId.trim().replace("-", "").replace(" ", "").lowercase()
        if (normalizedId.length != 8) {
            return NetworkResult.Unknown("Pairing code must be 8 characters, got '$normalizedId'")
        }

        var lastFailure: NetworkResult.Failure? = null
        for (attempt in 0 until maxRetries) {
            when (val statusResult = mailboxClient.checkStatus(normalizedId, token)) {
                is NetworkResult.Success -> {
                    val peerPublicKey = statusResult.data.pubTemp
                    if (!peerPublicKey.isNullOrBlank()) {
                        return onPeerReady(normalizedId, peerPublicKey)
                    }
                    lastFailure = NetworkResult.Unknown(
                        "Peer device is not ready yet (status: ${statusResult.data.status})"
                    )
                }

                is NetworkResult.Http -> {
                    if (statusResult.code == 404) {
                        lastFailure = statusResult
                    } else {
                        return statusResult
                    }
                }

                is NetworkResult.Failure -> lastFailure = statusResult
            }
            if (attempt < maxRetries - 1) {
                delay(retryDelayMillis)
            }
        }

        return lastFailure
            ?: NetworkResult.Unknown("Timed out waiting for peer device to become ready")
    }

    suspend fun pollHostUntilFulfilled(
        collector: FlowCollector<PairingState>,
        mailboxId: String,
        token: String,
        vaultKey: MasterVaultKey,
        timeoutMillis: Long,
        onFulfillSession: suspend (peerPublicKeyHex: String) -> NetworkResult<Unit>
    ) {
        val startTimeMs = System.currentTimeMillis()
        var consecutiveTransientFailures = 0

        while (true) {
            if (System.currentTimeMillis() - startTimeMs >= timeoutMillis) {
                collector.emit(
                    PairingState.Error(
                        "Pairing host session timed out after ${timeoutMillis / 1000}s"
                    )
                )
                return
            }

            when (val statusResult = mailboxClient.checkStatus(mailboxId, token)) {
                is NetworkResult.Success -> {
                    consecutiveTransientFailures = 0
                    val statusData = statusResult.data
                    if (statusData.isReady) {
                        emitFulfillmentOutcome(
                            collector = collector,
                            vaultKey = vaultKey,
                            fulfillResult = onFulfillSession(statusData.pubTemp.orEmpty())
                        )
                        return
                    }
                }

                is NetworkResult.Failure -> {
                    if (isTerminalPollFailure(statusResult)) {
                        collector.emit(
                            PairingState.Error(
                                "Mailbox session expired or invalidated: " +
                                    statusResult.userMessage
                            )
                        )
                        return
                    }
                    consecutiveTransientFailures++
                    if (consecutiveTransientFailures >= MAX_TRANSIENT_POLL_ERRORS) {
                        collector.emit(
                            PairingState.Error(
                                "Failed to check mailbox status: ${statusResult.userMessage}"
                            )
                        )
                        return
                    }
                }
            }

            delay(HOST_POLL_INTERVAL_MS)
        }
    }

    suspend fun collectMailboxPickup(
        collector: FlowCollector<PairingState>,
        mailboxId: String,
        pollingToken: String,
        receiverKeyPair: X25519KeyPair,
        timeoutMillis: Long
    ) {
        mailboxClient.pollPickup(
            mailboxId = mailboxId,
            pollingToken = pollingToken,
            timeoutMillis = timeoutMillis,
            pollIntervalMillis = PICKUP_POLL_INTERVAL_MS
        ).collect { pollState ->
            when (pollState) {
                is MailboxPollState.Pending -> collector.emit(PairingState.AwaitingFulfillment)
                is MailboxPollState.Fulfilled -> {
                    handleFulfilledPayload(collector, pollState.payload, receiverKeyPair)
                }

                is MailboxPollState.Failed -> {
                    collector.emit(PairingState.Error(pollState.message, pollState.cause))
                }
            }
        }
    }

    private suspend fun emitFulfillmentOutcome(
        collector: FlowCollector<PairingState>,
        vaultKey: MasterVaultKey,
        fulfillResult: NetworkResult<Unit>
    ) {
        when (fulfillResult) {
            is NetworkResult.Success -> collector.emit(PairingState.Success(vaultKey))
            is NetworkResult.Failure -> collector.emit(
                PairingState.Error(
                    "Failed to deposit pairing payload: ${fulfillResult.userMessage}"
                )
            )
        }
    }

    private suspend fun handleFulfilledPayload(
        collector: FlowCollector<PairingState>,
        payloadHex: String,
        receiverKeyPair: X25519KeyPair
    ) {
        var bundle: PairingBundle? = null
        try {
            bundle = EcdhPairingCrypto.decryptCompoundPayload(
                payloadHex = payloadHex,
                receiverPrivateKey = receiverKeyPair.privateKey
            )
            sessionManager.saveVaultKey(bundle.vaultKey)
            if (bundle.registrationTicket.isNotBlank()) {
                sessionManager.saveRegistrationTicket(bundle.registrationTicket)
            }
            collector.emit(
                PairingState.Success(
                    vaultKey = bundle.vaultKey,
                    registrationTicket = bundle.registrationTicket.ifEmpty { null }
                )
            )
        } catch (cancelled: CancellationException) {
            bundle?.close()
            throw cancelled
        } catch (error: Exception) {
            bundle?.close()
            collector.emit(
                PairingState.Error(
                    "Failed to decrypt transferred pairing bundle: ${error.message}",
                    error
                )
            )
        }
    }

    private fun isTerminalPollFailure(failure: NetworkResult.Failure): Boolean =
        failure is NetworkResult.Http && (failure.code == 404 || failure.code == 401)

    private companion object {
        const val HOST_POLL_INTERVAL_MS = 1_000L
        const val PICKUP_POLL_INTERVAL_MS = 1_500L
        const val MAX_TRANSIENT_POLL_ERRORS = 5
    }
}
