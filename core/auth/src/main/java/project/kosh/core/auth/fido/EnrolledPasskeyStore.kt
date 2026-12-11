package project.kosh.core.auth.fido

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import project.kosh.core.auth.fido.InternalFidoAuthenticator.Companion.base64UrlToHex
import project.kosh.core.auth.fido.InternalFidoAuthenticator.Companion.hexToBase64Url

/**
 * Persisted local metadata for a resident FIDO2 / WebAuthn passkey enrolled on this device.
 *
 * @property credentialId Unpadded Base64URL-encoded credential identifier.
 * @property keyAlias Deterministic alias identifying the key in [KeyStoreProvider].
 * @property userHandle Unpadded Base64URL-encoded Relying Party user handle (UUID bytes).
 * @property rpId Relying Party identifier domain (e.g. "kosh-server.local" or "localhost").
 * @property signCount Monotonically incrementing signature counter for clone detection.
 * @property createdAt Epoch timestamp in milliseconds when the passkey was enrolled.
 */
@Serializable
data class EnrolledPasskeyRecord(
    val credentialId: String,
    val keyAlias: String,
    val userHandle: String,
    val rpId: String,
    val signCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * Stores and queries [EnrolledPasskeyRecord] entries backed by private [SharedPreferences]
 * and validated against [KeyStoreProvider] so orphaned records are pruned automatically.
 */
internal class EnrolledPasskeyStore(
    private val prefs: SharedPreferences,
    private val keyStoreProvider: KeyStoreProvider,
    private val json: Json
) {
    /**
     * Returns all locally enrolled credentials that still have backing enclave keys.
     */
    fun getAll(): List<EnrolledPasskeyRecord> {
        val storedJson = prefs.getString(KEY_RECORDS, null) ?: return emptyList()
        val records = try {
            json.decodeFromString<List<EnrolledPasskeyRecord>>(storedJson)
        } catch (_: Exception) {
            return emptyList()
        }
        val validRecords = records.filter { keyStoreProvider.containsAlias(it.keyAlias) }
        if (validRecords.size != records.size) {
            writeRecords(validRecords)
        }
        return validRecords
    }

    /**
     * Saves [record] as the single active local passkey, deleting any older enclave keys.
     *
     * Enforces single-account resident passkey semantics on the device.
     */
    fun saveSingleCredential(record: EnrolledPasskeyRecord) {
        val current = getAll()
        for (existing in current) {
            if (existing.keyAlias != record.keyAlias) {
                try {
                    keyStoreProvider.deleteKey(existing.keyAlias)
                } catch (_: Exception) {
                    // Best-effort cleanup of replaced credential alias.
                }
            }
        }
        writeRecords(listOf(record))
    }

    /**
     * Finds the best matching credential for [allowCredentials], falling back to the most
     * recently enrolled resident passkey for discoverable flows.
     */
    fun findMatching(allowCredentials: JsonArray?): EnrolledPasskeyRecord? {
        val all = getAll()
        if (all.isEmpty()) return null

        if (!allowCredentials.isNullOrEmpty()) {
            val allowedIds = allowCredentials.mapNotNull { element ->
                (element as? JsonObject)?.extractStringField("id")?.trim()
            }.toSet()

            val matched = all.firstOrNull { record ->
                record.credentialId in allowedIds || allowedIds.any { allowed ->
                    matchesCredentialId(record.credentialId, allowed)
                }
            }
            if (matched != null) return matched
        }

        return all.maxByOrNull { it.createdAt } ?: all.firstOrNull()
    }

    /**
     * Monotonically increments the stored `signCount` for [credentialId] and returns it.
     */
    fun incrementAndGetCounter(credentialId: String): Int {
        val current = getAll()
        val record = current.firstOrNull { it.credentialId == credentialId } ?: return 1
        val newCount = record.signCount + 1
        val updated = current.map { entry ->
            if (entry.credentialId == credentialId) entry.copy(signCount = newCount) else entry
        }
        writeRecords(updated)
        return newCount
    }

    /**
     * Removes the matching credential from both [KeyStoreProvider] and persisted metadata.
     */
    fun delete(credentialId: String) {
        val cleanId = credentialId.trim()
        val current = getAll()
        val target = current.firstOrNull { record ->
            matchesCredentialId(record.credentialId, cleanId)
        }
            ?: return

        keyStoreProvider.deleteKey(target.keyAlias)
        writeRecords(current.filter { it.credentialId != target.credentialId })
    }

    /**
     * Clears all locally tracked passkey records and deletes their enclave keys.
     */
    fun clearAll() {
        for (record in getAll()) {
            keyStoreProvider.deleteKey(record.keyAlias)
        }
        prefs.edit { remove(KEY_RECORDS) }
    }

    private fun writeRecords(records: List<EnrolledPasskeyRecord>) {
        prefs.edit { putString(KEY_RECORDS, json.encodeToString(records)) }
    }

    private fun matchesCredentialId(storedBase64Url: String, candidate: String): Boolean {
        return storedBase64Url == candidate ||
            base64UrlToHex(storedBase64Url).equals(candidate, ignoreCase = true) ||
            hexToBase64Url(candidate) == storedBase64Url
    }

    private fun JsonObject.extractStringField(key: String): String? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        return if (primitive.isString) primitive.content else primitive.toString()
    }

    private companion object {
        const val KEY_RECORDS = "records"
    }
}
