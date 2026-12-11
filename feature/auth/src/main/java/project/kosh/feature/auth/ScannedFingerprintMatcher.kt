package project.kosh.feature.auth

import project.kosh.core.crypto.Bip39Sas
import project.kosh.core.network.ServerConfigurationStore
import java.security.MessageDigest

/**
 * Outcome of comparing a scanned QR payload or text code against a probed TLS certificate's
 * 32-byte SHA-256 fingerprint.
 */
internal sealed interface FingerprintMatchOutcome {
    data object Matched : FingerprintMatchOutcome
    data class Mismatched(val scannedPreview: String) : FingerprintMatchOutcome
}

/**
 * Matches binary QR payloads, 12-bit shifted raw QR byte-mode codewords, hex/Base64 strings,
 * ISO-8859-1 raw strings, and 12-word BIP-39 SAS phrases against a server's SHA-256 fingerprint.
 */
internal object ScannedFingerprintMatcher {

    private const val FINGERPRINT_BYTES = 32
    private const val SHIFTED_CODEWORD_MIN_BYTES = 34
    private const val QR_BYTE_MODE_ID = 4
    private const val SAS_WORD_COUNT = 12

    fun evaluate(
        expectedFingerprint: ByteArray,
        expectedSasWords: List<String>,
        rawBytes: ByteArray?,
        rawValue: String?
    ): FingerprintMatchOutcome {
        val matched = matchesRawBytes(expectedFingerprint, rawBytes) ||
            matchesShiftedCodewords(expectedFingerprint, rawBytes) ||
            matchesEncodedText(expectedFingerprint, expectedSasWords, rawValue)

        if (matched) return FingerprintMatchOutcome.Matched

        return FingerprintMatchOutcome.Mismatched(
            scannedPreview = formatPreview(rawBytes, rawValue)
        )
    }

    private fun matchesRawBytes(expected: ByteArray, rawBytes: ByteArray?): Boolean {
        if (rawBytes == null || rawBytes.size < FINGERPRINT_BYTES) return false
        return containsDigestWindow(expected, rawBytes)
    }

    private fun matchesShiftedCodewords(expected: ByteArray, rawBytes: ByteArray?): Boolean {
        if (rawBytes == null || rawBytes.size < SHIFTED_CODEWORD_MIN_BYTES) return false
        val mode = (rawBytes[0].toInt() and 0xF0) ushr 4
        if (mode != QR_BYTE_MODE_ID) return false

        val payloadLen = ((rawBytes[0].toInt() and 0x0F) shl 4) or
            ((rawBytes[1].toInt() and 0xF0) ushr 4)
        if (payloadLen < FINGERPRINT_BYTES || rawBytes.size < 2 + payloadLen) return false

        val unpacked = ByteArray(payloadLen) { index ->
            val highNibble = (rawBytes[1 + index].toInt() and 0x0F) shl 4
            val lowNibble = (rawBytes[2 + index].toInt() and 0xF0) ushr 4
            (highNibble or lowNibble).toByte()
        }
        return containsDigestWindow(expected, unpacked)
    }

    private fun matchesEncodedText(
        expectedFingerprint: ByteArray,
        expectedSasWords: List<String>,
        rawValue: String?
    ): Boolean {
        if (rawValue.isNullOrBlank()) return false
        val trimmed = rawValue.trim()

        val parsed = ServerConfigurationStore.parseFingerprint(trimmed)
        if (parsed != null && MessageDigest.isEqual(expectedFingerprint, parsed)) {
            return true
        }

        val isoBytes = rawValue.toByteArray(Charsets.ISO_8859_1)
        if (containsDigestWindow(expectedFingerprint, isoBytes)) {
            return true
        }

        val words = Bip39Sas.extractWords(trimmed)
        if (words.size != SAS_WORD_COUNT || expectedSasWords.size != SAS_WORD_COUNT) {
            return false
        }
        return words.indices.all { index ->
            words[index] == expectedSasWords[index].lowercase()
        }
    }

    private fun containsDigestWindow(expected: ByteArray, candidate: ByteArray): Boolean {
        if (candidate.size < FINGERPRINT_BYTES) return false
        if (candidate.size == FINGERPRINT_BYTES) {
            return MessageDigest.isEqual(expected, candidate)
        }
        for (offset in 0..(candidate.size - FINGERPRINT_BYTES)) {
            val window = candidate.copyOfRange(offset, offset + FINGERPRINT_BYTES)
            if (MessageDigest.isEqual(expected, window)) return true
        }
        return false
    }

    private fun formatPreview(rawBytes: ByteArray?, rawValue: String?): String = when {
        !rawValue.isNullOrBlank() && rawValue.all(::isPrintableAscii) -> rawValue.trim()
        rawBytes != null -> ServerConfigurationStore.bytesToHex(rawBytes)
        !rawValue.isNullOrBlank() -> {
            ServerConfigurationStore.bytesToHex(rawValue.toByteArray(Charsets.ISO_8859_1))
        }
        else -> "Unknown code format"
    }

    private fun isPrintableAscii(ch: Char): Boolean =
        ch.code in 32..126 || ch == '\n' || ch == '\r'
}
