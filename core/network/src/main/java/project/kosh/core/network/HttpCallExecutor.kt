package project.kosh.core.network

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import project.kosh.core.model.NetworkResult

/**
 * Shared OkHttp synchronous call execution helper for `:core:network` clients.
 *
 * Centralizes response reading, HTTP error translation, JSON deserialization, and
 * structured coroutine cancellation safety so individual API clients stay focused on
 * endpoint URLs and domain semantics.
 *
 * ### Structured Concurrency Guarantee
 * Always rethrows [CancellationException] rather than wrapping it inside
 * [NetworkResult.Unknown], ensuring cancelled coroutines tear down promptly.
 */
internal object HttpCallExecutor {

    val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    val OCTET_STREAM_MEDIA_TYPE = "application/octet-stream".toMediaType()

    val defaultJson: Json = Json { ignoreUnknownKeys = true }

    inline fun <T> execute(
        client: OkHttpClient,
        request: Request,
        onSuccess: (Response) -> NetworkResult<T>
    ): NetworkResult<T> = try {
        client.newCall(request).execute().use { response ->
            if (response.isSuccessful) {
                onSuccess(response)
            } else {
                NetworkResult.fromHttp(response.code, response.body.string())
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        NetworkResult.fromThrowable(error)
    }

    fun <T> executeJson(
        client: OkHttpClient,
        request: Request,
        serializer: KSerializer<T>,
        json: Json = defaultJson
    ): NetworkResult<T> = execute(client, request) { response ->
        val body = response.body.string()
        NetworkResult.Success(json.decodeFromString(serializer, body))
    }

    fun executeUnit(
        client: OkHttpClient,
        request: Request
    ): NetworkResult<Unit> = execute(client, request) {
        NetworkResult.Success(Unit)
    }
}

internal fun Request.Builder.withOptionalBearer(token: String?): Request.Builder = apply {
    if (!token.isNullOrBlank()) {
        header("Authorization", "Bearer $token")
    }
}
