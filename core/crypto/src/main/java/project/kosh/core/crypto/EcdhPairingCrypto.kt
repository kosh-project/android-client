package project.kosh.core.crypto

import java.security.SecureRandom
import java.util.Arrays

/**
 * End-to-End Encrypted (E2EE) cryptographic engine for device-to-device pairing.
 *
 * Implements:
 * 1. RFC 7748 X25519 scalar multiplication and ephemeral keypair generation via [X25519Curve].
 * 2. RFC 5869 HKDF-SHA256 key derivation via [Hkdf].
 * 3. AES-256-GCM authenticated payload envelopes via [EcdhEnvelopeCipher]:
 *    - Compound bundle (124 raw bytes / 248 hex chars): `ticket[32B] || MasterVaultKey[32B]`.
 *    - Legacy bundle (92 raw bytes / 184 hex chars): `MasterVaultKey[32B]`.
 */
object EcdhPairingCrypto {

    const val PUBLIC_KEY_SIZE = 32
    const val PRIVATE_KEY_SIZE = 32
    const val NONCE_SIZE = 12
    const val VAULT_KEY_SIZE = 32
    const val GCM_TAG_SIZE = 16

    // Legacy 32-byte vault-key-only envelope (92 raw bytes / 184 hex characters)
    const val CIPHERTEXT_WITH_TAG_SIZE = VAULT_KEY_SIZE + GCM_TAG_SIZE
    const val ENVELOPE_RAW_BYTES = PUBLIC_KEY_SIZE + NONCE_SIZE + CIPHERTEXT_WITH_TAG_SIZE
    const val ENVELOPE_HEX_LENGTH = ENVELOPE_RAW_BYTES * 2

    // Compound pairing bundle (ticket[32B] + MasterVaultKey[32B] -> 124B / 248 hex chars)
    const val REGISTRATION_TICKET_RAW_BYTES = 32
    const val COMPOUND_PLAINTEXT_SIZE = REGISTRATION_TICKET_RAW_BYTES + VAULT_KEY_SIZE
    const val COMPOUND_CIPHERTEXT_WITH_TAG_SIZE = COMPOUND_PLAINTEXT_SIZE + GCM_TAG_SIZE
    const val COMPOUND_ENVELOPE_RAW_BYTES =
        PUBLIC_KEY_SIZE + NONCE_SIZE + COMPOUND_CIPHERTEXT_WITH_TAG_SIZE
    const val COMPOUND_ENVELOPE_HEX_LENGTH = COMPOUND_ENVELOPE_RAW_BYTES * 2

    const val KDF_INFO = "kosh-device-pairing-v1"

    /** Generates a fresh ephemeral X25519 keypair. */
    fun generateKeyPair(random: SecureRandom = SecureRandom()): X25519KeyPair {
        val privateKey = ByteArray(PRIVATE_KEY_SIZE)
        random.nextBytes(privateKey)
        val publicKey = scalarMult(privateKey, X25519Curve.BASE_POINT_U)
        return X25519KeyPair(privateKey, publicKey)
    }

    /** Performs RFC 7748 Curve25519 scalar multiplication on [scalar] and [uCoordinate]. */
    fun scalarMult(scalar: ByteArray, uCoordinate: ByteArray): ByteArray =
        X25519Curve.scalarMult(scalar, uCoordinate)

    /**
     * Computes the X25519 shared secret between [privateKey] and [peerPublicKey].
     *
     * Rejects all-zero shared secrets per RFC 7748 Section 6.1 to defend against
     * small-order subgroup injection attacks.
     */
    fun computeSharedSecret(privateKey: ByteArray, peerPublicKey: ByteArray): ByteArray {
        val sharedSecret = scalarMult(privateKey, peerPublicKey)
        if (X25519Curve.isAllZero(sharedSecret)) {
            throw IllegalArgumentException(
                "Invalid X25519 public key: shared secret is all zeros " +
                    "(small-order subgroup attack)"
            )
        }
        return sharedSecret
    }

    /** Derives a 32-byte symmetric pairing key from [sharedSecret] using HKDF-SHA256. */
    fun derivePairingKey(sharedSecret: ByteArray, info: String = KDF_INFO): ByteArray =
        Hkdf.computeHkdf(
            ikm = sharedSecret,
            salt = null,
            info = info.toByteArray(Charsets.UTF_8),
            outLen = 32
        )

    /** Encrypts [vaultKey] into a legacy 184-hex envelope for [peerPublicKey]. */
    fun encryptPayload(
        vaultKey: MasterVaultKey,
        peerPublicKey: ByteArray,
        random: SecureRandom = SecureRandom()
    ): String = EcdhEnvelopeCipher.encrypt(
        plaintext = vaultKey.keyBytes,
        peerPublicKey = peerPublicKey,
        expectedCiphertextWithTagSize = CIPHERTEXT_WITH_TAG_SIZE,
        expectedEnvelopeRawBytes = ENVELOPE_RAW_BYTES,
        random = random
    )

