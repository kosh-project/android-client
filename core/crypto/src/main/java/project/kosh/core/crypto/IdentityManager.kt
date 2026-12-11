package project.kosh.core.crypto

import com.lambdapioneer.argon2kt.Argon2Kt
import com.lambdapioneer.argon2kt.Argon2Mode
import project.kosh.core.model.AuthCredential
import java.nio.charset.Charset
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Cryptographic service for client-side zero-knowledge identity and credential derivation.
 *
 * In Kosh's edge-first architecture, the Android client acts as "The Brain", holding master
 * encryption keys and private credentials, while the remote Rust server acts as an untrusted
 * store. Plaintext passwords and master keys never leave the Android runtime.
 *
 * This manager derives two distinct cryptographic primitives from the user's raw inputs:
 * 1. **Identity Hash:** A deterministic SHA-256 digest of the username (64 lowercase hex
 *    characters) used as the backend account identifier and Hashcash PoW challenge subject.
 * 2. **Authentication Verifier:** A password verifier generated via memory-hard Argon2id. The
 *    server stores and matches this verifier verbatim without re-hashing, keeping backend CPU
 *    minimal while forcing brute-force attempts to execute client-side.
 *
 * ### Threading Boundary & Main Looper Protection
 * Computing Argon2id (64 MiB memory, 3 iterations) takes 300ms-800ms of intensive CPU and memory
 * allocation on ARM SoCs. Invoking [deriveCredentials] on Android's Main Looper blocks UI touch
 * events and triggers ANRs. Callers **must** execute these operations on `Dispatchers.Default`.
 */
@Singleton
class IdentityManager @Inject constructor() {
    private val argon2 = Argon2Kt()

    /**
     * Derives an [AuthCredential] pair from the user's plaintext [username] and [passphrase].
     *
     * This executes CPU- and memory-intensive operations (Argon2id and SHA-256) and must run on
     * a background dispatcher (`Dispatchers.Default`).
     *
     * @param username The user's account name (UTF-8 encoded for identity hashing).
     * @param passphrase The user's secret passphrase (UTF-8 encoded for Argon2id derivation).
     * @return The derived [AuthCredential] containing the identity hash and Argon2id verifier.
     */
    fun deriveCredentials(username: String, passphrase: String): AuthCredential {
        val passBytes = passphrase.toByteArray(Charsets.UTF_8)
        val nameBytes = username.toByteArray(Charsets.UTF_8)

        return AuthCredential(
            computeIdentityHash(nameBytes),
            computeAuthVerifier(passBytes)
        )
    }

    /**
     * Computes a 64-character lowercase hexadecimal SHA-256 digest over the provided [input] bytes.
     *
     * @param input Raw bytes of the username.
     * @return A 64-character lowercase hex string representing the identity hash.
     */
    private fun computeIdentityHash(input: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hashBytes = digest.digest(input)

        return hashBytes.joinToString("") { "%02x".format(it) }
    }

    /**
     * Computes the Argon2id authentication verifier sent during registration and login.
     *
     * Cryptographic parameters:
     * - **Mode:** Argon2id (hybrid data-dependent and data-independent memory access)
     * - **Memory Cost (`m`):** 65,536 KiB (64 MiB RAM footprint)
     * - **Time Cost (`t`):** 3 iterations
     * - **Parallelism (`p`):** 1 lane/thread
     * - **Output Length:** 32 bytes
     *
     * @param input Raw UTF-8 bytes of the user's passphrase.
     * @return Standard Argon2 encoded verifier string.
     */
    private fun computeAuthVerifier(input: ByteArray): String {
        val salt = "kosh_salty".toByteArray(Charsets.UTF_8)

        val result = argon2.hash(
            mode = Argon2Mode.ARGON2_ID,
            password = input,
            salt = salt,
            tCostInIterations = 3,
            mCostInKibibyte = 65536,
            parallelism = 1,
            hashLengthInBytes = 32,
        )

        return result.encodedOutputAsString()
    }

    /**
     * Derives a domain-separated 32-byte Key Encryption Key (KEK) from [passphrase]
     * using Argon2id (`kosh_vault` salt) to wrap and unwrap [MasterVaultKey] locally.
     */
    fun deriveKek(passphrase: String): ByteArray {
        val passBytes = passphrase.toByteArray(Charsets.UTF_8)
        val kekSalt = "kosh_vault".toByteArray(Charsets.UTF_8)

        val result = argon2.hash(
            mode = Argon2Mode.ARGON2_ID,
            password = passBytes,
            salt = kekSalt,
            tCostInIterations = 3,
            mCostInKibibyte = 65536,
            parallelism = 1,
            hashLengthInBytes = 32
        )

        return result.rawHashAsByteArray()
    }

    /**
     * Normalizes a recovery phrase by stripping numbering and punctuation, trimming whitespace,
     * and collapsing into canonical single-space-separated BIP-39 words.
     */
    fun normalizeRecoveryPhrase(phrase: String): String =
        Bip39Sas.normalizePhrase(phrase)

    /**
     * Derives an [AuthCredential] pair from a user's [recoveryPhrase].
     *
     * In the passkey-first Zero-Knowledge model, the 24-word recovery phrase serves as the
     * master recovery seed. Its SHA-256 digest acts as the 32-byte identity hash for PoW and
     * database lookup, while its Argon2id hash serves as the authentication verifier.
     *
     * @param recoveryPhrase 24-word BIP-39 recovery phrase or master passphrase string.
     * @return The derived [AuthCredential] containing identity hash and Argon2id verifier.
     */
    fun deriveCredentialsFromRecoveryPhrase(recoveryPhrase: String): AuthCredential {
        val normalized = normalizeRecoveryPhrase(recoveryPhrase)
        val phraseBytes = normalized.toByteArray(Charsets.UTF_8)
        return AuthCredential(
            computeIdentityHash(phraseBytes),
            computeAuthVerifier(phraseBytes)
        )
    }

    /**
     * Derives the 32-byte Key Encryption Key (KEK) from a user's [recoveryPhrase].
     *
     * @param recoveryPhrase 24-word BIP-39 recovery phrase or master passphrase string.
     * @return 32-byte AES-GCM Key Encryption Key.
     */
    fun deriveKekFromRecoveryPhrase(recoveryPhrase: String): ByteArray {
        val normalized = normalizeRecoveryPhrase(recoveryPhrase)
        return deriveKek(normalized)
    }
}