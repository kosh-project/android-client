package project.kosh.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import project.kosh.core.model.DeltaAppendResponse
import project.kosh.core.model.NetworkResult
import project.kosh.core.model.PruneResponse
import project.kosh.core.model.SnapshotRegisterRequest
import project.kosh.core.model.SnapshotResponse
import project.kosh.core.model.SyncFrame
import project.kosh.core.model.SyncNamespace
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Exception thrown when the sync server returns an unsuccessful HTTP status code.
 */
class SyncHttpException(
    val code: Int,
    val serverMessage: String
) : IOException("HTTP $code: $serverMessage")

/**
 * Network client for the Kosh CRDT delta sync ledger and snapshot lifecycle.
 *
 * ### Streaming Wire Framing Invariant
 * The backend committer pre-allocates a 500-byte header on segment disk files. When
 * `GET /api/v1/sync/delta` is invoked with `offset = 0`, the server automatically seeks
 * past the header (`cmp::max(offset, 500)`), so the HTTP response stream begins directly
 * with `[4B BE length][8B BE sequence][payload]` frames.
 */
@Singleton
class SyncClient @Inject constructor(
    @AuthOkHttpClient private val client: OkHttpClient,
    private val serverConfigStore: ServerConfigurationStore
) {
    private val json = HttpCallExecutor.defaultJson

    companion object {
        const val DEFAULT_SEGMENT_FILE = "current.log"
        const val MAX_FRAME_PAYLOAD_SIZE = 16 * 1024 * 1024 // 16 MiB frame ceiling
    }

    private fun syncBaseUrl(): String =
        "${serverConfigStore.getBaseUrl().trimEnd('/')}/api/v1/sync"

    /**
     * Appends an encrypted CRDT delta payload to the active namespace segment.
     */
    suspend fun appendDelta(
        namespace: SyncNamespace,
        payload: ByteArray
    ): NetworkResult<DeltaAppendResponse> = withContext(Dispatchers.IO) {
        val url = "${syncBaseUrl()}/delta".toHttpUrl().newBuilder()
            .addQueryParameter("namespace", namespace.value)
            .build()

        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(HttpCallExecutor.OCTET_STREAM_MEDIA_TYPE))
            .build()

        HttpCallExecutor.executeJson(client, request, DeltaAppendResponse.serializer(), json)
    }

    /**
     * Streams Big-Endian framed binary delta records from a namespace segment file.
     *
     * Cancels the underlying OkHttp call immediately when the collecting coroutine cancels.
     */
    fun streamDeltas(
        namespace: SyncNamespace,
        fileName: String = DEFAULT_SEGMENT_FILE,
        offset: Long = 0L
    ): Flow<SyncFrame> = flow {
        validateSegmentArguments(fileName, offset)

        val url = "${syncBaseUrl()}/delta".toHttpUrl().newBuilder()
            .addQueryParameter("namespace", namespace.value)
            .addQueryParameter("file", fileName)
            .addQueryParameter("offset", offset.toString())
            .build()

        val request = Request.Builder().url(url).get().build()
        val call = client.newCall(request)
        val completionHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }

        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    throw SyncHttpException(response.code, response.body.string())
                }

                val source = response.body.source()
                while (!source.exhausted()) {
                    currentCoroutineContext().ensureActive()
                    val frameLength = source.readInt()
                    if (frameLength < 0 || frameLength > MAX_FRAME_PAYLOAD_SIZE) {
                        throw IllegalStateException(
                            "Invalid frame length: $frameLength " +
                                "(exceeds bounds [0, $MAX_FRAME_PAYLOAD_SIZE])"
                        )
                    }
                    val sequenceId = source.readLong()
                    val payload = source.readByteArray(frameLength.toLong())
                    emit(
                        SyncFrame(
                            length = frameLength,
                            sequenceId = sequenceId,
                            payload = payload
                        )
                    )
                }
            }
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            throw error
        } finally {
            completionHandle?.dispose()
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Fetches the latest snapshot metadata for [namespace], or `null` if none exists.
     */
    suspend fun getLatestSnapshot(
        namespace: SyncNamespace
    ): NetworkResult<SnapshotResponse?> = withContext(Dispatchers.IO) {
        val url = "${syncBaseUrl()}/snapshot".toHttpUrl().newBuilder()
            .addQueryParameter("namespace", namespace.value)
            .build()

        val request = Request.Builder().url(url).get().build()
        HttpCallExecutor.execute(client, request) { response ->
            val trimmed = response.body.string().trim()
            if (trimmed.isEmpty() || trimmed == "null") {
                NetworkResult.Success(null)
            } else {
                NetworkResult.Success(json.decodeFromString<SnapshotResponse>(trimmed))
            }
        }
    }

    /**
     * Registers a new snapshot metadata record with the server committer.
     */
    suspend fun registerSnapshot(
        namespace: SyncNamespace,
        snapshotSeq: Long,
        blobHash: String
    ): NetworkResult<Long> = withContext(Dispatchers.IO) {
        val requestPayload = SnapshotRegisterRequest(
            namespace = namespace,
            snapshotSeq = snapshotSeq,
            blobHash = blobHash
        )
        val jsonBody = json.encodeToString(SnapshotRegisterRequest.serializer(), requestPayload)
        val request = Request.Builder()
            .url("${syncBaseUrl()}/snapshot".toHttpUrl())
            .post(jsonBody.toRequestBody(HttpCallExecutor.JSON_MEDIA_TYPE))
            .build()

        HttpCallExecutor.execute(client, request) { response ->
            NetworkResult.Success(parseSnapshotId(response.body.string().trim()))
        }
    }

    /**
     * Triggers pruning of sealed ledger segments strictly below the lowest active watermark.
     */
    suspend fun pruneLedger(
        namespace: SyncNamespace
    ): NetworkResult<PruneResponse> = withContext(Dispatchers.IO) {
        val url = "${syncBaseUrl()}/prune".toHttpUrl().newBuilder()
            .addQueryParameter("namespace", namespace.value)
            .build()

        val request = Request.Builder().url(url).delete().build()
        HttpCallExecutor.executeJson(client, request, PruneResponse.serializer(), json)
    }

    private fun parseSnapshotId(trimmedBody: String): Long {
        trimmedBody.toLongOrNull()?.let { return it }
        val element = json.parseToJsonElement(trimmedBody)
        if (element !is JsonObject) {
            throw IllegalArgumentException("Unexpected snapshot response: $trimmedBody")
        }
        return element["id"]?.jsonPrimitive?.longOrNull
            ?: element["snapshot_id"]?.jsonPrimitive?.longOrNull
            ?: throw IllegalArgumentException("Could not extract snapshot ID from: $trimmedBody")
    }

    private fun validateSegmentArguments(fileName: String, offset: Long) {
        require(fileName.isNotBlank()) { "Segment file name cannot be blank" }
        require(!fileName.contains("..") && !fileName.contains('/') && !fileName.contains('\\')) {
            "Segment file name cannot contain path traversal characters"
        }
        require(fileName.length > 4 && fileName.endsWith(".log", ignoreCase = true)) {
            "Segment file name must end with .log extension and have a valid base name: $fileName"
        }
        require(fileName.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }) {
            "Segment file name contains invalid characters: $fileName"
        }
        require(offset >= 0L) {
            "Stream offset cannot be negative: $offset"
        }
    }
}
