package project.kosh.feature.auth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import project.kosh.core.auth.AuthRepository
import project.kosh.core.auth.PasskeyAuthManager
import project.kosh.core.auth.SessionManager
import project.kosh.core.crypto.Bip39Sas
import project.kosh.core.crypto.MasterVaultKey
import project.kosh.core.database.UserDataPurgeCoordinator
import project.kosh.core.model.NetworkResult

/**
 * Coordinates password-based sign-in, registration, recovery-phrase sign-in, and zero-knowledge
 * local database account isolation for [AuthViewModel].
 */
internal class AuthAccountCoordinator(
    private val scope: CoroutineScope,
    private val authRepository: AuthRepository,
    private val passkeyAuthManager: PasskeyAuthManager,
    private val sessionManager: SessionManager?,
    private val userDataPurgeCoordinator: UserDataPurgeCoordinator?,
    private val onRefreshCredentials: () -> Unit,
    private val writeAuthState: (AuthUiState) -> Unit
) {

    suspend fun handleAccountTransition(vaultKey: MasterVaultKey?, isNewAccount: Boolean) {
        val currentAccountId = vaultKey?.let { key ->
            sessionManager?.computeAccountId(key) ?: authRepository.computeAccountId(key)
        }
        val lastAccountId = sessionManager?.getLastActiveAccountId()
            ?: authRepository.getLastActiveAccountId()

        val accountChanged =
            lastAccountId != null && currentAccountId != null && lastAccountId != currentAccountId
        val replacingOrphanedData = isNewAccount &&
            lastAccountId == null &&
            userDataPurgeCoordinator?.hasExistingUserData() == true

        if (isNewAccount || accountChanged || replacingOrphanedData) {
            userDataPurgeCoordinator?.purgeAllUserData()
        }

        if (currentAccountId != null) {
            sessionManager?.saveLastActiveAccountId(currentAccountId)
                ?: authRepository.saveLastActiveAccountId(currentAccountId)
        }
    }

    fun login(username: String, passphrase: String) {
        val cleanUser = username.trim()
        if (cleanUser.isBlank() || passphrase.isBlank()) {
            writeAuthState(AuthUiState.Error("Username and passphrase cannot be blank."))
            return
        }

        launchTask("Unexpected error") {
            writeAuthState(AuthUiState.Loading("Solving PoW challenge and unlocking vault..."))
            when (val result = authRepository.login(cleanUser, passphrase)) {
                is NetworkResult.Success -> {
                    handleAccountTransition(authRepository.getVaultKey(), isNewAccount = false)
                    writeAuthState(AuthUiState.Success(isNewRegistration = false))
                }
                is NetworkResult.Failure ->
                    writeAuthState(AuthUiState.Error(failureMessage(result)))
            }
        }
    }

    fun register(username: String, passphrase: String) {
        val cleanUser = username.trim()
        if (cleanUser.length < MIN_USERNAME_LENGTH) {
            writeAuthState(AuthUiState.Error("Username must be at least 3 characters."))
            return
        }
        if (passphrase.length < MIN_PASSPHRASE_LENGTH) {
            writeAuthState(AuthUiState.Error("Passphrase must be at least 8 characters."))
            return
        }

        launchTask("Unexpected error") {
            clearLocalPasskeys()
            writeAuthState(AuthUiState.Loading("Generating vault keys & creating account..."))
            when (val registerResult = authRepository.register(cleanUser, passphrase)) {
                is NetworkResult.Success -> completeLoginAfterRegister(cleanUser, passphrase)
                is NetworkResult.Failure -> {
                    writeAuthState(AuthUiState.Error(failureMessage(registerResult)))
                }
            }
        }
    }

    fun recoverWithPassphrase(recoveryPassphrase: String) {
        val cleanPhrase = Bip39Sas.normalizePhrase(recoveryPassphrase)
        if (cleanPhrase.isBlank()) {
            writeAuthState(AuthUiState.Error("Recovery passphrase cannot be blank."))
            return
        }

        launchTask("Recovery failed") {
            clearLocalPasskeys()
            writeAuthState(AuthUiState.Loading("Verifying recovery phrase & unlocking vault..."))
            when (val result = authRepository.loginWithRecoveryPhrase(cleanPhrase)) {
                is NetworkResult.Success -> {
                    authRepository.getVaultKey()?.let { masterKey ->
                        handleAccountTransition(masterKey, isNewAccount = false)
                    }
                    writeAuthState(AuthUiState.Success(isNewRegistration = false))
                }
                is NetworkResult.Failure ->
                    writeAuthState(AuthUiState.Error(failureMessage(result)))
            }
        }
    }

    fun clearLocalPasskeys() {
        passkeyAuthManager.clearPasskeys()
        onRefreshCredentials()
    }

    private suspend fun completeLoginAfterRegister(username: String, passphrase: String) {
        writeAuthState(AuthUiState.Loading("Authenticating session..."))
        when (val loginResult = authRepository.login(username, passphrase)) {
            is NetworkResult.Success -> {
                handleAccountTransition(
                    vaultKey = authRepository.getVaultKey(),
                    isNewAccount = true
                )
                writeAuthState(AuthUiState.Success(isNewRegistration = true))
            }
            is NetworkResult.Failure -> {
                writeAuthState(AuthUiState.Error(failureMessage(loginResult)))
            }
        }
    }

    private fun launchTask(errorPrefix: String, block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                writeAuthState(AuthUiState.Error("$errorPrefix: ${e.message}"))
            }
        }
    }

    private fun failureMessage(failure: NetworkResult.Failure): String =
        if (failure is NetworkResult.Http) failure.serverMessage else failure.userMessage

    private companion object {
        const val MIN_USERNAME_LENGTH = 3
        const val MIN_PASSPHRASE_LENGTH = 8
    }
}
