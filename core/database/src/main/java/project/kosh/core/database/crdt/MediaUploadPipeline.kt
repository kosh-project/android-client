package project.kosh.core.database.crdt

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import project.kosh.core.crypto.AesGcmEnvelope
import project.kosh.core.crypto.LamportClockManager
import project.kosh.core.crypto.MasterVaultKey
import project.kosh.core.crypto.MediaHasher
import project.kosh.core.database.KoshDatabase
import project.kosh.core.database.dao.MediaAssetDao
import project.kosh.core.database.dao.MediaCryptoDao
import project.kosh.core.database.dao.SyncQueueDao
import project.kosh.core.model.AssetTag
import project.kosh.core.model.ExifMetadata
import project.kosh.core.model.NetworkResult
import project.kosh.core.model.UploadStage
import project.kosh.core.network.AssetClient
import java.security.SecureRandom
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Zero-Knowledge pre-upload, client-side deduplication, and streaming encryption pipeline.
 *
 * Pipeline stages:
 * 1. Streaming SHA-256 hash over plaintext for local deduplication.
 * 2. EXIF metadata, geometry, and downscaled WebP thumbnail preparation.
 * 3. Per-file 32-byte DEK generation wrapped with `K_vault` into a 60-byte envelope.
 * 4. Streaming AES-256-GCM encryption and CAS upload (`GALLERY_META` + `GALLERY_ITEM`).
 * 5. Atomic Room persistence of metadata, crypto mapping, and outbound CRDT `AssetCreate`.
 */
