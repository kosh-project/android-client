package project.kosh.feature.auth

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import project.kosh.core.auth.AuthRepository
import project.kosh.core.auth.PasskeyAuthManager
import project.kosh.core.auth.PasskeyLoginResult
import project.kosh.core.auth.PasskeyRegisterResult
import project.kosh.core.crypto.Bip39Sas
import project.kosh.core.crypto.MasterVaultKey
import project.kosh.core.model.NetworkResult

/**
 * Coordinates FIDO2 passkey sign-in, passkey registration with BIP-39 recovery phrases,
 * ticket-based device enrollment, and Argon2id vault unwrapping for [AuthViewModel].
 */
internal class AuthPasskeyCoordinator(
    private val scope: CoroutineScope,
    private val defaultDispatcherProvider: () -> CoroutineDispatcher,
    private val authRepository: AuthRepository,
    private val passkeyAuthManager: PasskeyAuthManager,
    private val onAccountTransition: suspend (MasterVaultKey?, Boolean) -> Unit,
    private val onClearLocalPasskeys: () -> Unit,
    private val onRefreshCredentials: () -> Unit,
    private val readAuthState: () -> AuthUiState,
    private val writeAuthState: (AuthUiState) -> Unit
) {

    fun loginWithPasskey(activityContext: Context, passphrase: String? = null) {
        launchTask("Passkey login failed") {
            writeAuthState(AuthUiState.Loading("Awaiting biometric authorization..."))
            when (val result = passkeyAuthManager.loginWithPasskey(activityContext, passphrase)) {
                is PasskeyLoginResult.Success -> {
                    val masterKey = result.masterVaultKey ?: authRepository.getVaultKey()
                    if (masterKey != null) {
                        onAccountTransition(masterKey, false)
                    }
                    val isUnlocked = result.masterVaultKey != null || authRepository.isLoggedIn()
                    writeAuthState(
                        if (isUnlocked) {
                            AuthUiState.Success(isNewRegistration = false)
                        } else {
                            AuthUiState.VaultUnlockRequired(
                                token = result.token,
                                wrappedVaultKey = result.wrappedVaultKey
                            )
                        }
                    )
                }
                is PasskeyLoginResult.Cancelled -> writeAuthState(AuthUiState.Idle)
                is PasskeyLoginResult.Error -> writeAuthState(AuthUiState.Error(result.message))
            }
        }
    }

    fun registerWithPasskey(activityContext: Context) {
        launchTask("Registration failed") {
            onClearLocalPasskeys()
            writeAuthState(
                AuthUiState.Loading("Generating Zero-Knowledge vault & recovery phrase...")
            )
            val recoveryWords = Bip39Sas.generateRecoveryPhrase()
            val recoveryPhrase = recoveryWords.joinToString(" ")

            writeAuthState(AuthUiState.Loading("Solving PoW puzzle & creating account..."))
            when (val regResult = authRepository.registerWithRecoveryPhrase(recoveryPhrase)) {
                is NetworkResult.Success -> {
                    completeLoginWithRecoveryPhrase(recoveryPhrase, recoveryWords)
                }
                is NetworkResult.Failure -> {
                    writeAuthState(AuthUiState.Error(failureMessage(regResult)))
                }
            }
        }
    }

    fun unlockVault(wrappedVaultKey: String, passphrase: String) {
        val currentToken = (readAuthState() as? AuthUiState.VaultUnlockRequired)?.token.orEmpty()
        if (passphrase.isBlank()) {
            writeAuthState(
                AuthUiState.VaultUnlockRequired(
                    token = currentToken,
                    wrappedVaultKey = wrappedVaultKey,
                    errorMessage = "Passphrase cannot be blank."
                )
            )
            return
        }

        scope.launch {
            writeAuthState(
                AuthUiState.VaultUnlockRequired(
                    token = currentToken,
                    wrappedVaultKey = wrappedVaultKey,
                    errorMessage = null,
                    isUnlocking = true
                )
            )
            try {
                val unlockedKey = withContext(defaultDispatcherProvider()) {
                    passkeyAuthManager.unlockVaultWithPassphrase(wrappedVaultKey, passphrase)
                }
                if (unlockedKey != null) {
                    onAccountTransition(unlockedKey, false)
                    writeAuthState(AuthUiState.Success(isNewRegistration = false))
                } else {
                    writeAuthState(
                        AuthUiState.VaultUnlockRequired(
                            token = currentToken,
                            wrappedVaultKey = wrappedVaultKey,
                            errorMessage = "Invalid passphrase. Could not unwrap vault key.",
                            isUnlocking = false
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                writeAuthState(
                    AuthUiState.VaultUnlockRequired(
                        token = currentToken,
                        wrappedVaultKey = wrappedVaultKey,
                        errorMessage = "Vault unlock error: ${e.message}",
                        isUnlocking = false
                    )
                )
            }
        }
    }

    fun enrollPasskeyWithTicket(
        activityContext: Context,
        registrationTicket: String,
        deviceNickname: String? = null
    ) {
        launchTask("Passkey enrollment failed") {
            writeAuthState(
                AuthUiState.Loading("Enrolling passkey with Android Credential Manager...")
            )
            val registerResult = passkeyAuthManager.registerPasskeyWithTicket(
                activityContext = activityContext,
                registrationTicket = registrationTicket,
                deviceNickname = deviceNickname ?: "Android Device"
            )
            when (registerResult) {
                is PasskeyRegisterResult.Success -> {
                    completePasskeyLoginAfterEnrollment(activityContext)
                }
                is PasskeyRegisterResult.Cancelled -> {
                    writeAuthState(AuthUiState.Error("Passkey enrollment cancelled"))
                }
                is PasskeyRegisterResult.Error -> {
                    writeAuthState(
                        AuthUiState.Error("Passkey enrollment failed: ${registerResult.message}")
                    )
                }
            }
        }
    }

    private suspend fun completeLoginWithRecoveryPhrase(
        recoveryPhrase: String,
        recoveryWords: List<String>
    ) {
        writeAuthState(AuthUiState.Loading("Authenticating session..."))
        when (val loginResult = authRepository.loginWithRecoveryPhrase(recoveryPhrase)) {
            is NetworkResult.Success -> {
                onAccountTransition(authRepository.getVaultKey(), true)
                writeAuthState(
                    AuthUiState.Success(
                        isNewRegistration = true,
                        recoveryWords = recoveryWords
                    )
                )
            }
            is NetworkResult.Failure -> {
                writeAuthState(AuthUiState.Error(failureMessage(loginResult)))
            }
        }
    }

    private suspend fun completePasskeyLoginAfterEnrollment(activityContext: Context) {
        when (val loginResult = passkeyAuthManager.loginWithPasskey(activityContext)) {
            is PasskeyLoginResult.Success -> {
                onRefreshCredentials()
                writeAuthState(AuthUiState.Success(isNewRegistration = false))
            }
            is PasskeyLoginResult.Cancelled -> {
                writeAuthState(AuthUiState.Error("Passkey login cancelled"))
            }
            is PasskeyLoginResult.Error -> {
                writeAuthState(AuthUiState.Error("Passkey login failed: ${loginResult.message}"))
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
}
