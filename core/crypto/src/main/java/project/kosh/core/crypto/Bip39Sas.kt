package project.kosh.core.crypto

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Short Authentication String (SAS) word generator for Trust-On-First-Use (TOFU)
 * device pairing and BIP-39 mnemonic generator for Zero-Knowledge account recovery.
 *
 * ### Strict Separation
 * - **SAS Pairing Words ([deriveWords]):** 12 BIP-39 words derived from the first 16 bytes
 *   (128 entropy bits + 4 checksum bits) of the server TLS certificate SHA-256 fingerprint.
 *   Used strictly for out-of-band TOFU verification against the server terminal.
 * - **Account Recovery Phrase ([generateRecoveryPhrase], [deriveRecoveryWords]):** 24 BIP-39
 *   words derived from 32 bytes (256 entropy bits + 8 checksum bits) of cryptographically
 *   secure random entropy. Used for Master Vault Key wrapping and offline cold storage recovery.
 */
object Bip39Sas {

    const val ENTROPY_BYTES = 16
    const val WORD_COUNT = 12
    const val BITS_PER_WORD = 11

    const val SAS_ENTROPY_BYTES = 16
    const val SAS_WORD_COUNT = 12

    const val RECOVERY_ENTROPY_BYTES = 32
    const val RECOVERY_WORD_COUNT = 24

    private val WHITESPACE_AND_INVISIBLES_REGEX =
        "[\\u200B-\\u200D\\uFEFF\\u00A0\\u1680\\u2000-\\u200A\\u202F\\u205F\\u3000]".toRegex()
    private val TOKEN_DELIMITER_REGEX = "[\\s,;|\n\r\t]+".toRegex()
    private val NUMBER_PREFIX_REGEX = "^\\[?\\d+\\]?[.:)\\s-]*".toRegex()
    private val HASH_PREFIX_REGEX = "^#\\d+[.:)\\s-]*".toRegex()
    private val NON_ALPHA_REGEX = "[^a-z]".toRegex()

    /**
     * Generates a random 24-word BIP-39 recovery phrase from 256 bits of entropy.
     */
    fun generateRecoveryPhrase(random: SecureRandom = SecureRandom()): List<String> {
        val entropy = ByteArray(RECOVERY_ENTROPY_BYTES)
        random.nextBytes(entropy)
        return deriveRecoveryWords(entropy)
    }

    /**
     * Derives 24 BIP-39 mnemonic words from 32 bytes (256 bits) of entropy + 8-bit checksum.
     *
     * @throws IllegalArgumentException If [entropy] contains fewer than 32 bytes.
     */
    fun deriveRecoveryWords(entropy: ByteArray): List<String> {
        require(entropy.size >= RECOVERY_ENTROPY_BYTES) {
            "Recovery entropy too short: expected at least $RECOVERY_ENTROPY_BYTES bytes, " +
                "got ${entropy.size}"
        }
        return deriveMnemonicWords(
            entropy = entropy,
            entropyBytes = RECOVERY_ENTROPY_BYTES,
            checksumBits = 8,
            wordCount = RECOVERY_WORD_COUNT
        )
    }

    /**
     * Derives 12 BIP-39 SAS verification words from at least 16 bytes of a certificate fingerprint.
     *
     * @throws IllegalArgumentException If [fingerprintBytes] contains fewer than 16 bytes.
     */
    fun deriveWords(fingerprintBytes: ByteArray): List<String> {
        require(fingerprintBytes.size >= ENTROPY_BYTES) {
            "Certificate fingerprint too short: expected at least $ENTROPY_BYTES bytes, " +
                "got ${fingerprintBytes.size}"
        }
        return deriveMnemonicWords(
            entropy = fingerprintBytes,
            entropyBytes = ENTROPY_BYTES,
            checksumBits = 4,
            wordCount = WORD_COUNT
        )
    }

