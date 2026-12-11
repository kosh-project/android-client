package project.kosh.core.auth

import project.kosh.core.crypto.MasterVaultKey
import project.kosh.core.model.PairingQrPayload

/**
 * Domain-level pairing state emitted during the device-to-device E2EE pairing lifecycle.
 */
sealed interface PairingState {
    /**
     * Mailbox allocated, ephemeral X25519 keys generated, and QR payload ready for sender (Flow A).
     */
    data class Ready(
        val mailboxId: String,
        val qrPayloadJson: String,
        val expiresInSeconds: Long
    ) : PairingState

    /**
     * Mailbox offered by authenticated host, awaiting receiver join (Flow B).
     */
    data class AwaitingJoin(
        val mailboxId: String,
        val qrPayloadJson: String,
        val expiresInSeconds: Long
    ) : PairingState

    /**
     * Waiting for the sender device to deposit the encrypted pairing bundle.
     */
    data object AwaitingFulfillment : PairingState

    /**
     * Transferred [MasterVaultKey] and optional [registrationTicket] decrypted and persisted.
     */
    data class Success(
        val vaultKey: MasterVaultKey,
        val registrationTicket: String? = null
    ) : PairingState

    /**
     * Pairing failed due to timeout, transport error, or cryptographic integrity failure.
     */
    data class Error(val message: String, val cause: Throwable? = null) : PairingState
}
