package project.kosh.core.auth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import project.kosh.core.crypto.AesGcmEnvelope
import project.kosh.core.crypto.HashcashSolver
import project.kosh.core.crypto.IdentityManager
import project.kosh.core.crypto.MasterVaultKey
import project.kosh.core.model.AuthCredential
import project.kosh.core.model.AuthResponse
import project.kosh.core.model.LoginRequest
import project.kosh.core.model.NetworkResult
import project.kosh.core.model.RegisterRequest
import project.kosh.core.model.VaultRecoveryRequest
import project.kosh.core.network.AuthClient
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Domain repository orchestrating user authentication, registration, session lifecycle,
 * and Zero-Knowledge [MasterVaultKey] envelope wrapping/unwrapping.
 */
@Singleton
class AuthRepository @Inject constructor(
    private val authClient: AuthClient,
    private val sessionManager: SessionManager,
    private val hashcashSolver: HashcashSolver,
    private val identityManager: IdentityManager
) {

    /**
     * Registers a new user account with [username] and [passphrase], generating and wrapping
     * a fresh 32-byte [MasterVaultKey] locally before uploading the envelope.
     */
    suspend fun register(username: String, passphrase: String): NetworkResult<Unit> =
        withContext(Dispatchers.IO) {
            val credentials = identityManager.deriveCredentials(username, passphrase)
            val kek = identityManager.deriveKek(passphrase)
            executeRegistration(credentials, kek, persistedUsername = username)
        }

    /**
     * Registers a new passkey-first account backed by a 24-word BIP-39 [recoveryPhrase].
     */
    suspend fun registerWithRecoveryPhrase(recoveryPhrase: String): NetworkResult<Unit> =
        withContext(Dispatchers.IO) {
            val normalized = identityManager.normalizeRecoveryPhrase(recoveryPhrase)
            val credentials = identityManager.deriveCredentialsFromRecoveryPhrase(normalized)
            val kek = identityManager.deriveKekFromRecoveryPhrase(normalized)
            executeRegistration(credentials, kek, persistedUsername = PASSKEY_USER_ALIAS)
        }

    /**
     * Backward-compatible registration overload accepting pre-derived [AuthCredential].
     */
    suspend fun register(credential: AuthCredential): NetworkResult<Unit> =
        withContext(Dispatchers.IO) {
            executeRegistration(
                credentials = credential,
                kek = ByteArray(MasterVaultKey.KEY_SIZE_BYTES),
                persistedUsername = null
            )
        }

    /**
     * Authenticates an existing account with [username] and [passphrase], unwrapping the
     * server-stored [MasterVaultKey] envelope using the locally derived KEK.
     */
    suspend fun login(username: String, passphrase: String): NetworkResult<String> =
        withContext(Dispatchers.IO) {
            val credentials = identityManager.deriveCredentials(username, passphrase)
            val kek = identityManager.deriveKek(passphrase)
            executeLoginAndUnwrap(
                credentials = credentials,
                kek = kek,
                persistedUsername = username,
                unlockErrorMessage = "Failed to unlock vault key with provided passphrase"
            )
        }

    /**
     * Authenticates and restores vault access using a 24-word BIP-39 [recoveryPhrase].
     */
    suspend fun loginWithRecoveryPhrase(recoveryPhrase: String): NetworkResult<String> =
        withContext(Dispatchers.IO) {
            val normalized = identityManager.normalizeRecoveryPhrase(recoveryPhrase)
            val credentials = identityManager.deriveCredentialsFromRecoveryPhrase(normalized)
            val kek = identityManager.deriveKekFromRecoveryPhrase(normalized)
            executeLoginAndUnwrap(
                credentials = credentials,
                kek = kek,
                persistedUsername = PASSKEY_USER_ALIAS,
                unlockErrorMessage = "Failed to unlock vault key with recovery phrase"
            )
        }

    /**
     * Backward-compatible login overload accepting pre-derived [AuthCredential].
     */
    suspend fun login(credential: AuthCredential): NetworkResult<String> =
        withContext(Dispatchers.IO) {
            val hashcashHeader = when (
                val pow = solvePowChallenge("login", credential.identityHash)
            ) {
                is NetworkResult.Success -> pow.data
                is NetworkResult.Failure -> return@withContext pow
            }
            val loginResult = authClient.login(
                LoginRequest(authVerifier = credential.authVerifier),
                hashcashHeader
            )
            when (loginResult) {
                is NetworkResult.Success -> {
                    sessionManager.saveToken(loginResult.data.token)
                    NetworkResult.Success(loginResult.data.token)
                }
                is NetworkResult.Failure -> loginResult
            }
        }

    /**
     * Rotates credentials and re-wraps the active [MasterVaultKey] under [newPassphrase].
     */
    suspend fun recoverCredentials(
        username: String,
        newPassphrase: String,
        revokeOtherSessions: Boolean = true
    ): NetworkResult<Unit> = withContext(Dispatchers.IO) {
        val currentToken = sessionManager.getToken()
            ?: return@withContext NetworkResult.Unknown(
                userMessage = "Active session required for credential recovery",
                cause = IllegalStateException("Not logged in")
            )

        val currentMasterKey = sessionManager.getVaultKey()
            ?: return@withContext NetworkResult.Unknown(
                userMessage = "Master Vault Key must be unlocked to rotate credentials",
                cause = IllegalStateException("Vault key not available")
            )

        val newCredentials = identityManager.deriveCredentials(username, newPassphrase)
        val newKek = identityManager.deriveKek(newPassphrase)
        val rewrappedVaultKey = try {
            AesGcmEnvelope.wrap(currentMasterKey, newKek)
        } finally {
            newKek.fill(0)
        }

        val request = VaultRecoveryRequest(
            identityHash = newCredentials.identityHash,
            authVerifier = newCredentials.authVerifier,
            wrappedVaultKey = rewrappedVaultKey,
            revokeOtherSessions = revokeOtherSessions
        )
        authClient.recoverCredentials(request, currentToken)
    }

    fun logout() {
        sessionManager.clearToken()
    }

    fun getActiveUsername(): String? = sessionManager.getUsername()

    fun isLoggedIn(): Boolean =
        sessionManager.getToken() != null && sessionManager.getVaultKey() != null

    fun hasStoredCredentials(): Boolean =
        sessionManager.getToken() != null ||
            sessionManager.getVaultKey() != null ||
            sessionManager.getUsername() != null

    fun hasVaultKey(): Boolean = sessionManager.getVaultKey() != null

    fun getVaultKey(): MasterVaultKey? = sessionManager.getVaultKey()

    fun hasPendingRegistrationTicket(): Boolean =
        !sessionManager.getRegistrationTicket().isNullOrBlank()

    fun saveSessionToken(token: String) {
        sessionManager.saveToken(token)
    }

    fun getLastActiveAccountId(): String? = sessionManager.getLastActiveAccountId()

    fun saveLastActiveAccountId(accountId: String) {
        sessionManager.saveLastActiveAccountId(accountId)
    }

    fun computeAccountId(vaultKey: MasterVaultKey): String =
        sessionManager.computeAccountId(vaultKey)

    private suspend fun executeRegistration(
        credentials: AuthCredential,
        kek: ByteArray,
        persistedUsername: String?
    ): NetworkResult<Unit> = try {
        val hashcashHeader = when (
            val pow = solvePowChallenge("register", credentials.identityHash)
        ) {
            is NetworkResult.Success -> pow.data
            is NetworkResult.Failure -> return pow
        }

        val masterKey = MasterVaultKey.generate()
        val wrappedVaultKey = AesGcmEnvelope.wrap(masterKey, kek)
        val requestDto = RegisterRequest(
            authVerifier = credentials.authVerifier,
            wrappedVaultKey = wrappedVaultKey
        )

        val registerResult = authClient.register(requestDto, hashcashHeader)
        if (registerResult is NetworkResult.Success) {
            sessionManager.saveVaultKey(masterKey)
            if (persistedUsername != null) {
                sessionManager.saveUsername(persistedUsername)
            }
        }
        registerResult
    } finally {
        kek.fill(0)
    }

    private suspend fun executeLoginAndUnwrap(
        credentials: AuthCredential,
        kek: ByteArray,
        persistedUsername: String,
        unlockErrorMessage: String
    ): NetworkResult<String> = try {
        val hashcashHeader = when (
            val pow = solvePowChallenge("login", credentials.identityHash)
        ) {
            is NetworkResult.Success -> pow.data
            is NetworkResult.Failure -> return pow
        }

        val loginResult = authClient.login(
            LoginRequest(authVerifier = credentials.authVerifier),
            hashcashHeader
        )
        when (loginResult) {
            is NetworkResult.Success -> unwrapAndPersistSession(
                authResponse = loginResult.data,
                kek = kek,
                persistedUsername = persistedUsername,
                unlockErrorMessage = unlockErrorMessage
            )
            is NetworkResult.Failure -> loginResult
        }
    } finally {
        kek.fill(0)
    }

    private fun unwrapAndPersistSession(
        authResponse: AuthResponse,
        kek: ByteArray,
        persistedUsername: String,
        unlockErrorMessage: String
    ): NetworkResult<String> {
        val masterKey = try {
            AesGcmEnvelope.unwrap(authResponse.wrappedVaultKey, kek)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return NetworkResult.fromThrowable(IllegalStateException(unlockErrorMessage, error))
        }

        sessionManager.saveToken(authResponse.token)
        sessionManager.saveVaultKey(masterKey)
        sessionManager.saveUsername(persistedUsername)
        return NetworkResult.Success(authResponse.token)
    }

    private suspend fun solvePowChallenge(
        action: String,
        identityHash: String
    ): NetworkResult<String> {
        val challenge = when (val challengeResult = authClient.fetchChallenge(action)) {
            is NetworkResult.Success -> challengeResult.data.challenge
            is NetworkResult.Failure -> return challengeResult
        }
        return NetworkResult.Success(hashcashSolver.solve(identityHash, challenge))
    }

    private companion object {
        private const val PASSKEY_USER_ALIAS = "kosh-passkey-user"
    }
}
