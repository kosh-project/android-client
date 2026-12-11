package project.kosh.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import project.kosh.core.model.LinkTicketResponse
import project.kosh.core.model.MailboxAllocationResponse
import project.kosh.core.model.MailboxFulfillRequest
import project.kosh.core.model.MailboxJoinRequest
import project.kosh.core.model.MailboxJoinResponse
import project.kosh.core.model.MailboxOpenRequest
import project.kosh.core.model.MailboxOpenResponse
import project.kosh.core.model.MailboxPickupResponse
import project.kosh.core.model.MailboxPollState
import project.kosh.core.model.MailboxStatusResponse
import project.kosh.core.model.NetworkResult
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Network client for the ephemeral ECDH device-to-device pairing mailbox subsystem.
 *
 * Spans two route families on the Axum backend:
 * 1. **Unauthenticated (`/api/auth/mailbox/...`)** via [publicClient]:
 *    - `POST /open` (Flow A)
 *    - `POST /{id}/join` (Flow B)
 *    - `GET /{id}/pickup` (Flow A & B, burn-after-reading)
 * 2. **Authenticated (`/api/v1/devices/...`)** via [authClient]:
 *    - `POST /mailbox` (Flow B host allocation)
 *    - `GET /mailbox/{id}/status` (Flow A & B peer readiness polling)
 *    - `POST /mailbox/{id}/fulfill` (E2EE payload deposit)
 *    - `POST /link-ticket` (single-use passkey registration ticket minting)
 */
