package project.kosh.core.auth

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import project.kosh.core.crypto.MasterVaultKey
import project.kosh.core.network.TokenProvider
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Hardware-backed secure session storage implementing [TokenProvider].
 *
 * Persists the 118-byte bearer token, 32-byte [MasterVaultKey], and ephemeral pairing
 * registration tickets using AES-256-GCM encryption keyed by a non-exportable
 * `AndroidKeyStore` master key.
 */
@Singleton
class SessionManager @Inject constructor(
    @ApplicationContext private val context: Context
) : TokenProvider {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    @Volatile
    private var cachedVaultKey: MasterVaultKey? = null

    init {
        ensureHardwareKeyExists()
    }

    /**
     * Encrypts and persists the 118-byte bearer [token] under hardware-backed AES-256-GCM.
     */
    fun saveToken(token: String) {
        encryptAndStore(KEY_AUTH_IV, KEY_AUTH_TOKEN, token.toByteArray(Charsets.UTF_8))
    }

    /**
     * Decrypts and returns the stored bearer token, or `null` if absent or tampered.
     */
    override fun getToken(): String? =
        readAndDecrypt(KEY_AUTH_IV, KEY_AUTH_TOKEN)?.let { String(it, Charsets.UTF_8) }

    /**
     * Encrypts and persists the 32-byte [vaultKey] in hardware-backed storage.
     */
    fun saveVaultKey(vaultKey: MasterVaultKey) {
        require(!vaultKey.isClosed) { "Cannot save closed MasterVaultKey" }
        cachedVaultKey = MasterVaultKey(vaultKey.keyBytes.clone())
        encryptAndStore(KEY_VAULT_IV, KEY_VAULT_KEY, vaultKey.keyBytes)
        if (getLastActiveAccountId() == null) {
            saveLastActiveAccountId(computeAccountId(vaultKey))
        }
    }

    /**
     * Decrypts and returns the active [MasterVaultKey], or `null` if missing or invalid.
     */
    fun getVaultKey(): MasterVaultKey? {
        val cached = cachedVaultKey
        if (cached != null && !cached.isClosed) return cached

        val keyBytes = readAndDecrypt(KEY_VAULT_IV, KEY_VAULT_KEY) ?: return null
        return try {
            val key = MasterVaultKey(keyBytes)
            if (getLastActiveAccountId() == null) {
                saveLastActiveAccountId(computeAccountId(key))
            }
            cachedVaultKey = key
            key
        } catch (_: Exception) {
            null
        }
    }

    fun saveUsername(username: String) {
        prefs.edit { putString(KEY_ACTIVE_USER, username) }
    }

    fun getUsername(): String? = prefs.getString(KEY_ACTIVE_USER, null)

    /**
     * Encrypts and persists a single-use pairing registration [ticket] in hardware storage.
     */
    fun saveRegistrationTicket(ticket: String) {
        encryptAndStore(KEY_TICKET_IV, KEY_TICKET_ENC, ticket.toByteArray(Charsets.UTF_8))
    }

    /**
     * Decrypts and returns the persisted registration ticket, or `null` if absent.
     */
    fun getRegistrationTicket(): String? =
        readAndDecrypt(KEY_TICKET_IV, KEY_TICKET_ENC)?.let { String(it, Charsets.UTF_8) }

    fun clearRegistrationTicket() {
        prefs.edit {
            remove(KEY_TICKET_IV)
            remove(KEY_TICKET_ENC)
        }
    }

    /**
     * Wipes active session credentials, cached vault keys, and registration tickets.
     *
     * Preserves `last_active_account_id` so subsequent sign-ins can detect account switches
     * and purge stale Room data when switching accounts.
     */
    fun clearToken() {
        cachedVaultKey?.close()
        cachedVaultKey = null
        prefs.edit {
            remove(KEY_AUTH_IV)
            remove(KEY_AUTH_TOKEN)
            remove(KEY_VAULT_IV)
            remove(KEY_VAULT_KEY)
            remove(KEY_ACTIVE_USER)
            remove(KEY_TICKET_IV)
            remove(KEY_TICKET_ENC)
        }
    }

    fun saveLastActiveAccountId(accountId: String) {
        prefs.edit { putString(KEY_LAST_ACTIVE_ACCOUNT_ID, accountId) }
    }

    fun getLastActiveAccountId(): String? = prefs.getString(KEY_LAST_ACTIVE_ACCOUNT_ID, null)

    fun clearLastActiveAccountId() {
        prefs.edit { remove(KEY_LAST_ACTIVE_ACCOUNT_ID) }
    }

    /**
     * Derives a deterministic SHA-256 hex account identifier from [vaultKey].
     */
    fun computeAccountId(vaultKey: MasterVaultKey): String =
        MessageDigest.getInstance("SHA-256")
            .digest(vaultKey.keyBytes)
            .joinToString("") { "%02x".format(it) }

    private fun ensureHardwareKeyExists() {
        if (keyStore.containsAlias(KEY_ALIAS)) return

        val keyGenerator =
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val keySpec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()

        keyGenerator.init(keySpec)
        keyGenerator.generateKey()
    }

    private fun getSecretKey(): SecretKey =
        keyStore.getKey(KEY_ALIAS, null) as SecretKey

    private fun encryptAndStore(ivKey: String, dataKey: String, plaintext: ByteArray) {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getSecretKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)

        prefs.edit {
            putString(ivKey, Base64.encodeToString(iv, Base64.DEFAULT))
            putString(dataKey, Base64.encodeToString(ciphertext, Base64.DEFAULT))
        }
    }

    private fun readAndDecrypt(ivKey: String, dataKey: String): ByteArray? {
        val ivBase64 = prefs.getString(ivKey, null) ?: return null
        val ciphertextBase64 = prefs.getString(dataKey, null) ?: return null

        val iv = Base64.decode(ivBase64, Base64.DEFAULT)
        val ciphertext = Base64.decode(ciphertextBase64, Base64.DEFAULT)

        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getSecretKey(), GCMParameterSpec(128, iv))
        return try {
            cipher.doFinal(ciphertext)
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        private const val PREFS_NAME = "session"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "auth_master_key"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"

        private const val KEY_AUTH_IV = "auth_iv"
        private const val KEY_AUTH_TOKEN = "auth_token_enc"
        private const val KEY_VAULT_IV = "vault_key_iv"
        private const val KEY_VAULT_KEY = "vault_key_enc"
        private const val KEY_ACTIVE_USER = "active_user"
        private const val KEY_TICKET_IV = "registration_ticket_iv"
        private const val KEY_TICKET_ENC = "registration_ticket_enc"
        private const val KEY_LAST_ACTIVE_ACCOUNT_ID = "last_active_account_id"
    }
}
