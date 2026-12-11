package project.kosh.core.auth

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import project.kosh.core.crypto.AesGcmEnvelope
import project.kosh.core.crypto.IdentityManager
import project.kosh.core.crypto.MasterVaultKey

/**
 * Helper encapsulating WebAuthn challenge validation, biometric error formatting, and
 * Argon2id + AES-256-GCM vault-key unwrapping for [PasskeyAuthManager].
 */
internal object PasskeyVaultUnlocker {

    fun validateChallengeJson(json: Json, rawJson: String, contextLabel: String): String? =
        try {
            val root = json.parseToJsonElement(rawJson)
            if (root !is JsonObject) {
                "Invalid $contextLabel challenge: Expected JSON object"
            } else {
                null
            }
        } catch (e: Exception) {
            "Invalid $contextLabel challenge: ${e.message}"
        }

    fun formatAuthenticatorError(
        error: Exception,
        contextLabel: String,
        fallback: String
    ): String {
        val detail = error.message
        return if (detail?.contains("challenge", ignoreCase = true) == true) {
            "Invalid $contextLabel challenge: $detail"
        } else {
            detail ?: fallback
        }
    }

    fun unlockVaultWithPassphrase(
        identityManager: IdentityManager,
        sessionManager: SessionManager,
        wrappedVaultKeyHex: String,
        passphrase: String
    ): MasterVaultKey? {
        val cleanKeyHex = wrappedVaultKeyHex.trim()
        if (passphrase.isBlank() || cleanKeyHex.isBlank()) return null

        val normalized = identityManager.normalizeRecoveryPhrase(passphrase)
        if (normalized.isNotBlank()) {
            unwrapWithCandidate(identityManager, sessionManager, cleanKeyHex, normalized)?.let {
                return it
            }
        }
        return unwrapWithCandidate(identityManager, sessionManager, cleanKeyHex, passphrase.trim())
    }

    fun unwrapWithCandidate(
        identityManager: IdentityManager,
        sessionManager: SessionManager,
        wrappedVaultKeyHex: String,
        candidate: String
    ): MasterVaultKey? = try {
        val kek = identityManager.deriveKek(candidate)
        try {
            val masterKey = AesGcmEnvelope.unwrap(wrappedVaultKeyHex, kek)
            sessionManager.saveVaultKey(masterKey)
            masterKey
        } finally {
            kek.fill(0)
        }
    } catch (_: Exception) {
        null
    }
}