@Singleton
class MailboxClient @Inject constructor(
    @PublicOkHttpClient private val publicClient: OkHttpClient,
    @AuthOkHttpClient private val authClient: OkHttpClient,
    private val serverConfigStore: ServerConfigurationStore
) {
    private val json = HttpCallExecutor.defaultJson

    private fun authMailboxUrl(): String = "${serverConfigStore.getBaseUrl()}/api/auth/mailbox"
    private fun devicesUrl(): String = "${serverConfigStore.getBaseUrl()}/api/v1/devices"

    /**
     * Opens an unauthenticated ephemeral mailbox (Flow A: receiver displays QR code).
     */
    suspend fun openMailbox(
        pubTempHex: String,
        hashcashHeader: String
    ): NetworkResult<MailboxOpenResponse> = withContext(Dispatchers.IO) {
        val bodyJson = json.encodeToString(
            MailboxOpenRequest.serializer(),
            MailboxOpenRequest(pubTemp = pubTempHex)
        )
        val request = Request.Builder()
            .url("${authMailboxUrl()}/open")
            .header("X-Hashcash", hashcashHeader)
            .post(bodyJson.toRequestBody(HttpCallExecutor.JSON_MEDIA_TYPE))
            .build()

        HttpCallExecutor.executeJson(publicClient, request, MailboxOpenResponse.serializer(), json)
    }

    /**
     * Joins an existing offered mailbox (Flow B: receiver scans sender QR code).
     */
    suspend fun joinMailbox(
        mailboxId: String,
        pubTempHex: String,
        hashcashHeader: String
    ): NetworkResult<MailboxJoinResponse> = withContext(Dispatchers.IO) {
        val bodyJson = json.encodeToString(
            MailboxJoinRequest.serializer(),
            MailboxJoinRequest(pubTemp = pubTempHex)
        )
        val request = Request.Builder()
            .url("${authMailboxUrl()}/$mailboxId/join")
            .header("X-Hashcash", hashcashHeader)
            .post(bodyJson.toRequestBody(HttpCallExecutor.JSON_MEDIA_TYPE))
            .build()

        HttpCallExecutor.executeJson(publicClient, request, MailboxJoinResponse.serializer(), json)
    }

    /**
     * Polls status or retrieves the deposited payload from an ephemeral mailbox.
     *
     * Single-use burn-after-reading: once fulfilled, the server immediately evicts the
     * mailbox from RAM.
     */
    suspend fun pickupMailbox(
        mailboxId: String,
        pollingToken: String
    ): NetworkResult<MailboxPickupResponse> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${authMailboxUrl()}/$mailboxId/pickup")
            .header("Authorization", "Bearer $pollingToken")
            .get()
            .build()

        HttpCallExecutor.executeJson(
            publicClient,
            request,
            MailboxPickupResponse.serializer(),
            json
        )
    }

    /**
     * Polls [pickupMailbox] until fulfilled, permanently failed, or [timeoutMillis] elapses.
     *
     * Defaults to a 1,500ms interval to stay comfortably beneath the server's 2 req/s
     * unauthenticated `/api/auth` IP rate governor.
     */
    fun pollPickup(
        mailboxId: String,
        pollingToken: String,
        timeoutMillis: Long = 300_000L,
        pollIntervalMillis: Long = 1_500L
    ): Flow<MailboxPollState> = flow {
        val startTimeMs = System.currentTimeMillis()
        var consecutiveTransientErrors = 0

        while (true) {
            if (System.currentTimeMillis() - startTimeMs >= timeoutMillis) {
                emit(
                    MailboxPollState.Failed(
                        "Mailbox pairing timed out after ${timeoutMillis / 1000}s"
                    )
                )
                return@flow
            }

            var nextDelayMillis = pollIntervalMillis
            when (val result = pickupMailbox(mailboxId, pollingToken)) {
                is NetworkResult.Success -> {
                    consecutiveTransientErrors = 0
                    val response = result.data
                    when {
                        response.isFulfilled -> {
                            emit(MailboxPollState.Fulfilled(response.payload.orEmpty()))
                            return@flow
                        }
                        response.isPending -> emit(MailboxPollState.Pending)
                        else -> {
                            emit(
                                MailboxPollState.Failed(
                                    "Unexpected mailbox status: ${response.status}"
                                )
                            )
                            return@flow
                        }
                    }
                }
                is NetworkResult.Http.NotFound -> {
                    emit(
                        MailboxPollState.Failed(
                            "Mailbox not found, expired, or already consumed (404)"
                        )
                    )
                    return@flow
                }
                is NetworkResult.Http.Unauthorized -> {
                    emit(MailboxPollState.Failed("Invalid or expired polling token (401)"))
                    return@flow
                }
                is NetworkResult.Http.RateLimited -> {
                    val retrySeconds = result.retryAfterSeconds?.toLong() ?: 3L
                    nextDelayMillis = maxOf(pollIntervalMillis, retrySeconds * 1000L)
                }
                is NetworkResult.Failure -> {
                    consecutiveTransientErrors++
                    if (consecutiveTransientErrors >= MAX_CONSECUTIVE_POLL_ERRORS) {
                        emit(MailboxPollState.Failed("Mailbox pickup error: ${result.userMessage}"))
                        return@flow
                    }
                }
            }

            delay(nextDelayMillis)
        }
    }

    /**
     * Allocates a fresh ephemeral mailbox in Waiting state (Flow B: sender displays QR code).
     */
    suspend fun allocateMailbox(
        token: String? = null
    ): NetworkResult<MailboxAllocationResponse> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${devicesUrl()}/mailbox")
            .withOptionalBearer(token)
            .post("{}".toRequestBody(HttpCallExecutor.JSON_MEDIA_TYPE))
            .build()

        HttpCallExecutor.executeJson(
            authClient,
            request,
            MailboxAllocationResponse.serializer(),
            json
        )
    }

    /**
     * Checks the readiness status and peer ephemeral public key for an offered mailbox.
     */
    suspend fun checkStatus(
        mailboxId: String,
        token: String? = null
    ): NetworkResult<MailboxStatusResponse> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${devicesUrl()}/mailbox/$mailboxId/status")
            .withOptionalBearer(token)
            .get()
            .build()

        HttpCallExecutor.executeJson(
            authClient,
            request,
            MailboxStatusResponse.serializer(),
            json
        )
    }

    /**
     * Deposits the sender's E2EE pairing envelope into an allocated mailbox.
     */
    suspend fun fulfillMailbox(
        mailboxId: String,
        payloadHex: String,
        token: String? = null
    ): NetworkResult<Unit> = withContext(Dispatchers.IO) {
        val bodyJson = json.encodeToString(
            MailboxFulfillRequest.serializer(),
            MailboxFulfillRequest(payload = payloadHex)
        )
        val request = Request.Builder()
            .url("${devicesUrl()}/mailbox/$mailboxId/fulfill")
            .withOptionalBearer(token)
            .post(bodyJson.toRequestBody(HttpCallExecutor.JSON_MEDIA_TYPE))
            .build()

        HttpCallExecutor.executeUnit(authClient, request)
    }

    /**
     * Mints a short-lived single-use registration ticket for passwordless passkey enrollment.
     */
    suspend fun mintLinkTicket(
        token: String? = null
    ): NetworkResult<LinkTicketResponse> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${devicesUrl()}/link-ticket")
            .withOptionalBearer(token)
            .post("{}".toRequestBody(HttpCallExecutor.JSON_MEDIA_TYPE))
            .build()

        HttpCallExecutor.executeJson(
            authClient,
            request,
            LinkTicketResponse.serializer(),
            json
        )
    }

    private companion object {
        private const val MAX_CONSECUTIVE_POLL_ERRORS = 5
    }
}
