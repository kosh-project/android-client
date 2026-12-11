package project.kosh.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import project.kosh.core.model.AuthResponse
import project.kosh.core.model.NetworkResult
import project.kosh.core.model.PasskeyChallengeResponse
import project.kosh.core.model.PasskeyLoginFinishRequest
import project.kosh.core.model.PasskeyMetadataRow
import project.kosh.core.model.PasskeyRegisterFinishRequest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Low-level HTTP client for FIDO2 / WebAuthn passkey ceremonies and credential management.
 *
 * - Unauthenticated discoverable sign-in & ticket-backed registration use [publicClient].
 * - Authenticated credential listing, enrollment, and revocation use [authClient].
 */
@Singleton
class PasskeyClient @Inject constructor(
    @PublicOkHttpClient private val publicClient: OkHttpClient,
    @AuthOkHttpClient private val authClient: OkHttpClient,
    private val serverConfigStore: ServerConfigurationStore
) {
    private val json = HttpCallExecutor.defaultJson

    private fun apiBaseUrl(): String = "${serverConfigStore.getBaseUrl()}/api"
    private fun apiV1BaseUrl(): String = "${serverConfigStore.getBaseUrl()}/api/v1"

    /** Initiates discoverable passkey login (`POST /api/auth/passkey/login/start`). */
    suspend fun startLogin(): NetworkResult<PasskeyChallengeResponse> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("${apiBaseUrl()}/auth/passkey/login/start")
                .post("{}".toRequestBody(HttpCallExecutor.JSON_MEDIA_TYPE))
                .build()

            HttpCallExecutor.executeJson(
                publicClient,
                request,
                PasskeyChallengeResponse.serializer(),
                json
            )
        }

    /** Completes discoverable passkey login (`POST /api/auth/passkey/login/finish`). */
    suspend fun finishLogin(
        request: PasskeyLoginFinishRequest
    ): NetworkResult<AuthResponse> = withContext(Dispatchers.IO) {
        val jsonBody = json.encodeToString(PasskeyLoginFinishRequest.serializer(), request)
        val httpRequest = Request.Builder()
            .url("${apiBaseUrl()}/auth/passkey/login/finish")
            .post(jsonBody.toRequestBody(HttpCallExecutor.JSON_MEDIA_TYPE))
            .build()

        HttpCallExecutor.executeJson(publicClient, httpRequest, AuthResponse.serializer(), json)
    }

    /**
     * Initiates authenticated passkey registration (`POST /api/v1/auth/passkey/register/start`).
     */
    suspend fun startRegistration(
        token: String? = null
    ): NetworkResult<PasskeyChallengeResponse> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${apiV1BaseUrl()}/auth/passkey/register/start")
            .withOptionalBearer(token)
            .post("{}".toRequestBody(HttpCallExecutor.JSON_MEDIA_TYPE))
            .build()

        HttpCallExecutor.executeJson(
            authClient,
            request,
            PasskeyChallengeResponse.serializer(),
            json
        )
    }

    /**
     * Completes authenticated passkey registration (`POST /api/v1/auth/passkey/register/finish`).
     */
    suspend fun finishRegistration(
        request: PasskeyRegisterFinishRequest,
        token: String? = null
    ): NetworkResult<Unit> = withContext(Dispatchers.IO) {
        val jsonBody = json.encodeToString(PasskeyRegisterFinishRequest.serializer(), request)
        val httpRequest = Request.Builder()
            .url("${apiV1BaseUrl()}/auth/passkey/register/finish")
            .withOptionalBearer(token)
            .post(jsonBody.toRequestBody(HttpCallExecutor.JSON_MEDIA_TYPE))
            .build()

        HttpCallExecutor.executeUnit(authClient, httpRequest)
    }

    /** Initiates passkey registration using a single-use pairing [ticket]. */
    suspend fun startRegistrationWithTicket(
        ticket: String
    ): NetworkResult<PasskeyChallengeResponse> = withContext(Dispatchers.IO) {
        val cleanTicket = ticket.trim()
        val request = Request.Builder()
            .url("${apiBaseUrl()}/auth/passkey/register/start")
            .header("Authorization", "Bearer $cleanTicket")
            .header("X-Registration-Ticket", cleanTicket)
            .post("{}".toRequestBody(HttpCallExecutor.JSON_MEDIA_TYPE))
            .build()

        HttpCallExecutor.executeJson(
            publicClient,
            request,
            PasskeyChallengeResponse.serializer(),
            json
        )
    }

    /** Completes passkey registration using a single-use pairing [ticket]. */
    suspend fun finishRegistrationWithTicket(
        request: PasskeyRegisterFinishRequest,
        ticket: String
    ): NetworkResult<Unit> = withContext(Dispatchers.IO) {
        val cleanTicket = ticket.trim()
        val jsonBody = json.encodeToString(PasskeyRegisterFinishRequest.serializer(), request)
        val httpRequest = Request.Builder()
            .url("${apiBaseUrl()}/auth/passkey/register/finish")
            .header("Authorization", "Bearer $cleanTicket")
            .header("X-Registration-Ticket", cleanTicket)
            .post(jsonBody.toRequestBody(HttpCallExecutor.JSON_MEDIA_TYPE))
            .build()

        HttpCallExecutor.executeUnit(publicClient, httpRequest)
    }

    /** Lists all enrolled passkeys for the caller (`GET /api/v1/auth/passkey`). */
    suspend fun listPasskeys(
        token: String? = null
    ): NetworkResult<List<PasskeyMetadataRow>> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${apiV1BaseUrl()}/auth/passkey")
            .withOptionalBearer(token)
            .get()
            .build()

        HttpCallExecutor.execute(authClient, request) { response ->
            val rows = json.decodeFromString<List<PasskeyMetadataRow>>(response.body.string())
            NetworkResult.Success(rows)
        }
    }

    /** Revokes and deletes a passkey credential (`DELETE /api/v1/auth/passkey/{credentialId}`). */
    suspend fun deletePasskey(
        credentialId: String,
        token: String? = null
    ): NetworkResult<Unit> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${apiV1BaseUrl()}/auth/passkey/$credentialId")
            .withOptionalBearer(token)
            .delete()
            .build()

        HttpCallExecutor.executeUnit(authClient, request)
    }
}
