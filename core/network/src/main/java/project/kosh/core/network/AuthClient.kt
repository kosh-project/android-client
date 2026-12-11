package project.kosh.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import project.kosh.core.model.AuthResponse
import project.kosh.core.model.ChallengeResponse
import project.kosh.core.model.LoginRequest
import project.kosh.core.model.NetworkResult
import project.kosh.core.model.RegisterRequest
import project.kosh.core.model.VaultRecoveryRequest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Low-level HTTP client for authentication, registration, PoW challenges, and recovery.
 *
 * Uses [PublicOkHttpClient] so `/api/auth` routes never carry stale bearer tokens that
 * would interfere with the server's ingress rate governors.
 */
@Singleton
class AuthClient @Inject constructor(
    @PublicOkHttpClient private val client: OkHttpClient,
    private val serverConfigStore: ServerConfigurationStore
) {
    private val json = HttpCallExecutor.defaultJson

    private fun apiBaseUrl(): String = "${serverConfigStore.getBaseUrl()}/api"

    /**
     * Fetches a stateless Proof-of-Work challenge (`GET /api/auth/challenge?action={action}`).
     *
     * Challenges carry a strict 15-second TTL on the backend.
     */
    suspend fun fetchChallenge(action: String): NetworkResult<ChallengeResponse> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("${apiBaseUrl()}/auth/challenge?action=$action")
                .get()
                .build()

            HttpCallExecutor.executeJson(client, request, ChallengeResponse.serializer(), json)
        }

    /**
     * Registers a new account (`POST /api/auth/register`) with a solved 168-byte `X-Hashcash`
     * header and Argon2id verifier + wrapped vault key envelope.
     */
    suspend fun register(
        requestDto: RegisterRequest,
        hashcashHeader: String
    ): NetworkResult<Unit> = withContext(Dispatchers.IO) {
        val jsonBody = json.encodeToString(RegisterRequest.serializer(), requestDto)
        val request = Request.Builder()
            .url("${apiBaseUrl()}/auth/register")
            .addHeader("X-Hashcash", hashcashHeader)
            .post(jsonBody.toRequestBody(HttpCallExecutor.JSON_MEDIA_TYPE))
            .build()

        HttpCallExecutor.executeUnit(client, request)
    }

    /**
     * Authenticates an existing account (`POST /api/auth/login`) with a solved 165-byte
     * `X-Hashcash` header and returns the 118-byte bearer token + wrapped vault key.
     */
    suspend fun login(
        requestDto: LoginRequest,
        hashcashHeader: String
    ): NetworkResult<AuthResponse> = withContext(Dispatchers.IO) {
        val jsonBody = json.encodeToString(LoginRequest.serializer(), requestDto)
        val request = Request.Builder()
            .url("${apiBaseUrl()}/auth/login")
            .addHeader("X-Hashcash", hashcashHeader)
            .post(jsonBody.toRequestBody(HttpCallExecutor.JSON_MEDIA_TYPE))
            .build()

        HttpCallExecutor.executeJson(client, request, AuthResponse.serializer(), json)
    }

    /**
     * Rotates user credentials and re-wrapped vault key (`PUT /api/v1/auth/recovery`).
     */
    suspend fun recoverCredentials(
        requestDto: VaultRecoveryRequest,
        bearerToken: String
    ): NetworkResult<Unit> = withContext(Dispatchers.IO) {
        val jsonBody = json.encodeToString(VaultRecoveryRequest.serializer(), requestDto)
        val request = Request.Builder()
            .url("${apiBaseUrl()}/v1/auth/recovery")
            .addHeader("Authorization", "Bearer $bearerToken")
            .put(jsonBody.toRequestBody(HttpCallExecutor.JSON_MEDIA_TYPE))
            .build()

        HttpCallExecutor.executeUnit(client, request)
    }
}
