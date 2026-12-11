package project.kosh.core.network

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import project.kosh.core.model.AssetCursor
import project.kosh.core.model.AssetPage
import project.kosh.core.model.AssetTag
import project.kosh.core.model.NetworkResult
import project.kosh.core.model.UploadResponse
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Network client responsible for Content-Addressable Storage (CAS) binary asset transfer.
 *
 * Communicates with the protected `/api/v1` routes on the Kosh Axum server using
 * [AuthOkHttpClient] so every request includes the active bearer token via [AuthInterceptor].
 *
 * Enforces zero-copy chunked streaming for uploads and downloads to respect Android heap
 * limits and the backend's `fallocate(2)` `Content-Length` requirement.
 */
@Singleton
class AssetClient @Inject constructor(
    @AuthOkHttpClient private val client: OkHttpClient,
    private val serverConfigStore: ServerConfigurationStore
) {
    private val json = HttpCallExecutor.defaultJson

    private fun apiV1BaseUrl(): String = "${serverConfigStore.getBaseUrl()}/api/v1"

    /**
     * Streams a binary asset from an Android content [Uri] to `POST /api/v1/upload/{tag.id}`.
     */
    suspend fun uploadAsset(
        contentResolver: ContentResolver,
        uri: Uri,
        tag: AssetTag,
        originalFileName: String
    ): NetworkResult<String> = withContext(Dispatchers.IO) {
        val requestBody = StreamingUriRequestBody(contentResolver, uri)
        executeUpload(tag, originalFileName, requestBody)
    }

    /**
     * Streams and AES-256-GCM encrypts media from [uri] on the fly in 64 KiB chunks.
     *
     * Declares exact ciphertext `Content-Length` (`plaintextSize + 28`) up front and
     * emits byte-level upload progress via [onProgress].
     */
    suspend fun uploadEncryptedUri(
        contentResolver: ContentResolver,
        uri: Uri,
        tag: AssetTag,
        originalFileName: String,
        dek: ByteArray,
        plaintextSize: Long,
        onProgress: ((bytesWritten: Long, totalBytes: Long) -> Unit)? = null
    ): NetworkResult<String> = withContext(Dispatchers.IO) {
        val requestBody = StreamingEncryptedRequestBody.fromUri(
            contentResolver = contentResolver,
            uri = uri,
            dek = dek,
            plaintextSize = plaintextSize,
            onProgress = onProgress
        )
        executeUpload(tag, originalFileName, requestBody)
    }

    /**
     * Uploads in-memory encrypted bytes to `POST /api/v1/upload/{tag.id}`.
     */
    suspend fun uploadBytes(
        bytes: ByteArray,
        tag: AssetTag,
        originalFileName: String,
        onProgress: ((bytesWritten: Long, totalBytes: Long) -> Unit)? = null
    ): NetworkResult<String> = withContext(Dispatchers.IO) {
        val rawBody = bytes.toRequestBody(HttpCallExecutor.OCTET_STREAM_MEDIA_TYPE)
        val requestBody =
            if (onProgress != null) ProgressRequestBody(rawBody, onProgress) else rawBody
        executeUpload(tag, originalFileName, requestBody)
    }

    /**
     * Streams an encrypted [file] directly from disk to `POST /api/v1/upload/{tag.id}`.
     */
    suspend fun uploadFile(
        file: File,
        tag: AssetTag,
        originalFileName: String,
        onProgress: ((bytesWritten: Long, totalBytes: Long) -> Unit)? = null
    ): NetworkResult<String> = withContext(Dispatchers.IO) {
        val rawBody = file.asRequestBody(HttpCallExecutor.OCTET_STREAM_MEDIA_TYPE)
        val requestBody =
            if (onProgress != null) ProgressRequestBody(rawBody, onProgress) else rawBody
        executeUpload(tag, originalFileName, requestBody)
    }

    /**
     * Streams an encrypted CAS asset identified by its 64-hex BLAKE3 [hash] into
     * [destinationFile] using a 64 KiB copy buffer.
     */
    suspend fun downloadAsset(
        hash: String,
        destinationFile: File
    ): NetworkResult<File> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${apiV1BaseUrl()}/assets/$hash")
            .get()
            .build()

        HttpCallExecutor.execute(client, request) { response ->
            response.body.byteStream().use { inputStream ->
                FileOutputStream(destinationFile).use { outputStream ->
                    inputStream.copyTo(outputStream, BUFFER_SIZE_BYTES)
                }
            }
            NetworkResult.Success(destinationFile)
        }
    }

    /**
     * Downloads a compact encrypted CAS blob (e.g. thumbnail or snapshot) into memory.
     */
    suspend fun downloadBlob(hash: String): NetworkResult<ByteArray> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("${apiV1BaseUrl()}/assets/$hash")
                .get()
                .build()

            HttpCallExecutor.execute(client, request) { response ->
                NetworkResult.Success(response.body.bytes())
            }
        }

    /**
     * Lists CAS asset metadata using keyset pagination (`GET /api/v1/assets`).
     */
    suspend fun listAssets(
        tag: AssetTag,
        limit: Int = 50,
        cursor: AssetCursor? = null
    ): NetworkResult<AssetPage> = withContext(Dispatchers.IO) {
        val urlBuilder = "${apiV1BaseUrl()}/assets".toHttpUrl()
            .newBuilder()
            .addQueryParameter("tag", tag.id.toString())
            .addQueryParameter("limit", limit.toString())

        if (cursor != null) {
            urlBuilder
                .addQueryParameter("before_time", cursor.beforeTime.toString())
                .addQueryParameter("before_id", cursor.beforeId)
        }

        val request = Request.Builder()
            .url(urlBuilder.build())
            .get()
            .build()

        HttpCallExecutor.executeJson(client, request, AssetPage.serializer(), json)
    }

    /**
     * Deletes a CAS asset by its 64-hex BLAKE3 [hash] (`DELETE /api/v1/assets/{hash}`).
     */
    suspend fun deleteAsset(hash: String): NetworkResult<Unit> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("${apiV1BaseUrl()}/assets/$hash")
                .delete()
                .build()

            HttpCallExecutor.executeUnit(client, request)
        }

    private fun executeUpload(
        tag: AssetTag,
        originalFileName: String,
        requestBody: RequestBody
    ): NetworkResult<String> {
        val request = Request.Builder()
            .url("${apiV1BaseUrl()}/upload/${tag.id}")
            .addHeader("X-File-Name", originalFileName)
            .post(requestBody)
            .build()

        return HttpCallExecutor.execute(client, request) { response ->
            val bodyText = response.body.string()
            val uploadResponse = json.decodeFromString<UploadResponse>(bodyText)
            val hash = uploadResponse.hash
            if (!uploadResponse.isSuccess || hash == null) {
                NetworkResult.fromHttp(500, bodyText)
            } else {
                NetworkResult.Success(hash)
            }
        }
    }

    private companion object {
        private const val BUFFER_SIZE_BYTES = 64 * 1024
    }
}
