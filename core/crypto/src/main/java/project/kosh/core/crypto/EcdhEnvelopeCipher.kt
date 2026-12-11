package project.kosh.core.crypto

import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Internal AES-256-GCM wire-envelope framer for ECDH pairing payloads.
 *
 * Envelope format: `[sender_ephemeral_pk: 32B][nonce: 12B][ciphertext || gcm_tag: 16B]`.
 * Zeroizes intermediate ECDH shared secrets, HKDF symmetric keys, and raw envelopes in `finally`.
 */
internal object EcdhEnvelopeCipher {

    private const val AES_GCM_ALGORITHM = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128

    fun encrypt(
        plaintext: ByteArray,
        peerPublicKey: ByteArray,
        expectedCiphertextWithTagSize: Int,
        expectedEnvelopeRawBytes: Int,
        random: SecureRandom
    ): String {
        require(peerPublicKey.size == EcdhPairingCrypto.PUBLIC_KEY_SIZE) {
            "Peer public key must be ${EcdhPairingCrypto.PUBLIC_KEY_SIZE} bytes"
        }

        val senderKeyPair = EcdhPairingCrypto.generateKeyPair(random)
        var sharedSecret: ByteArray? = null
        var symmetricKey: ByteArray? = null
        return try {
            sharedSecret = EcdhPairingCrypto.computeSharedSecret(
                senderKeyPair.privateKey,
                peerPublicKey
            )
            symmetricKey = EcdhPairingCrypto.derivePairingKey(sharedSecret)

            val iv = ByteArray(EcdhPairingCrypto.NONCE_SIZE).also(random::nextBytes)
            val cipher = Cipher.getInstance(AES_GCM_ALGORITHM)
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(symmetricKey, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )

            val ciphertextAndTag = cipher.doFinal(plaintext)
            require(ciphertextAndTag.size == expectedCiphertextWithTagSize) {
                "Encrypted ciphertext length mismatch: expected " +
                    "$expectedCiphertextWithTagSize, got ${ciphertextAndTag.size}"
            }

            val envelope = assembleEnvelope(
                senderPublicKey = senderKeyPair.publicKey,
                iv = iv,
                ciphertextAndTag = ciphertextAndTag,
                expectedEnvelopeRawBytes = expectedEnvelopeRawBytes
            )
            EcdhPairingCrypto.bytesToHex(envelope)
        } finally {
            sharedSecret?.let { Arrays.fill(it, 0.toByte()) }
            symmetricKey?.let { Arrays.fill(it, 0.toByte()) }
            senderKeyPair.close()
        }
    }

    fun decrypt(
        payloadHex: String,
        receiverPrivateKey: ByteArray,
        expectedEnvelopeRawBytes: Int,
        expectedPlaintextSize: Int
    ): ByteArray {
        require(receiverPrivateKey.size == EcdhPairingCrypto.PRIVATE_KEY_SIZE) {
            "Receiver private key must be ${EcdhPairingCrypto.PRIVATE_KEY_SIZE} bytes"
        }

        val pubLen = EcdhPairingCrypto.PUBLIC_KEY_SIZE
        val nonceLen = EcdhPairingCrypto.NONCE_SIZE
        val rawPayload = EcdhPairingCrypto.hexToBytes(payloadHex)
        val senderPublicKey = rawPayload.copyOfRange(0, pubLen)
        val iv = rawPayload.copyOfRange(pubLen, pubLen + nonceLen)
        val ciphertextAndTag =
            rawPayload.copyOfRange(pubLen + nonceLen, expectedEnvelopeRawBytes)

        var sharedSecret: ByteArray? = null
        var symmetricKey: ByteArray? = null
        return try {
            sharedSecret = EcdhPairingCrypto.computeSharedSecret(
                receiverPrivateKey,
                senderPublicKey
            )
            symmetricKey = EcdhPairingCrypto.derivePairingKey(sharedSecret)

            val cipher = Cipher.getInstance(AES_GCM_ALGORITHM)
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(symmetricKey, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )

            val decrypted = cipher.doFinal(ciphertextAndTag)
            require(decrypted.size == expectedPlaintextSize) {
                "Decrypted payload size mismatch: expected $expectedPlaintextSize bytes, " +
                    "got ${decrypted.size}"
            }
            decrypted
        } finally {
            sharedSecret?.let { Arrays.fill(it, 0.toByte()) }
            symmetricKey?.let { Arrays.fill(it, 0.toByte()) }
            Arrays.fill(rawPayload, 0.toByte())
        }
    }

    private fun assembleEnvelope(
        senderPublicKey: ByteArray,
        iv: ByteArray,
        ciphertextAndTag: ByteArray,
        expectedEnvelopeRawBytes: Int
    ): ByteArray {
        val pubLen = EcdhPairingCrypto.PUBLIC_KEY_SIZE
        val nonceLen = EcdhPairingCrypto.NONCE_SIZE
        return ByteArray(expectedEnvelopeRawBytes).also { envelope ->
            System.arraycopy(senderPublicKey, 0, envelope, 0, pubLen)
            System.arraycopy(iv, 0, envelope, pubLen, nonceLen)
            System.arraycopy(
                ciphertextAndTag,
                0,
                envelope,
                pubLen + nonceLen,
                ciphertextAndTag.size
            )
        }
    }
}
