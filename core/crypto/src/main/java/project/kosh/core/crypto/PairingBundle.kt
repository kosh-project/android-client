package project.kosh.core.crypto

/**
 * Container holding the decrypted secrets transferred during device pairing.
 *
 * Implements [AutoCloseable] so the embedded [MasterVaultKey] can be zeroized promptly after
 * persistence or session handoff.
 *
 * @property registrationTicket 64-character hex single-use ticket for passkey enrollment.
 * @property vaultKey Decrypted [MasterVaultKey] for zero-knowledge vault decryption.
 */
data class PairingBundle(
    val registrationTicket: String,
    val vaultKey: MasterVaultKey
) : AutoCloseable {
    var isClosed: Boolean = false
        private set

    override fun close() {
        if (!isClosed) {
            vaultKey.close()
            isClosed = true
        }
    }
}
