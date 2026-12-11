package project.kosh.core.auth

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import project.kosh.core.auth.fido.BiometricCancelledException
import project.kosh.core.auth.fido.InternalFidoAuthenticator
import project.kosh.core.crypto.IdentityManager
import project.kosh.core.crypto.MasterVaultKey
import project.kosh.core.model.NetworkResult
import project.kosh.core.model.PasskeyChallengeResponse
import project.kosh.core.model.PasskeyLoginFinishRequest
import project.kosh.core.model.PasskeyMetadataRow
import project.kosh.core.model.PasskeyRegisterFinishRequest
import project.kosh.core.network.PasskeyClient
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates FIDO2 / WebAuthn passkey enrollment, discoverable login, and vault unlocking.
 *
 * Bridges [PasskeyClient] network ceremonies, [InternalFidoAuthenticator] enclave signing,
 * [SessionManager] persistence, and [IdentityManager] Argon2id KEK derivation.
 *
 * All device nicknames are encrypted with the account [MasterVaultKey] before leaving the device.
 */
@Singleton
class PasskeyAuthManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val passkeyClient: PasskeyClient,
    private val sessionManager: SessionManager,
    private val identityManager: IdentityManager,
    private val internalAuthenticator: InternalFidoAuthenticator
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Checks whether this device holds at least one locally enrolled FIDO2 passkey. */
    fun hasEnrolledPasskeys(): Boolean = internalAuthenticator.getAllCredentials().isNotEmpty()

    /** Deletes all locally held passkey records and hardware enclave keys. */
    fun clearPasskeys() {
        internalAuthenticator.clearAllCredentials()
    }

    /**
     * Enrolls a new biometric passkey for an already-authenticated session.
     *
     * @param activityContext Host Activity context used to show the biometric prompt.
     * @param deviceNickname Optional user-supplied device label; defaults to device model.
     */
    suspend fun registerPasskey(
        activityContext: Context,
        deviceNickname: String? = null
    ): PasskeyRegisterResult = withContext(Dispatchers.IO) {
        val token = sessionManager.getToken()
            ?: return@withContext PasskeyRegisterResult.Error(
                "Active session token required for passkey registration"
            )

        executeRegistration(
            activityContext = activityContext,
            deviceNickname = deviceNickname,
            startChallenge = { passkeyClient.startRegistration(token) },
            buildFinishRequest = { challengeId, credential, encryptedMetadata ->
                PasskeyRegisterFinishRequest(
                    challengeId = challengeId,
                    credential = credential,
                    encryptedMetadata = encryptedMetadata
                )
            },
            submitFinish = { request -> passkeyClient.finishRegistration(request, token) }
        )
    }

    /**
     * Enrolls a new biometric passkey using a single-use pairing registration ticket.
     *
     * @param activityContext Host Activity context used to show the biometric prompt.
     * @param registrationTicket 64-character hex registration ticket issued by pairing ceremony.
     * @param deviceNickname Optional user-supplied device label; defaults to device model.
     */
    suspend fun registerPasskeyWithTicket(
        activityContext: Context,
        registrationTicket: String,
        deviceNickname: String? = null
    ): PasskeyRegisterResult = withContext(Dispatchers.IO) {
        executeRegistration(
            activityContext = activityContext,
            deviceNickname = deviceNickname,
            startChallenge = { passkeyClient.startRegistrationWithTicket(registrationTicket) },
            buildFinishRequest = { challengeId, credential, encryptedMetadata ->
                PasskeyRegisterFinishRequest(
                    challengeId = challengeId,
                    credential = credential,
                    encryptedMetadata = encryptedMetadata,
                    ticket = registrationTicket
                )
            },
            submitFinish = { request ->
                passkeyClient.finishRegistrationWithTicket(request, registrationTicket)
            }
        )
    }

    /**
     * Executes discoverable (resident-key) passkey login and optionally unlocks the vault.
     *
     * @param activityContext Host Activity context used to render the biometric prompt.
     * @param passphrase Optional recovery phrase or passphrase to unwrap the vault key immediately.
     */
    suspend fun loginWithPasskey(
        activityContext: Context,
        passphrase: String? = null
    ): PasskeyLoginResult = withContext(Dispatchers.IO) {
        val challengeResponse = when (val startResult = passkeyClient.startLogin()) {
            is NetworkResult.Success -> startResult.data
            is NetworkResult.Failure -> {
                return@withContext PasskeyLoginResult.Error(
                    startResult.userMessage,
                    startResult.cause
                )
            }
        }

        PasskeyVaultUnlocker.validateChallengeJson(
            json = json,
            rawJson = challengeResponse.publicKeyJson,
            contextLabel = "login"
        )?.let { errorMessage -> return@withContext PasskeyLoginResult.Error(errorMessage) }

        val credentialElement = try {
            internalAuthenticator.authenticateCredential(activityContext, challengeResponse)
        } catch (e: CancellationException) {
            throw e
        } catch (_: BiometricCancelledException) {
            return@withContext PasskeyLoginResult.Cancelled
        } catch (e: Exception) {
            val message = PasskeyVaultUnlocker.formatAuthenticatorError(
                error = e,
                contextLabel = "login",
                fallback = "Biometric sign-in failed"
            )
            return@withContext PasskeyLoginResult.Error(message, e)
        }

        val finishRequest = PasskeyLoginFinishRequest(
            challengeId = challengeResponse.challengeId,
            credential = credentialElement
        )

        when (val finishResult = passkeyClient.finishLogin(finishRequest)) {
            is NetworkResult.Success -> {
                val authResponse = finishResult.data
                sessionManager.saveToken(authResponse.token)
                val unlockedKey = if (passphrase.isNullOrBlank()) {
                    sessionManager.getVaultKey()
                } else {
                    PasskeyVaultUnlocker.unwrapWithCandidate(
                        identityManager = identityManager,
                        sessionManager = sessionManager,
                        wrappedVaultKeyHex = authResponse.wrappedVaultKey,
                        candidate = passphrase
                    )
                }
                PasskeyLoginResult.Success(
                    token = authResponse.token,
                    wrappedVaultKey = authResponse.wrappedVaultKey,
                    masterVaultKey = unlockedKey
                )
            }
            is NetworkResult.Failure -> PasskeyLoginResult.Error(
                finishResult.userMessage,
                finishResult.cause
            )
        }
    }

    /**
     * Unwraps and persists the [MasterVaultKey] using the user's passphrase or recovery phrase.
     */
    fun unlockVaultWithPassphrase(wrappedVaultKeyHex: String, passphrase: String): MasterVaultKey? =
        PasskeyVaultUnlocker.unlockVaultWithPassphrase(
            identityManager = identityManager,
            sessionManager = sessionManager,
            wrappedVaultKeyHex = wrappedVaultKeyHex,
            passphrase = passphrase
        )

    /** Lists enrolled passkey credentials sorted newest to oldest on the server. */
    suspend fun listPasskeys(token: String? = null): NetworkResult<List<PasskeyMetadataRow>> =
        passkeyClient.listPasskeys(token)

    /** Revokes a passkey both in local enclave storage and on the server. */
    suspend fun deletePasskey(credentialId: String, token: String? = null): NetworkResult<Unit> {
        internalAuthenticator.deleteCredential(credentialId)
        return passkeyClient.deletePasskey(credentialId, token)
    }

    /** Encrypts a device nickname into a hex AES-256-GCM envelope under [masterKey]. */
    fun encryptMetadata(
        metadata: String,
        masterKey: MasterVaultKey,
        random: SecureRandom = SecureRandom()
    ): String = PasskeyMetadataCodec.encryptMetadata(metadata, masterKey, random)

    /** Decrypts a hex-encoded device label produced by [encryptMetadata], or null if invalid. */
    fun decryptMetadata(encryptedHex: String, masterKey: MasterVaultKey): String? =
        PasskeyMetadataCodec.decryptMetadata(encryptedHex, masterKey)

    /** Resolves a human-readable device name for a server-returned passkey summary row. */
    fun decryptNickname(
        row: PasskeyMetadataRow,
        masterKey: MasterVaultKey? = sessionManager.getVaultKey()
    ): String = PasskeyMetadataCodec.decryptNickname(row, masterKey)

    private suspend fun executeRegistration(
        activityContext: Context,
        deviceNickname: String?,
        startChallenge: suspend () -> NetworkResult<PasskeyChallengeResponse>,
        buildFinishRequest: (
            challengeId: String,
            credential: JsonElement,
            encryptedMetadata: String
        ) -> PasskeyRegisterFinishRequest,
        submitFinish: suspend (PasskeyRegisterFinishRequest) -> NetworkResult<Unit>
    ): PasskeyRegisterResult {
        val challengeResponse = when (val startResult = startChallenge()) {
            is NetworkResult.Success -> startResult.data
            is NetworkResult.Failure -> {
                return PasskeyRegisterResult.Error(startResult.userMessage, startResult.cause)
            }
        }

        PasskeyVaultUnlocker.validateChallengeJson(
            json = json,
            rawJson = challengeResponse.publicKeyJson,
            contextLabel = "registration"
        )?.let { errorMessage -> return PasskeyRegisterResult.Error(errorMessage) }

        val encryptedMetadata = PasskeyMetadataCodec.encryptDeviceNickname(
            deviceNickname = deviceNickname,
            masterKey = sessionManager.getVaultKey()
        )

        val credentialElement = try {
            internalAuthenticator.registerCredential(activityContext, challengeResponse)
        } catch (e: CancellationException) {
            throw e
        } catch (_: BiometricCancelledException) {
            return PasskeyRegisterResult.Cancelled
        } catch (e: Exception) {
            val message = PasskeyVaultUnlocker.formatAuthenticatorError(
                error = e,
                contextLabel = "registration",
                fallback = "Registration failed"
            )
            return PasskeyRegisterResult.Error(message, e)
        }

        val finishRequest = buildFinishRequest(
            challengeResponse.challengeId,
            credentialElement,
            encryptedMetadata
        )

        return when (val finishResult = submitFinish(finishRequest)) {
            is NetworkResult.Success -> PasskeyRegisterResult.Success
            is NetworkResult.Failure -> PasskeyRegisterResult.Error(
                finishResult.userMessage,
                finishResult.cause
            )
        }
    }
}
