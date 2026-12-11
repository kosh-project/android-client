package project.kosh.core.auth.fido

import project.kosh.core.auth.fido.CborPrimitives.toUnsigned32ByteArray
import java.io.ByteArrayOutputStream
import java.security.interfaces.ECPublicKey

/**
 * Zero-dependency canonical CBOR (RFC 8949 Section 4.2.1) encoder for WebAuthn Level 2 /
 * FIDO2 CTAP2 wire structures compatible with Rust `webauthn-rs`.
 *
 * Enforces lexicographic map key ordering by encoded length/bytes and definite-length encodings
 * for ES256 `COSE_Key`, `authData`, and `fmt: "none"` `attestationObject`.
 */
object CborEncoder {

    /** Bit 0 (0x01): User Present (UP). */
    const val FLAG_USER_PRESENT: Byte = 0x01

    /** Bit 2 (0x04): User Verified (UV) via biometric or PIN. */
    const val FLAG_USER_VERIFIED: Byte = 0x04

    /** Bit 6 (0x40): Attested Credential Data Present (AT). */
    const val FLAG_ATTESTED_CREDENTIAL_DATA: Byte = 0x40

    /** Combined registration flags (`0x45`): UP + UV + AT. */
    const val FLAGS_REGISTRATION_BIOMETRIC: Byte = (0x01 or 0x04 or 0x40).toByte()

    /** Combined assertion flags (`0x05`): UP + UV. */
    const val FLAGS_ASSERTION_BIOMETRIC: Byte = (0x01 or 0x04).toByte()

    /**
     * Encodes a NIST P-256 [ecPublicKey] into a 77-byte canonical CBOR `COSE_Key` map for ES256
     * (`alg: -7`), with 1-byte integer keys sorted ascending (`0x01 < 0x03 < 0x20 < 0x21 < 0x22`).
     *
     * @param ecPublicKey The P-256 public key generated inside the hardware enclave.
     * @return 77-byte canonical CBOR byte array.
     */
    fun encodeCoseKey(ecPublicKey: ECPublicKey): ByteArray {
        val xBytes = ecPublicKey.w.affineX.toUnsigned32ByteArray()
        val yBytes = ecPublicKey.w.affineY.toUnsigned32ByteArray()

        val output = ByteArrayOutputStream(77)
        output.write(0xa5) // Map of 5 entries

        // Entry 1: 1 (kty) -> 2 (EC2)
        output.write(0x01)
        output.write(0x02)

        // Entry 2: 3 (alg) -> -7 (ES256 -> negative int -1 - 6 = 0x26)
        output.write(0x03)
        output.write(0x26)

        // Entry 3: -1 (crv) -> 1 (P-256 -> negative int -1 - 0 = 0x20)
        output.write(0x20)
        output.write(0x01)

        // Entry 4: -2 (x) -> 32-byte coordinate
        output.write(0x21)
        output.write(0x58)
        output.write(0x20)
        output.write(xBytes)

        // Entry 5: -3 (y) -> 32-byte coordinate
        output.write(0x22)
        output.write(0x58)
        output.write(0x20)
        output.write(yBytes)

        return output.toByteArray()
    }

    /**
     * Constructs WebAuthn Authenticator Data (`authData`) per W3C WebAuthn Level 2 Section 6.1:
     * `rpIdHash[32] || flags[1] || signCount[4 BE] || (aaguid[16] || credLen[2 BE] || credId ||
     * coseKey)`.
     *
     * @param rpIdHash 32-byte SHA-256 digest of the Relying Party identifier.
     * @param flags Bit flags byte representing authenticator verification state.
     * @param signCount Monotonic 32-bit signature counter.
     * @param aaguid Optional 16-byte AAGUID (defaults to all zeros).
     * @param credentialId Optional credential identifier (required when AT flag is set).
     * @param coseKey Optional COSE_Key bytes (required when AT flag is set).
     */
    fun encodeAuthData(
        rpIdHash: ByteArray,
        flags: Byte,
        signCount: Int,
        aaguid: ByteArray? = null,
        credentialId: ByteArray? = null,
        coseKey: ByteArray? = null
    ): ByteArray {
        require(rpIdHash.size == 32) {
            "rpIdHash must be exactly 32 bytes, got ${rpIdHash.size}"
        }

        val hasAttestedData = (flags.toInt() and FLAG_ATTESTED_CREDENTIAL_DATA.toInt()) != 0
        val credId = credentialId ?: ByteArray(0)
        val key = coseKey ?: ByteArray(0)
        val guid = aaguid ?: ByteArray(16)

        val estimatedSize = 37 + if (hasAttestedData) 16 + 2 + credId.size + key.size else 0
        val output = ByteArrayOutputStream(estimatedSize)

        output.write(rpIdHash)
        output.write(flags.toInt() and 0xff)

        // 32-bit big-endian signCount
        output.write((signCount ushr 24) and 0xff)
        output.write((signCount ushr 16) and 0xff)
        output.write((signCount ushr 8) and 0xff)
        output.write(signCount and 0xff)

        if (hasAttestedData) {
            require(guid.size == 16) { "AAGUID must be exactly 16 bytes, got ${guid.size}" }
            require(credId.isNotEmpty()) {
                "Credential ID must not be empty when AT flag is set"
            }
            require(key.isNotEmpty()) { "COSE Key must not be empty when AT flag is set" }

            output.write(guid)
            output.write((credId.size ushr 8) and 0xff)
            output.write(credId.size and 0xff)
            output.write(credId)
            output.write(key)
        }

        return output.toByteArray()
    }

    /**
     * Constructs the canonical CBOR `attestationObject` map with `fmt: "none"` self-attestation.
     *
     * Canonical key order by encoded length: `"fmt"` (3) -> `"attStmt"` (7) -> `"authData"` (8).
     *
     * @param rpIdHash 32-byte SHA-256 digest of the Relying Party identifier.
     * @param credentialId Unique byte array identifying the credential.
     * @param ecPublicKey The enclave-generated P-256 public key.
     * @param signCount Initial signature counter (defaults to `0`).
     * @param aaguid Optional 16-byte AAGUID (defaults to all zeros).
     */
    fun encodeAttestationObject(
        rpIdHash: ByteArray,
        credentialId: ByteArray,
        ecPublicKey: ECPublicKey,
        signCount: Int = 0,
        aaguid: ByteArray = ByteArray(16)
    ): ByteArray {
        val coseKey = encodeCoseKey(ecPublicKey)
        val authData = encodeAuthData(
            rpIdHash = rpIdHash,
            flags = FLAGS_REGISTRATION_BIOMETRIC,
            signCount = signCount,
            aaguid = aaguid,
            credentialId = credentialId,
            coseKey = coseKey
        )

        val output = ByteArrayOutputStream(authData.size + 32)
        output.write(0xa3) // Map of 3 entries

        // 1. "fmt" -> "none"
        output.write(0x63)
        output.write("fmt".toByteArray(Charsets.UTF_8))
        output.write(0x64)
        output.write("none".toByteArray(Charsets.UTF_8))

        // 2. "attStmt" -> {}
        output.write(0x67)
        output.write("attStmt".toByteArray(Charsets.UTF_8))
        output.write(0xa0)

        // 3. "authData" -> byte string
        output.write(0x68)
        output.write("authData".toByteArray(Charsets.UTF_8))
        CborPrimitives.writeByteStringHeader(authData.size, output)
        output.write(authData)

        return output.toByteArray()
    }
}