    /**
     * Extracts and normalizes canonical BIP-39 words from free-form user input, stripping
     * numbering prefixes (e.g. `1.`, `12)`, `#3`), commas, and invisible Unicode spacing.
     */
    fun extractWords(phrase: String): List<String> {
        val sanitized = phrase
            .replace(WHITESPACE_AND_INVISIBLES_REGEX, " ")
            .trim()
            .lowercase()

        return sanitized
            .split(TOKEN_DELIMITER_REGEX)
            .map { token ->
                token.replace(NUMBER_PREFIX_REGEX, "")
                    .replace(HASH_PREFIX_REGEX, "")
                    .replace(NON_ALPHA_REGEX, "")
            }
            .filter { it.isNotEmpty() }
    }

    /**
     * Normalizes a recovery phrase into canonical single-space-separated BIP-39 words.
     */
    fun normalizePhrase(phrase: String): String =
        extractWords(phrase).joinToString(" ")

    /**
     * Validates whether [phrase] consists of 12 or 24 valid BIP-39 dictionary words.
     */
    fun isValidPhrase(phrase: String): Boolean {
        val words = extractWords(phrase)
        if (words.size != RECOVERY_WORD_COUNT && words.size != SAS_WORD_COUNT) return false
        return words.all(::isValidWord)
    }

    /**
     * Validates whether [phrase] consists of exactly 24 valid BIP-39 dictionary words.
     */
    fun isValidRecoveryPhrase(phrase: String): Boolean {
        val words = extractWords(phrase)
        if (words.size != RECOVERY_WORD_COUNT) return false
        return words.all(::isValidWord)
    }

    /**
     * Formats 12 BIP-39 words into 3 lines of 4 words each, matching the CLI pairing overlay.
     */
    fun formatGrid(words: List<String>): List<String> {
        require(words.size == WORD_COUNT) {
            "Expected exactly $WORD_COUNT words, got ${words.size}"
        }
        return List(3) { row ->
            val start = row * 4
            words.subList(start, start + 4).joinToString(" ")
        }
    }

    /**
     * Splits 12 BIP-39 words into 3 rows of 4 words each for structured grid rendering.
     */
    fun formatRows(words: List<String>): List<List<String>> {
        require(words.size == WORD_COUNT) {
            "Expected exactly $WORD_COUNT words, got ${words.size}"
        }
        return List(3) { row ->
            val start = row * 4
            words.subList(start, start + 4)
        }
    }

    /**
     * Splits 24 BIP-39 words into 6 rows of 4 words each for structured grid rendering.
     */
    fun formatRows24(words: List<String>): List<List<String>> {
        require(words.size == RECOVERY_WORD_COUNT) {
            "Expected exactly $RECOVERY_WORD_COUNT words, got ${words.size}"
        }
        return List(6) { row ->
            val start = row * 4
            words.subList(start, start + 4)
        }
    }

    /**
     * Checks whether [word] exists in the standard 2048-word English BIP-39 dictionary.
     */
    fun isValidWord(word: String): Boolean =
        Bip39WordList.WORDS.binarySearch(word.trim().lowercase()) >= 0

    private fun deriveMnemonicWords(
        entropy: ByteArray,
        entropyBytes: Int,
        checksumBits: Int,
        wordCount: Int
    ): List<String> {
        val slice = entropy.copyOfRange(0, entropyBytes)
        val checksumByte = MessageDigest.getInstance("SHA-256").digest(slice)[0].toInt()

        val totalBits = entropyBytes * 8 + checksumBits
        val bits = BooleanArray(totalBits)
        for (byteIdx in 0 until entropyBytes) {
            val byteVal = slice[byteIdx].toInt()
            for (bitIdx in 0..7) {
                bits[byteIdx * 8 + bitIdx] = ((byteVal ushr (7 - bitIdx)) and 1) == 1
            }
        }
        for (bitIdx in 0 until checksumBits) {
            bits[entropyBytes * 8 + bitIdx] = ((checksumByte ushr (7 - bitIdx)) and 1) == 1
        }

        return List(wordCount) { wordIdx ->
            var dictionaryIndex = 0
            for (bitOffset in 0 until BITS_PER_WORD) {
                if (bits[wordIdx * BITS_PER_WORD + bitOffset]) {
                    dictionaryIndex = dictionaryIndex or (1 shl (10 - bitOffset))
                }
            }
            Bip39WordList.WORDS[dictionaryIndex]
        }
    }
}
