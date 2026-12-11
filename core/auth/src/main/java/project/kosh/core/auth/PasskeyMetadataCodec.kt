package project.kosh.core.auth

import android.os.Build
import project.kosh.core.crypto.AesGcmEnvelope
import project.kosh.core.crypto.MasterVaultKey
import project.kosh.core.model.PasskeyMetadataRow
import java.security.SecureRandom

/**
 * Encrypts, decrypts, and formats passkey device metadata envelopes under the account
 * [MasterVaultKey] (`[12B IV][ciphertext + 16B GCM tag]`, max 2048 hex characters).
 */
internal object PasskeyMetadataCodec {

    private const val MIN_METADATA_HEX_LENGTH =
        (AesGcmEnvelope.IV_SIZE_BYTES + AesGcmEnvelope.TAG_SIZE_BYTES) * 2
    private const val MAX_METADATA_HEX_LENGTH = 2048
    private const val MAX_NICKNAME_LENGTH = 200
    private const val CREDENTIAL_LABEL_PREFIX_CHARS = 8

    fun encryptMetadata(
        metadata: String,
        masterKey: MasterVaultKey,
        random: SecureRandom = SecureRandom()
    ): String {
        if (metadata.isEmpty()) return ""
        val encrypted = AesGcmEnvelope.encrypt(
            plaintext = metadata.toByteArray(Charsets.UTF_8),
            key = masterKey.keyBytes,
            random = random
        )
        val hex = AesGcmEnvelope.bytesToHex(encrypted)
        require(hex.length <= MAX_METADATA_HEX_LENGTH) {
            "Encrypted metadata exceeds maximum $MAX_METADATA_HEX_LENGTH hex characters"
        }
        return hex
    }

    fun decryptMetadata(encryptedHex: String, masterKey: MasterVaultKey): String? {
        if (encryptedHex.isEmpty()) return ""
        if (encryptedHex.length % 2 != 0 ||
            encryptedHex.length < MIN_METADATA_HEX_LENGTH ||
            encryptedHex.length > MAX_METADATA_HEX_LENGTH
        ) {
            return null
        }

        return try {
            val envelopeBytes = decodeStrictHex(encryptedHex) ?: return null
            val decrypted = AesGcmEnvelope.decrypt(envelopeBytes, masterKey.keyBytes)
            String(decrypted, Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun encryptDeviceNickname(deviceNickname: String?, masterKey: MasterVaultKey?): String {
        if (masterKey == null) return ""
        val nickname = (deviceNickname?.trim()?.ifEmpty { null } ?: resolveDefaultDeviceName())
            .take(MAX_NICKNAME_LENGTH)
        return try {
            encryptMetadata(nickname, masterKey)
        } catch (_: Exception) {
            ""
        }
    }

    fun decryptNickname(row: PasskeyMetadataRow, masterKey: MasterVaultKey?): String {
        if (masterKey != null && row.encryptedMetadata.isNotEmpty()) {
            val decrypted = decryptMetadata(row.encryptedMetadata, masterKey)
            if (!decrypted.isNullOrBlank()) return decrypted
        }
        val cleanId = row.credentialId.trim()
        val suffix = cleanId.take(CREDENTIAL_LABEL_PREFIX_CHARS)
        return if (suffix.isNotEmpty()) "Passkey ($suffix)" else "Passkey"
    }

    private fun resolveDefaultDeviceName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
        val combined = when {
            model.isEmpty() && manufacturer.isEmpty() -> "Android Device"
            manufacturer.isEmpty() -> model
            model.isEmpty() -> manufacturer
            model.startsWith(manufacturer, ignoreCase = true) -> model
            else -> "$manufacturer $model"
        }
        return combined.ifBlank { "Android Device" }
    }

    private fun decodeStrictHex(hex: String): ByteArray? {
        val cleanHex = hex.trim()
        if (cleanHex.length % 2 != 0) return null
        val result = ByteArray(cleanHex.length / 2)
        for (i in cleanHex.indices step 2) {
            val high = Character.digit(cleanHex[i], 16)
            val low = Character.digit(cleanHex[i + 1], 16)
            if (high == -1 || low == -1) return null
            result[i / 2] = ((high shl 4) or low).toByte()
        }
        return result
    }
}
