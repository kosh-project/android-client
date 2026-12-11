package project.kosh.core.auth

import project.kosh.core.crypto.MasterVaultKey

/**
 * Result state emitted during FIDO2 / WebAuthn passkey registration.
 */
sealed interface PasskeyRegisterResult {
    data object Success : PasskeyRegisterResult
    data object Cancelled : PasskeyRegisterResult
    data class Error(val message: String, val cause: Throwable? = null) : PasskeyRegisterResult
}

/**
 * Result state emitted during discoverable FIDO2 / WebAuthn passkey login.
 */
sealed interface PasskeyLoginResult {
    data class Success(
        val token: String,
        val wrappedVaultKey: String,
        val masterVaultKey: MasterVaultKey? = null
    ) : PasskeyLoginResult

    data object Cancelled : PasskeyLoginResult
    data class Error(val message: String, val cause: Throwable? = null) : PasskeyLoginResult
}