    /** Decrypts a legacy 184-hex [payloadHex] envelope using [receiverPrivateKey]. */
    fun decryptPayload(payloadHex: String, receiverPrivateKey: ByteArray): MasterVaultKey {
        require(payloadHex.length == ENVELOPE_HEX_LENGTH) {
            "Payload length must be exactly $ENVELOPE_HEX_LENGTH hex chars " +
                "(92 bytes), got ${payloadHex.length}"
        }
        val decryptedBytes = EcdhEnvelopeCipher.decrypt(
            payloadHex = payloadHex,
            receiverPrivateKey = receiverPrivateKey,
            expectedEnvelopeRawBytes = ENVELOPE_RAW_BYTES,
            expectedPlaintextSize = VAULT_KEY_SIZE
        )
        return MasterVaultKey(decryptedBytes)
    }

    /** Encrypts a compound pairing bundle ([ticketHex] + [vaultKey]) into a 248-hex envelope. */
    fun encryptCompoundPayload(
        ticketHex: String,
        vaultKey: MasterVaultKey,
        peerPublicKey: ByteArray,
        random: SecureRandom = SecureRandom()
    ): String {
        val cleanTicket = ticketHex.trim()
        require(cleanTicket.length == 64) {
            "ticketHex must be exactly 64 hex characters (32 bytes), got ${cleanTicket.length}"
        }

        val ticketBytes = hexToBytes(cleanTicket)
        val plaintext = ByteArray(COMPOUND_PLAINTEXT_SIZE)
        System.arraycopy(ticketBytes, 0, plaintext, 0, REGISTRATION_TICKET_RAW_BYTES)
        System.arraycopy(
            vaultKey.keyBytes,
            0,
            plaintext,
            REGISTRATION_TICKET_RAW_BYTES,
            VAULT_KEY_SIZE
        )

        return try {
            EcdhEnvelopeCipher.encrypt(
                plaintext = plaintext,
                peerPublicKey = peerPublicKey,
                expectedCiphertextWithTagSize = COMPOUND_CIPHERTEXT_WITH_TAG_SIZE,
                expectedEnvelopeRawBytes = COMPOUND_ENVELOPE_RAW_BYTES,
                random = random
            )
        } finally {
            Arrays.fill(ticketBytes, 0.toByte())
            Arrays.fill(plaintext, 0.toByte())
        }
    }

    /** Decrypts a 248-hex compound envelope or a legacy 184-hex envelope into a [PairingBundle]. */
    fun decryptCompoundPayload(
        payloadHex: String,
        receiverPrivateKey: ByteArray
    ): PairingBundle {
        require(receiverPrivateKey.size == PRIVATE_KEY_SIZE) {
            "Receiver private key must be $PRIVATE_KEY_SIZE bytes"
        }

        val cleanPayload = payloadHex.trim()
        if (cleanPayload.length == ENVELOPE_HEX_LENGTH) {
            val vaultKey = decryptPayload(cleanPayload, receiverPrivateKey)
            return PairingBundle(registrationTicket = "", vaultKey = vaultKey)
        }

        require(cleanPayload.length == COMPOUND_ENVELOPE_HEX_LENGTH) {
            "Payload length must be $COMPOUND_ENVELOPE_HEX_LENGTH or " +
                "$ENVELOPE_HEX_LENGTH hex chars, got ${cleanPayload.length}"
        }

        val decryptedBytes = EcdhEnvelopeCipher.decrypt(
            payloadHex = cleanPayload,
            receiverPrivateKey = receiverPrivateKey,
            expectedEnvelopeRawBytes = COMPOUND_ENVELOPE_RAW_BYTES,
            expectedPlaintextSize = COMPOUND_PLAINTEXT_SIZE
        )
        return try {
            val ticketBytes = decryptedBytes.copyOfRange(0, REGISTRATION_TICKET_RAW_BYTES)
            val vaultKeyBytes = decryptedBytes.copyOfRange(
                REGISTRATION_TICKET_RAW_BYTES,
                COMPOUND_PLAINTEXT_SIZE
            )
            val ticketHex = bytesToHex(ticketBytes)
            Arrays.fill(ticketBytes, 0.toByte())
            PairingBundle(
                registrationTicket = ticketHex,
                vaultKey = MasterVaultKey(vaultKeyBytes)
            )
        } finally {
            Arrays.fill(decryptedBytes, 0.toByte())
        }
    }

    /** Decodes an even-length hexadecimal string into raw bytes. */
    fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "Hex string length must be even" }
        return ByteArray(hex.length / 2) { index ->
            hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }

    /** Encodes raw bytes as lowercase hexadecimal characters. */
    fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }
}
