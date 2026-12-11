package project.kosh.core.auth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import project.kosh.core.crypto.AesGcmEnvelope
import project.kosh.core.crypto.EcdhPairingCrypto
import project.kosh.core.crypto.HashcashSolver
import project.kosh.core.crypto.MasterVaultKey
import project.kosh.core.model.NetworkResult
import project.kosh.core.network.AuthClient
import project.kosh.core.network.MailboxClient
import project.kosh.core.network.ServerConfigurationStore
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates End-to-End Encrypted (E2EE) device-to-device pairing across both UX directions:
 * - **Flow A ([startReceiverFlow]):** Unauthenticated receiver displays QR code, solves PoW,
 *   opens a mailbox, and awaits the sender's compound `{ registration_ticket, MasterVaultKey }`.
 * - **Flow B ([startHostFlow] / [startJoinFlow]):** Authenticated host offers a mailbox and
 *   fulfills once the receiver joins with PoW and its ephemeral X25519 public key.
 */
@Singleton
class DevicePairingManager @Inject constructor(
    private val mailboxClient: MailboxClient,
    authClient: AuthClient,
    hashcashSolver: HashcashSolver,
    private val sessionManager: SessionManager,
    serverConfigStore: ServerConfigurationStore
) {
    private val serverFallback = PairingServerFallback(
        mailboxClient = mailboxClient,
        authClient = authClient,
        hashcashSolver = hashcashSolver,
        serverConfigStore = serverConfigStore
    )

    private val pollingCoordinator = PairingPollingCoordinator(
        mailboxClient = mailboxClient,
        sessionManager = sessionManager
    )

    /** Initiates Flow A on an unauthenticated receiver device. */
    fun startReceiverFlow(
        timeoutMillis: Long = DEFAULT_TIMEOUT_MS
    ): Flow<PairingState> = flow {
        val powHeader = when (val powResult = serverFallback.solveRegistrationPow()) {
            is PowAttemptResult.Success -> powResult.header
            is PowAttemptResult.Failure -> {
                emit(PairingState.Error(powResult.errorMessage))
                return@flow
            }
        }

        val receiverKeyPair = EcdhPairingCrypto.generateKeyPair()
        try {
            val openResult = mailboxClient.openMailbox(
                pubTempHex = EcdhPairingCrypto.bytesToHex(receiverKeyPair.publicKey),
                hashcashHeader = powHeader
            )
            if (openResult !is NetworkResult.Success) {
                val failure = openResult as NetworkResult.Failure
                emit(PairingState.Error("Failed to open pairing mailbox: ${failure.userMessage}"))
                return@flow
            }

            val openData = openResult.data
            val qrJson = serverFallback.encodeQrPayload(
                mailboxId = openData.mailboxId,
                publicKeyHex = EcdhPairingCrypto.bytesToHex(receiverKeyPair.publicKey),
                mode = "receiver"
            )
            emit(
                PairingState.Ready(
                    mailboxId = openData.mailboxId,
                    qrPayloadJson = qrJson,
                    expiresInSeconds = openData.expiresIn
                )
            )

            pollingCoordinator.collectMailboxPickup(
                collector = this,
                mailboxId = openData.mailboxId,
                pollingToken = openData.pollingToken,
                receiverKeyPair = receiverKeyPair,
                timeoutMillis = timeoutMillis
            )
        } finally {
            receiverKeyPair.close()
        }
    }

    /**
     * Mints a single-use registration ticket, wraps `{ ticket, MasterVaultKey }` under
     * ephemeral X25519 ECDH + HKDF + AES-256-GCM, and deposits it into [mailboxId].
     */
    suspend fun fulfillSenderSession(
        mailboxId: String,
        receiverPublicKeyHex: String,
        token: String? = null,
        vaultKeyOverride: MasterVaultKey? = null
    ): NetworkResult<Unit> {
        val vaultKey = vaultKeyOverride ?: sessionManager.getVaultKey()
            ?: return NetworkResult.Unknown(
                userMessage = "No active Master Vault Key available on this device",
                cause = IllegalStateException("MasterVaultKey not found in SessionManager")
            )

        val receiverPublicKey = try {
            EcdhPairingCrypto.hexToBytes(receiverPublicKeyHex)
        } catch (error: Exception) {
            return NetworkResult.Unknown(
                userMessage = "Invalid receiver public key hexadecimal: ${error.message}",
                cause = error
            )
        }

        val registrationTicket = when (val ticketResult = mailboxClient.mintLinkTicket(token)) {
            is NetworkResult.Success -> ticketResult.data.effectiveTicket
            is NetworkResult.Failure -> return ticketResult
        }

        val payloadHex = try {
            EcdhPairingCrypto.encryptCompoundPayload(
                ticketHex = registrationTicket,
                vaultKey = vaultKey,
                peerPublicKey = receiverPublicKey
            )
        } catch (error: Exception) {
            return NetworkResult.Unknown(
                userMessage = "Failed to encrypt compound pairing bundle: ${error.message}",
                cause = error
            )
        }

        return mailboxClient.fulfillMailbox(mailboxId, payloadHex, token)
    }

    /**
     * Fulfills a receiver's Flow A mailbox using an 8-character Crockford pairing code,
     * retrying briefly if the peer is still completing PoW or mailbox registration.
     */
    suspend fun fulfillSenderWithCode(
        mailboxId: String,
        token: String? = null,
        vaultKeyOverride: MasterVaultKey? = null,
        maxRetries: Int = 10,
        retryDelayMillis: Long = 1_000L
    ): NetworkResult<Unit> = pollingCoordinator.fulfillWithCodeRetry(
        mailboxId = mailboxId,
        token = token,
        maxRetries = maxRetries,
        retryDelayMillis = retryDelayMillis
    ) { normalizedId, peerPublicKeyHex ->
        fulfillSenderSession(
            mailboxId = normalizedId,
            receiverPublicKeyHex = peerPublicKeyHex,
            token = token,
            vaultKeyOverride = vaultKeyOverride
        )
    }

    /**
     * Initiates Flow B hosting on an authenticated device carrying an unlocked [MasterVaultKey].
     */
    fun startHostFlow(
        token: String? = null,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MS
    ): Flow<PairingState> = flow {
        val effectiveToken = token ?: sessionManager.getToken()
        val vaultKey = sessionManager.getVaultKey()
        if (effectiveToken.isNullOrBlank() || vaultKey == null) {
            emit(
                PairingState.Error(
                    "Active session token and unlocked vault key required to host pairing"
                )
            )
            return@flow
        }

        val allocation = when (val allocResult = mailboxClient.allocateMailbox(effectiveToken)) {
            is NetworkResult.Success -> allocResult.data
            is NetworkResult.Failure -> {
                emit(PairingState.Error("Failed to allocate mailbox: ${allocResult.userMessage}"))
                return@flow
            }
        }

        emit(
            PairingState.AwaitingJoin(
                mailboxId = allocation.mailboxId,
                qrPayloadJson = serverFallback.encodeQrPayload(
                    mailboxId = allocation.mailboxId,
                    publicKeyHex = null,
                    mode = "sender"
                ),
                expiresInSeconds = allocation.expiresIn
            )
        )

        pollingCoordinator.pollHostUntilFulfilled(
            collector = this,
            mailboxId = allocation.mailboxId,
            token = effectiveToken,
            vaultKey = vaultKey,
            timeoutMillis = timeoutMillis
        ) { peerPublicKeyHex ->
            fulfillSenderSession(
                mailboxId = allocation.mailboxId,
                receiverPublicKeyHex = peerPublicKeyHex,
                token = effectiveToken,
                vaultKeyOverride = vaultKey
            )
        }
    }

    /**
     * Joins an offered Flow B mailbox on an unauthenticated receiver device, falling back to an
     * alternate QR server endpoint when present.
     */
    fun startJoinFlow(
        mailboxId: String,
        host: String? = null,
        port: Int? = null,
        fingerprint: String? = null,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MS
    ): Flow<PairingState> = flow {
        val outcome = serverFallback.joinWithCurrentOrFallbackServer(
            mailboxId = mailboxId,
            host = host,
            port = port,
            fingerprint = fingerprint
        )
        if (outcome !is JoinAttemptOutcome.Joined) {
            val failed = outcome as JoinAttemptOutcome.Failed
            emit(PairingState.Error(failed.errorMessage))
            return@flow
        }

        val receiverKeyPair = outcome.receiverKeyPair
        try {
            emit(PairingState.AwaitingFulfillment)
            pollingCoordinator.collectMailboxPickup(
                collector = this,
                mailboxId = mailboxId,
                pollingToken = outcome.response.token,
                receiverKeyPair = receiverKeyPair,
                timeoutMillis = timeoutMillis
            )
        } finally {
            receiverKeyPair.close()
        }
    }

    /** Legacy alias for [startHostFlow]. */
    fun startSenderTransferFlow(): Flow<PairingState> = startHostFlow()

    /** Picks up and unwraps a pre-fulfilled vault key envelope using [transferKeyHex]. */
    suspend fun receivePreFulfilledVaultKey(
        mailboxId: String,
        transferKeyHex: String,
        token: String? = null
    ): NetworkResult<MasterVaultKey> {
        val pickupResult = mailboxClient.pickupMailbox(mailboxId, token ?: "")
        if (pickupResult !is NetworkResult.Success) {
            return pickupResult as NetworkResult.Failure
        }

        val payloadHex = pickupResult.data.payload
        if (payloadHex.isNullOrBlank()) {
            return NetworkResult.Unknown("Mailbox is empty or has already been consumed", null)
        }

        return try {
            val transferKey = EcdhPairingCrypto.hexToBytes(transferKeyHex)
            val vaultKey = if (payloadHex.length == AesGcmEnvelope.ENVELOPE_HEX_LENGTH) {
                AesGcmEnvelope.unwrap(payloadHex, transferKey)
            } else {
                EcdhPairingCrypto.decryptPayload(payloadHex, transferKey)
            }
            sessionManager.saveVaultKey(vaultKey)
            NetworkResult.Success(vaultKey)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NetworkResult.Unknown(
                "Failed to decrypt transferred vault key: ${error.message}",
                error
            )
        }
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MS = 300_000L
    }
}
