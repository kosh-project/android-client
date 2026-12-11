package project.kosh.core.crypto

import java.math.BigInteger

/**
 * Low-level RFC 7748 Curve25519 Montgomery ladder arithmetic for X25519 key agreement.
 *
 * Isolated from [EcdhPairingCrypto] so finite-field arithmetic, scalar clamping, and
 * little-endian u-coordinate serialization remain self-contained and easy to audit.
 */
internal object X25519Curve {

    const val COORDINATE_SIZE_BYTES = 32

    private val FIELD_PRIME: BigInteger =
        BigInteger.valueOf(2).pow(255).subtract(BigInteger.valueOf(19))
    private val MONTGOMERY_A24: BigInteger = BigInteger.valueOf(121665)

    val BASE_POINT_U: ByteArray = ByteArray(COORDINATE_SIZE_BYTES).apply { this[0] = 9 }

    /**
     * Computes `X25519(scalar, uCoordinate)` over Curve25519 (`y^2 = x^3 + 486662 x^2 + x`).
     *
     * Uses the constant-step 255-bit Montgomery ladder with conditional swaps to avoid
     * scalar-dependent branch structure across bits `254..0`.
     *
     * @param scalar 32-byte little-endian private scalar (clamped internally per RFC 7748).
     * @param uCoordinate 32-byte little-endian peer public u-coordinate.
     * @return 32-byte little-endian u-coordinate of the resulting curve point.
     */
    fun scalarMult(scalar: ByteArray, uCoordinate: ByteArray): ByteArray {
        require(scalar.size == COORDINATE_SIZE_BYTES) {
            "Scalar must be $COORDINATE_SIZE_BYTES bytes"
        }
        require(uCoordinate.size == COORDINATE_SIZE_BYTES) {
            "u-coordinate must be $COORDINATE_SIZE_BYTES bytes"
        }

        val clampedScalar = clampScalar(scalar)
        val u = decodeUCoordinate(uCoordinate)

        val x1 = u
        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = u
        var z3 = BigInteger.ONE
        var swap = 0

        for (bitPosition in 254 downTo 0) {
            val byteIndex = bitPosition / 8
            val bitIndex = bitPosition % 8
            val scalarBit = (clampedScalar[byteIndex].toInt() shr bitIndex) and 1
            swap = swap xor scalarBit
            if (swap == 1) {
                val tmpX = x2
                x2 = x3
                x3 = tmpX
                val tmpZ = z2
                z2 = z3
                z3 = tmpZ
            }
            swap = scalarBit

            val sum = (x2 + z2).mod(FIELD_PRIME)
            val sumSquared = sum.multiply(sum).mod(FIELD_PRIME)
            val diff = (x2 - z2).mod(FIELD_PRIME)
            val diffSquared = diff.multiply(diff).mod(FIELD_PRIME)
            val delta = (sumSquared - diffSquared).mod(FIELD_PRIME)
            val sum3 = (x3 + z3).mod(FIELD_PRIME)
            val diff3 = (x3 - z3).mod(FIELD_PRIME)
            val dTimesA = diff3.multiply(sum).mod(FIELD_PRIME)
            val cTimesB = sum3.multiply(diff).mod(FIELD_PRIME)

            x3 = (dTimesA + cTimesB).mod(FIELD_PRIME).pow(2).mod(FIELD_PRIME)
            z3 = x1.multiply((dTimesA - cTimesB).mod(FIELD_PRIME).pow(2)).mod(FIELD_PRIME)
            x2 = sumSquared.multiply(diffSquared).mod(FIELD_PRIME)
            z2 = delta
                .multiply((sumSquared + MONTGOMERY_A24.multiply(delta)).mod(FIELD_PRIME))
                .mod(FIELD_PRIME)
        }

        if (swap == 1) {
            val tmpX = x2
            x2 = x3
            x3 = tmpX
            val tmpZ = z2
            z2 = z3
            z3 = tmpZ
        }

        val exponent = FIELD_PRIME.subtract(BigInteger.valueOf(2))
        val affineU = x2.multiply(z2.modPow(exponent, FIELD_PRIME)).mod(FIELD_PRIME)
        return encodeUCoordinate(affineU)
    }

    /**
     * Checks in constant iteration count whether every byte in [bytes] is zero.
     */
    fun isAllZero(bytes: ByteArray): Boolean {
        var accumulator = 0
        for (byte in bytes) {
            accumulator = accumulator or byte.toInt()
        }
        return accumulator == 0
    }

    private fun clampScalar(scalar: ByteArray): ByteArray {
        val clamped = scalar.copyOf(COORDINATE_SIZE_BYTES)
        clamped[0] = (clamped[0].toInt() and 248).toByte()
        clamped[31] = (clamped[31].toInt() and 127).toByte()
        clamped[31] = (clamped[31].toInt() or 64).toByte()
        return clamped
    }

    private fun decodeUCoordinate(encoded: ByteArray): BigInteger {
        val normalized = encoded.copyOf(COORDINATE_SIZE_BYTES)
        // RFC 7748 Section 5: Mask the most significant bit of the final byte.
        normalized[31] = (normalized[31].toInt() and 127).toByte()
        return BigInteger(1, normalized.reversedArray())
    }

    private fun encodeUCoordinate(value: BigInteger): ByteArray {
        val result = ByteArray(COORDINATE_SIZE_BYTES)
        val bigEndian = value.toByteArray()
        var srcOffset = 0
        var length = bigEndian.size
        if (length > COORDINATE_SIZE_BYTES && bigEndian[0] == 0.toByte()) {
            srcOffset = 1
            length--
        }
        for (i in 0 until length) {
            result[i] = bigEndian[srcOffset + length - 1 - i]
        }
        return result
    }
}
