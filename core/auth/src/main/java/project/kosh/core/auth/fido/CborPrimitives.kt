package project.kosh.core.auth.fido

import java.io.ByteArrayOutputStream
import java.math.BigInteger

/**
 * Low-level RFC 8949 CBOR byte-string header framing and EC coordinate normalization helpers
 * used by [CborEncoder].
 */
internal object CborPrimitives {

    /** Writes the CBOR major type 2 (byte string) definite-length header into [output]. */
    fun writeByteStringHeader(size: Int, output: ByteArrayOutputStream) {
        when {
            size <= 23 -> output.write(0x40 or size)
            size <= 0xff -> {
                output.write(0x58)
                output.write(size)
            }
            size <= 0xffff -> {
                output.write(0x59)
                output.write((size ushr 8) and 0xff)
                output.write(size and 0xff)
            }
            else -> {
                output.write(0x5a)
                output.write((size ushr 24) and 0xff)
                output.write((size ushr 16) and 0xff)
                output.write((size ushr 8) and 0xff)
                output.write(size and 0xff)
            }
        }
    }

    /**
     * Normalizes a [BigInteger] EC affine coordinate into an exact 32-byte unsigned big-endian
     * array, stripping sign-bit prefixes (33 bytes) or left-padding leading zeros (< 32 bytes).
     */
    fun BigInteger.toUnsigned32ByteArray(): ByteArray {
        val raw = toByteArray()
        return when {
            raw.size == 32 -> raw
            raw.size > 32 -> raw.copyOfRange(raw.size - 32, raw.size)
            else -> ByteArray(32).apply {
                System.arraycopy(raw, 0, this, 32 - raw.size, raw.size)
            }
        }
    }
}
