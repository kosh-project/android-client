package project.kosh.core.auth.fido

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import project.kosh.core.auth.fido.InternalFidoAuthenticator.Companion.DEFAULT_DEBUG_ORIGIN
import project.kosh.core.auth.fido.InternalFidoAuthenticator.Companion.toBase64Url
import java.security.MessageDigest

/**
 * Pure WebAuthn JSON/origin builder and challenge parser for [InternalFidoAuthenticator].
 */
internal object WebAuthnPayloadBuilder {

    fun parseChallengeJson(rawJson: String, json: Json): JsonObject {
        val element = try {
            json.parseToJsonElement(rawJson)
        } catch (e: Exception) {
            throw FidoAuthenticationException("Failed to parse challenge JSON: ${e.message}", e)
        }

        if (element !is JsonObject) {
            throw FidoAuthenticationException("Expected JsonObject for challenge parameters")
        }
        val publicKey = element["publicKey"]
        return if (publicKey is JsonObject) publicKey else element
    }

    fun buildClientDataJsonBytes(
        type: String,
        challenge: String,
        origin: String
    ): ByteArray {
        return buildJsonObject {
            put("type", type)
            put("challenge", challenge)
            put("origin", origin)
            put("crossOrigin", false)
        }.toString().toByteArray(Charsets.UTF_8)
    }

    fun buildRegisterCredentialPayload(
        credentialIdBase64Url: String,
        attestationObjectBase64Url: String,
        clientDataBase64Url: String
    ): JsonObject = buildJsonObject {
        put("id", credentialIdBase64Url)
        put("rawId", credentialIdBase64Url)
        put("type", "public-key")
        put(
            "response",
            buildJsonObject {
                put("attestationObject", attestationObjectBase64Url)
                put("clientDataJSON", clientDataBase64Url)
            }
        )
    }

    fun buildAssertionCredentialPayload(
        credentialIdBase64Url: String,
        authDataBase64Url: String,
        clientDataBase64Url: String,
        signatureBase64Url: String,
        userHandle: String
    ): JsonObject = buildJsonObject {
        put("id", credentialIdBase64Url)
        put("rawId", credentialIdBase64Url)
        put("type", "public-key")
        put(
            "response",
            buildJsonObject {
                put("authenticatorData", authDataBase64Url)
                put("clientDataJSON", clientDataBase64Url)
                put("signature", signatureBase64Url)
                put("userHandle", userHandle)
            }
        )
    }

    /**
     * Aligns WebAuthn `clientDataJSON.origin` with the server's Relying Party origin for local
     * LAN / `.local` deployments to avoid `WebauthnError::InvalidRPOrigin`.
     */
    fun resolveOriginForRp(rpId: String, appApkKeyHashOrigin: String): String {
        val lower = rpId.lowercase()
        val isLocalOrLan = lower == "localhost" ||
            lower == "127.0.0.1" ||
            lower.endsWith(".local") ||
            lower.contains("kosh") ||
            lower.startsWith("192.168.") ||
            lower.startsWith("10.") ||
            lower.startsWith("172.")
        return if (isLocalOrLan) "http://localhost:23342" else appApkKeyHashOrigin
    }

    fun resolveApkKeyHashOrigin(context: Context): String {
        try {
            val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.GET_SIGNING_CERTIFICATES
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.GET_SIGNATURES
                )
            }

            val signers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val signingInfo = packageInfo.signingInfo
                if (signingInfo?.hasMultipleSigners() == true) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo?.signingCertificateHistory
                }
            } else {
                @Suppress("DEPRECATION")
                packageInfo.signatures
            }

            val certBytes = signers?.firstOrNull()?.toByteArray()
            if (certBytes != null) {
                val digest = MessageDigest.getInstance("SHA-256").digest(certBytes)
                return "android:apk-key-hash:${digest.toBase64Url()}"
            }
        } catch (_: Exception) {
            // Fall back to deterministic shared debug keystore origin.
        }
        return DEFAULT_DEBUG_ORIGIN
    }

    fun JsonObject.extractString(key: String): String? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        return if (primitive.isString) primitive.content else primitive.toString()
    }

    fun JsonObject.extractObject(key: String): JsonObject? = this[key] as? JsonObject

    fun JsonObject.extractArray(key: String): JsonArray? = this[key] as? JsonArray
}
