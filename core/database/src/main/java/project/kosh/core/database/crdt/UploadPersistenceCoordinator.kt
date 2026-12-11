package project.kosh.core.database.crdt

import androidx.room.withTransaction
import project.kosh.core.crypto.AesGcmEnvelope
import project.kosh.core.crypto.LamportClockManager
import project.kosh.core.database.KoshDatabase
import project.kosh.core.database.dao.MediaAssetDao
import project.kosh.core.database.dao.MediaCryptoDao
import project.kosh.core.database.dao.SyncQueueDao
import project.kosh.core.database.entity.MediaAssetEntity
import project.kosh.core.model.AssetTag
import project.kosh.core.model.MediaAsset
import project.kosh.core.model.NetworkResult
import project.kosh.core.model.UploadStage
import project.kosh.core.model.UploadStatus
import project.kosh.core.network.AssetClient

/**
 * Handles Room persistence, deduplication lookups, encrypted thumbnail upload, and throughput
 * progress tracking for [MediaUploadPipeline].
 */
internal class UploadPersistenceCoordinator(
    private val assetClient: AssetClient,
    private val mediaAssetDao: MediaAssetDao,
    private val mediaCryptoDao: MediaCryptoDao,
    private val syncQueueDao: SyncQueueDao,
    private val lamportClockManager: LamportClockManager,
    private val database: KoshDatabase
) {

    suspend fun findSyncedDuplicate(plaintextSha256: String): MediaAsset? {
        val existingCrypto = mediaCryptoDao.getByPlaintextSha256(plaintextSha256) ?: return null
        if (existingCrypto.uploadStatus != UploadStatus.SYNCED) return null
        return mediaAssetDao.getAssetById(existingCrypto.fileId)?.toDomainModel()
    }

    suspend fun uploadEncryptedThumbnail(
        fileId: String,
        thumbnailBytes: ByteArray?,
        dek: ByteArray
    ): String? {
        val encryptedThumbnail = thumbnailBytes?.let { AesGcmEnvelope.encrypt(it, dek) }
            ?: return null
        val result = assetClient.uploadBytes(
            bytes = encryptedThumbnail,
            tag = AssetTag.GALLERY_META,
            originalFileName = "${fileId}_thumb.bin"
        )
        return (result as? NetworkResult.Success)?.data
    }

    suspend fun persistAndEnqueue(
        fileId: String,
        mediaType: String,
        metadata: ParsedMediaMetadata,
        fileSize: Long,
        plaintextSha256: String,
        assetCiphertextHash: String,
        thumbCiphertextHash: String?,
        wrappedDekHex: String,
        now: Long
    ): MediaAssetEntity {
        val bundle = UploadEntityBuilder.build(
            fileId = fileId,
            mediaType = mediaType,
            metadata = metadata,
            fileSize = fileSize,
            plaintextSha256 = plaintextSha256,
            assetCiphertextHash = assetCiphertextHash,
            thumbCiphertextHash = thumbCiphertextHash,
            wrappedDekHex = wrappedDekHex,
            localClock = lamportClockManager.tick(),
            deviceId = lamportClockManager.getDeviceId(),
            now = now
        )
        database.withTransaction {
            mediaAssetDao.insert(bundle.assetEntity)
            mediaCryptoDao.insert(bundle.cryptoEntity)
            syncQueueDao.enqueue(bundle.queueEntity)
        }
        return bundle.assetEntity
    }
}

/**
 * Samples upload throughput in 400ms windows and reports [UploadStage.Uploading] updates.
 */
internal class UploadSpeedTracker(
    private val onProgress: ((UploadStage) -> Unit)?
) {
    private var lastTimeMs = System.currentTimeMillis()
    private var lastBytesSent = 0L
    private var currentSpeedBps = 0L

    fun onBytesTransferred(sent: Long, total: Long) {
        val nowMs = System.currentTimeMillis()
        val elapsedMs = nowMs - lastTimeMs
        if (elapsedMs >= SPEED_SAMPLE_WINDOW_MS) {
            currentSpeedBps = ((sent - lastBytesSent) * 1000L) / elapsedMs
            lastTimeMs = nowMs
            lastBytesSent = sent
        }
        val fraction = if (total > 0) sent.toFloat() / total else 0f
        onProgress?.invoke(UploadStage.Uploading(fraction, sent, total, currentSpeedBps))
    }

    private companion object {
        const val SPEED_SAMPLE_WINDOW_MS = 400L
    }
}