@Singleton
class MediaUploadPipeline @Inject constructor(
    private val assetClient: AssetClient,
    mediaAssetDao: MediaAssetDao,
    mediaCryptoDao: MediaCryptoDao,
    syncQueueDao: SyncQueueDao,
    lamportClockManager: LamportClockManager,
    database: KoshDatabase,
    @ApplicationContext private val context: Context? = null
) {
    private val persistence = UploadPersistenceCoordinator(
        assetClient = assetClient,
        mediaAssetDao = mediaAssetDao,
        mediaCryptoDao = mediaCryptoDao,
        syncQueueDao = syncQueueDao,
        lamportClockManager = lamportClockManager,
        database = database
    )

    /** Encrypts and uploads in-memory media [bytes] into the Zero-Knowledge CAS vault. */
    suspend fun uploadFromBytes(
        bytes: ByteArray,
        mediaType: String,
        masterVaultKey: MasterVaultKey,
        originalFileName: String? = null,
        customCapturedAt: Long? = null,
        customExif: ExifMetadata? = null,
        customFileId: String? = null,
        customThumbnailBytes: ByteArray? = null,
        onProgress: ((UploadStage) -> Unit)? = null
    ): UploadResult {
        if (bytes.isEmpty()) {
            return failUpload("Cannot upload empty media bytes", onProgress)
        }

        onProgress?.invoke(UploadStage.Hashing(0.5f))
        val plaintextSha256 = MediaHasher.computeSha256(bytes)
        onProgress?.invoke(UploadStage.Hashing(1.0f))

        persistence.findSyncedDuplicate(plaintextSha256)?.let { existingAsset ->
            onProgress?.invoke(UploadStage.Completed)
            return UploadResult.Success(existingAsset, isDeduplicated = true)
        }

        val fileId = customFileId ?: UUID.randomUUID().toString()
        val metadata = MediaMetadataExtractor.extractFromBytes(bytes, customCapturedAt, customExif)

        onProgress?.invoke(UploadStage.GeneratingThumbnail)
        val thumbnailBytes = MediaThumbnailPreparer.prepareFromBytes(
            bytes = bytes,
            mediaType = mediaType,
            customThumbnailBytes = customThumbnailBytes,
            fileId = fileId,
            context = context
        )

        val assetFileName = originalFileName ?: "$fileId.bin"
        return encryptUploadAndPersist(
            fileId = fileId,
            mediaType = mediaType,
            metadata = metadata,
            plaintextSize = bytes.size.toLong(),
            plaintextSha256 = plaintextSha256,
            thumbnailBytes = thumbnailBytes,
            masterVaultKey = masterVaultKey,
            onProgress = onProgress
        ) { dek, speedTracker ->
            val encryptedAsset = AesGcmEnvelope.encrypt(bytes, dek)
            onProgress?.invoke(UploadStage.Uploading(0f, 0L, encryptedAsset.size.toLong()))
            assetClient.uploadBytes(
                bytes = encryptedAsset,
                tag = AssetTag.GALLERY_ITEM,
                originalFileName = assetFileName,
                onProgress = speedTracker::onBytesTransferred
            )
        }
    }

    /** Streams, encrypts, and uploads media referenced by [uri] using 64 KiB bounded chunks. */
    suspend fun uploadFromUri(
        contentResolver: ContentResolver,
        uri: Uri,
        masterVaultKey: MasterVaultKey,
        mediaType: String? = null,
        originalFileName: String? = null,
        customFileId: String? = null,
        customCapturedAt: Long? = null,
        onProgress: ((UploadStage) -> Unit)? = null
    ): UploadResult {
        val plaintextSize = MediaMetadataExtractor.resolveFileSize(contentResolver, uri)

        onProgress?.invoke(UploadStage.Hashing(0f))
        val (plaintextSha256, actualBytesRead) = hashUriPlaintext(
            contentResolver = contentResolver,
            uri = uri,
            expectedSize = plaintextSize,
            onProgress = onProgress
        ) ?: return failUpload("Could not open input stream from uri: $uri", onProgress)

        if (actualBytesRead == 0L) {
            return failUpload("Cannot upload empty media bytes", onProgress)
        }
        val effectivePlaintextSize = if (plaintextSize > 0L) plaintextSize else actualBytesRead
        onProgress?.invoke(UploadStage.Hashing(1.0f))

        persistence.findSyncedDuplicate(plaintextSha256)?.let { existingAsset ->
            onProgress?.invoke(UploadStage.Completed)
            return UploadResult.Success(existingAsset, isDeduplicated = true)
        }

        val resolvedMediaType = mediaType ?: contentResolver.getType(uri) ?: "image/jpeg"
        val fileId = customFileId ?: UUID.randomUUID().toString()
        val metadata = MediaMetadataExtractor.extractFromUri(
            contentResolver = contentResolver,
            context = context,
            uri = uri,
            mediaType = resolvedMediaType,
            customCapturedAt = customCapturedAt
        )

        onProgress?.invoke(UploadStage.GeneratingThumbnail)
        val thumbnailBytes = MediaThumbnailPreparer.prepareFromUri(
            contentResolver = contentResolver,
            context = context,
            uri = uri,
            mediaType = resolvedMediaType,
            fileId = fileId
        )

        val assetFileName = originalFileName ?: "$fileId.bin"
        val totalExpectedCiphertextBytes =
            effectivePlaintextSize + AesGcmEnvelope.IV_SIZE_BYTES + AesGcmEnvelope.TAG_SIZE_BYTES

        return encryptUploadAndPersist(
            fileId = fileId,
            mediaType = resolvedMediaType,
            metadata = metadata,
            plaintextSize = effectivePlaintextSize,
            plaintextSha256 = plaintextSha256,
            thumbnailBytes = thumbnailBytes,
            masterVaultKey = masterVaultKey,
            onProgress = onProgress
        ) { dek, speedTracker ->
            onProgress?.invoke(UploadStage.Uploading(0f, 0L, totalExpectedCiphertextBytes))
            assetClient.uploadEncryptedUri(
                contentResolver = contentResolver,
                uri = uri,
                tag = AssetTag.GALLERY_ITEM,
                originalFileName = assetFileName,
                dek = dek,
                plaintextSize = effectivePlaintextSize,
                onProgress = speedTracker::onBytesTransferred
            )
        }
    }

    private suspend fun hashUriPlaintext(
        contentResolver: ContentResolver,
        uri: Uri,
        expectedSize: Long,
        onProgress: ((UploadStage) -> Unit)?
    ): Pair<String, Long>? = withContext(Dispatchers.IO) {
        try {
            contentResolver.openInputStream(uri)?.use { stream ->
                MediaHasher.computeSha256WithLength(stream, expectedSize) { hashed, total ->
                    if (total > 0L) {
                        onProgress?.invoke(UploadStage.Hashing(hashed.toFloat() / total.toFloat()))
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun encryptUploadAndPersist(
        fileId: String,
        mediaType: String,
        metadata: ParsedMediaMetadata,
        plaintextSize: Long,
        plaintextSha256: String,
        thumbnailBytes: ByteArray?,
        masterVaultKey: MasterVaultKey,
        onProgress: ((UploadStage) -> Unit)?,
        uploadBody: suspend (ByteArray, UploadSpeedTracker) -> NetworkResult<String>
    ): UploadResult {
        onProgress?.invoke(UploadStage.Encrypting)
        val dek = ByteArray(DEK_SIZE_BYTES).also { SecureRandom().nextBytes(it) }
        return try {
            val wrappedDekHex = AesGcmEnvelope.wrapKey(dek, masterVaultKey.keyBytes)
            val thumbCiphertextHash =
                persistence.uploadEncryptedThumbnail(fileId, thumbnailBytes, dek)
            val speedTracker = UploadSpeedTracker(onProgress)

            val assetCiphertextHash = when (val uploadResult = uploadBody(dek, speedTracker)) {
                is NetworkResult.Success -> uploadResult.data
                is NetworkResult.Failure -> {
                    return failUpload(
                        "Failed to upload encrypted asset to CAS: $uploadResult",
                        onProgress
                    )
                }
            }

            onProgress?.invoke(UploadStage.Finalizing)
            val assetEntity = persistence.persistAndEnqueue(
                fileId = fileId,
                mediaType = mediaType,
                metadata = metadata,
                fileSize = plaintextSize,
                plaintextSha256 = plaintextSha256,
                assetCiphertextHash = assetCiphertextHash,
                thumbCiphertextHash = thumbCiphertextHash,
                wrappedDekHex = wrappedDekHex,
                now = System.currentTimeMillis()
            )
            onProgress?.invoke(UploadStage.Completed)
            UploadResult.Success(assetEntity.toDomainModel(), isDeduplicated = false)
        } finally {
            dek.fill(0)
        }
    }

    private fun failUpload(
        message: String,
        onProgress: ((UploadStage) -> Unit)?
    ): UploadResult.Error {
        onProgress?.invoke(UploadStage.Failed(message))
        return UploadResult.Error(message)
    }

    private companion object {
        const val DEK_SIZE_BYTES = 32
    }
}
