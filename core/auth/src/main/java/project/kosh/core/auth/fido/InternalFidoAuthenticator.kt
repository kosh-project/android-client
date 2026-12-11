package project.kosh.core.auth.fido

import android.content.Context
import android.content.ContextWrapper
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import project.kosh.core.auth.fido.WebAuthnPayloadBuilder.extractArray
import project.kosh.core.auth.fido.WebAuthnPayloadBuilder.extractObject
import project.kosh.core.auth.fido.WebAuthnPayloadBuilder.extractString
import project.kosh.core.model.PasskeyChallengeResponse
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Native internal FIDO2 / WebAuthn authenticator backed by `AndroidKeyStore`.
 *
 * Bypasses Android OS Credential Manager domain restrictions for `.local` mDNS and self-signed
 * LAN deployments by performing EC P-256 (`secp256r1`) enrollment and assertion ceremonies
 * directly inside the device hardware enclave.
 */
@Singleton
class InternalFidoAuthenticator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val keyStoreProvider: KeyStoreProvider,
    private val biometricPromptProvider: BiometricPromptProvider
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val secureRandom = SecureRandom()
    private val credentialStore = EnrolledPasskeyStore(
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        keyStoreProvider = keyStoreProvider,
        json = json
    )

    /**
     * Canonical `android:apk-key-hash:<BASE64URL>` origin derived from the app signing cert.
     */
    val origin: String by lazy { WebAuthnPayloadBuilder.resolveApkKeyHashOrigin(context) }

    /**
     * Resolves the WebAuthn `clientDataJSON.origin` expected by the Kosh server for [rpId].
     */
    fun resolveOriginForRp(rpId: String): String =
        WebAuthnPayloadBuilder.resolveOriginForRp(rpId, origin)

    /**
     * Executes a WebAuthn passkey registration ceremony with biometric user verification.
     */
    suspend fun registerCredential(
        activityContext: Context,
        challengeResponse: PasskeyChallengeResponse
    ): JsonElement {
        val activity = activityContext.findFragmentActivity()
            ?: throw FidoAuthenticationException(
                "FragmentActivity context required for biometric enrollment"
            )

        val challengeRoot = WebAuthnPayloadBuilder.parseChallengeJson(
            challengeResponse.publicKeyJson,
            json
        )
        val serverChallenge = challengeRoot.extractString("challenge")
            ?: throw FidoAuthenticationException("Registration challenge missing 'challenge' field")
        val rpId = challengeRoot.extractObject("rp")?.extractString("id") ?: DEFAULT_RP_ID
        val userHandle = challengeRoot.extractObject("user")?.extractString("id")
            ?: throw FidoAuthenticationException("Registration challenge missing 'user.id' field")

        biometricPromptProvider.authenticate(
            activity = activity,
            title = "Enroll Biometric Passkey",
            subtitle = "Scan your fingerprint to enroll a hardware passkey for $rpId",
            cryptoObject = null
        )

        val credentialIdBytes = ByteArray(CREDENTIAL_ID_BYTES).also { secureRandom.nextBytes(it) }
        val credentialIdBase64Url = credentialIdBytes.toBase64Url()
        val keyAlias = "kosh_passkey_$credentialIdBase64Url"
        val ecPublicKey = generateEnclaveKeyPair(keyAlias)

        val clientDataBytes = WebAuthnPayloadBuilder.buildClientDataJsonBytes(
            type = "webauthn.create",
            challenge = serverChallenge,
            origin = resolveOriginForRp(rpId)
        )
        val rpIdHash = sha256(rpId.toByteArray(Charsets.UTF_8))
        val attestationBytes = CborEncoder.encodeAttestationObject(
            rpIdHash = rpIdHash,
            credentialId = credentialIdBytes,
            ecPublicKey = ecPublicKey,
            signCount = 0
        )

        credentialStore.saveSingleCredential(
            EnrolledPasskeyRecord(
                credentialId = credentialIdBase64Url,
                keyAlias = keyAlias,
                userHandle = userHandle,
                rpId = rpId,
                signCount = 0
            )
        )

        return WebAuthnPayloadBuilder.buildRegisterCredentialPayload(
            credentialIdBase64Url = credentialIdBase64Url,
            attestationObjectBase64Url = attestationBytes.toBase64Url(),
            clientDataBase64Url = clientDataBytes.toBase64Url()
        )
    }

    /**
     * Executes discoverable (resident-key) WebAuthn assertion authentication.
     */
    suspend fun authenticateCredential(
        activityContext: Context,
        challengeResponse: PasskeyChallengeResponse
    ): JsonElement {
        val activity = activityContext.findFragmentActivity()
            ?: throw FidoAuthenticationException(
                "FragmentActivity context required for biometric authentication"
            )

        val challengeRoot = WebAuthnPayloadBuilder.parseChallengeJson(
            challengeResponse.publicKeyJson,
            json
        )
        val serverChallenge = challengeRoot.extractString("challenge")
            ?: throw FidoAuthenticationException("Login challenge missing 'challenge' field")
        val rpId = challengeRoot.extractString("rpId")
            ?: challengeRoot.extractObject("rp")?.extractString("id")
            ?: DEFAULT_RP_ID

        val record = credentialStore.findMatching(challengeRoot.extractArray("allowCredentials"))
            ?: throw FidoAuthenticationException(
                "No matching enrolled biometric passkey found on this device"
            )

        val counter = credentialStore.incrementAndGetCounter(record.credentialId)
        val authDataBytes = CborEncoder.encodeAuthData(
            rpIdHash = sha256(record.rpId.toByteArray(Charsets.UTF_8)),
            flags = CborEncoder.FLAGS_ASSERTION_BIOMETRIC,
            signCount = counter
        )
        val clientDataBytes = WebAuthnPayloadBuilder.buildClientDataJsonBytes(
            type = "webauthn.get",
            challenge = serverChallenge,
            origin = resolveOriginForRp(rpId)
        )

        val authResult = biometricPromptProvider.authenticate(
            activity = activity,
            title = "Sign in with Passkey",
            subtitle = "Confirm your biometrics or screen lock for ${record.rpId}",
            cryptoObject = null
        )

        val signatureBytes = signAssertion(
            record.keyAlias,
            authResult,
            authDataBytes,
            clientDataBytes
        )

        return WebAuthnPayloadBuilder.buildAssertionCredentialPayload(
            credentialIdBase64Url = record.credentialId,
            authDataBase64Url = authDataBytes.toBase64Url(),
            clientDataBase64Url = clientDataBytes.toBase64Url(),
            signatureBase64Url = signatureBytes.toBase64Url(),
            userHandle = record.userHandle
        )
    }

    /**
     * Returns all locally enrolled passkey credentials still backed by hardware keys.
     */
    fun getAllCredentials(): List<EnrolledPasskeyRecord> = credentialStore.getAll()

    /**
     * Checks if at least one passkey credential is enrolled locally.
     */
    fun hasEnrolledCredentials(): Boolean = credentialStore.getAll().isNotEmpty()

    /**
     * Deletes a credential from both metadata storage and the hardware enclave.
     */
    fun deleteCredential(credentialId: String) {
        credentialStore.delete(credentialId)
    }

    /**
     * Clears all local passkey credentials and deletes their hardware enclave keys.
     */
    fun clearAllCredentials() {
        credentialStore.clearAll()
    }

    private fun generateEnclaveKeyPair(keyAlias: String): ECPublicKey {
        return try {
            keyStoreProvider.generateEcP256KeyPair(keyAlias, requireUserAuth = true)
        } catch (e: Exception) {
            throw FidoAuthenticationException("Failed to generate enclave passkey: ${e.message}", e)
        }
    }

    private fun signAssertion(
        keyAlias: String,
        authResult: BiometricPrompt.AuthenticationResult,
        authDataBytes: ByteArray,
        clientDataBytes: ByteArray
    ): ByteArray {
        val privateKey = keyStoreProvider.getPrivateKey(keyAlias)
            ?: throw FidoAuthenticationException(
                "Hardware private key not found for alias: $keyAlias"
            )

        val signature = authResult.cryptoObject?.signature
            ?: Signature.getInstance("SHA256withECDSA").apply { initSign(privateKey) }

        signature.update(authDataBytes)
        signature.update(sha256(clientDataBytes))
        return signature.sign()
    }

    private fun sha256(input: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(input)

    companion object {
        private const val PREFS_NAME = "kosh_internal_fido_authenticator"
        private const val DEFAULT_RP_ID = "localhost"
        private const val CREDENTIAL_ID_BYTES = 32

        /**
         * Deterministic Base64URL SHA-256 origin corresponding to `app-gallery/kosh-dev.keystore`.
         */
        const val DEFAULT_DEBUG_ORIGIN =
            "android:apk-key-hash:5fk6LeO7obxJGWMbbGWcJS-r_NVIdHobtRS5NFjfvlg"

        /**
         * Encodes a [ByteArray] into an unpadded URL-safe Base64 string per RFC 4648 Section 5.
         */
        fun ByteArray.toBase64Url(): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(this)

        /**
         * Decodes an unpadded or padded URL-safe Base64 string into a [ByteArray].
         */
        fun String.fromBase64Url(): ByteArray =
            Base64.getUrlDecoder().decode(this.trim())

        /**
         * Converts a Base64URL string to a lowercase hexadecimal string.
         */
        fun base64UrlToHex(base64Url: String): String? = try {
            base64Url.fromBase64Url().joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            null
        }

        /**
         * Converts a hexadecimal string into an unpadded Base64URL string.
         */
        fun hexToBase64Url(hex: String): String? = try {
            val clean = hex.trim()
            if (clean.length % 2 != 0) {
                null
            } else {
                val bytes = ByteArray(clean.length / 2)
                for (i in clean.indices step 2) {
                    val high = Character.digit(clean[i], 16)
                    val low = Character.digit(clean[i + 1], 16)
                    if (high == -1 || low == -1) return null
                    bytes[i / 2] = ((high shl 4) or low).toByte()
                }
                bytes.toBase64Url()
            }
        } catch (_: Exception) {
            null
        }

        private fun Context.findFragmentActivity(): FragmentActivity? {
            var ctx: Context? = this
            while (ctx is ContextWrapper) {
                if (ctx is FragmentActivity) return ctx
                ctx = ctx.baseContext
            }
            return null
        }
    }
}
