package project.kosh.core.crypto

import java.security.SecureRandom
import java.util.Arrays

/**
 * In-memory holder for the 256-bit (32-byte) Master Vault Key (`K_vault`).
 *
 * Implements [AutoCloseable] so sensitive key material can be deterministically
 * zeroed from JVM heap buffers via [close] once a pairing or unlock ceremony
 * completes. Overrides [toString] to return `"[REDACTED]"` to prevent key bytes
 * from leaking into logs or crash diagnostics.
 *
 * @property keyBytes Raw 32-byte symmetric key material.
 */
class MasterVaultKey(val keyBytes: ByteArray) : AutoCloseable {
    init {
        require(keyBytes.size == KEY_SIZE_BYTES) {
            "MasterVaultKey must be exactly $KEY_SIZE_BYTES bytes, got ${keyBytes.size}"
        }
    }

    /** Whether [close] has already wiped [keyBytes]. */
    var isClosed: Boolean = false
        private set

    /**
     * Overwrites the 32-byte key buffer with zeroes in memory.
     */
    override fun close() {
        if (!isClosed) {
            Arrays.fill(keyBytes, 0.toByte())
            isClosed = true
        }
    }

    override fun toString(): String = "[REDACTED]"

    companion object {
        const val KEY_SIZE_BYTES = 32

        /**
         * Generates a fresh 256-bit Master Vault Key using [random].
         */
        fun generate(random: SecureRandom = SecureRandom()): MasterVaultKey {
            val bytes = ByteArray(KEY_SIZE_BYTES)
            random.nextBytes(bytes)
            return MasterVaultKey(bytes)
        }
    }
}
