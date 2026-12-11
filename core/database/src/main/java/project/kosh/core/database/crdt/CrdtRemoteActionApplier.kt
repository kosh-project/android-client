package project.kosh.core.database.crdt

import project.kosh.core.database.dao.AlbumDao
import project.kosh.core.database.dao.MediaAssetDao
import project.kosh.core.database.dao.MediaCryptoDao
import project.kosh.core.database.entity.AlbumEntity
import project.kosh.core.database.entity.AlbumMediaCrossRef
import project.kosh.core.database.entity.MediaAssetEntity
import project.kosh.core.database.entity.MediaCryptoMappingEntity
import project.kosh.core.model.AssetTag
import project.kosh.core.model.UploadStatus
import project.kosh.core.model.crdt.CrdtAction

/**
 * Applies inbound remote [CrdtAction] mutations against local Room tables using
 * deterministic Last-Write-Wins (LWW) resolution ordered by `(lamportClock, deviceId)`.
 */
internal class CrdtRemoteActionApplier(
    private val mediaAssetDao: MediaAssetDao,
    private val mediaCryptoDao: MediaCryptoDao,
    private val albumDao: AlbumDao
) {

    suspend fun apply(action: CrdtAction) {
        when (action) {
            is CrdtAction.AssetCreate -> applyAssetCreate(action)
            is CrdtAction.AssetDelete -> applyAssetDelete(action)
            is CrdtAction.AlbumCreate -> applyAlbumCreate(action)
            is CrdtAction.AlbumDelete -> applyAlbumDelete(action)
            is CrdtAction.AlbumUpdateTitle -> applyAlbumUpdateTitle(action)
            is CrdtAction.AlbumAddMedia -> applyAlbumAddMedia(action)
            is CrdtAction.AlbumRemoveMedia -> applyAlbumRemoveMedia(action)
        }
    }

    /**
     * Evaluates `(remoteClock, remoteDeviceId) > (localClock, localDeviceId)`.
     */
    fun isRemoteWinner(
        remoteClock: Long,
        remoteDeviceId: String,
        localClock: Long,
        localDeviceId: String
    ): Boolean {
        if (remoteClock > localClock) return true
        if (remoteClock < localClock) return false
        return remoteDeviceId > localDeviceId
    }

    private fun shouldApply(
        existingClock: Long?,
        existingDeviceId: String?,
        action: CrdtAction
    ): Boolean {
        if (existingClock == null || existingDeviceId == null) return true
        return isRemoteWinner(
            remoteClock = action.lamportClock,
            remoteDeviceId = action.deviceId,
            localClock = existingClock,
            localDeviceId = existingDeviceId
        )
    }

    private suspend fun applyAssetCreate(action: CrdtAction.AssetCreate) {
        val existing = mediaAssetDao.getAnyAssetById(action.fileId)
        if (!shouldApply(existing?.lamportClock, existing?.deviceId, action)) return

        val asset = MediaAssetEntity(
            fileId = action.fileId,
            thumbnailHash = action.thumbnailCiphertextHash,
            mediaType = action.mediaType,
            width = action.width,
            height = action.height,
            durationMs = action.durationMs,
            fileSize = action.fileSize,
            deviceMake = action.deviceMake,
            deviceModel = action.deviceModel,
            lensModel = action.lensModel,
            focalLength = action.focalLength,
            aperture = action.aperture,
            iso = action.iso,
            exposureTime = action.exposureTime,
            latitude = action.latitude,
            longitude = action.longitude,
            altitude = action.altitude,
            capturedAt = action.capturedAt,
            createdAt = action.timestampEpochMs,
            updatedAt = action.timestampEpochMs,
            assetTag = AssetTag.GALLERY_ITEM,
            lamportClock = action.lamportClock,
            deviceId = action.deviceId,
            isDeleted = false
        )
        val crypto = MediaCryptoMappingEntity(
            fileId = action.fileId,
            plaintextSha256 = action.plaintextSha256,
            ciphertextHash = action.ciphertextHash,
            thumbnailCiphertextHash = action.thumbnailCiphertextHash,
            wrappedDek = action.wrappedDek,
            uploadStatus = UploadStatus.SYNCED,
            lastSyncedAt = action.timestampEpochMs,
            lamportClock = action.lamportClock,
            deviceId = action.deviceId,
            isDeleted = false
        )
        mediaAssetDao.upsert(asset)
        mediaCryptoDao.upsert(crypto)
    }

    private suspend fun applyAssetDelete(action: CrdtAction.AssetDelete) {
        val existing = mediaAssetDao.getAnyAssetById(action.fileId)
        if (!shouldApply(existing?.lamportClock, existing?.deviceId, action)) return

        if (existing != null) {
            mediaAssetDao.markDeleted(
                fileId = action.fileId,
                lamportClock = action.lamportClock,
                deviceId = action.deviceId,
                updatedAt = action.timestampEpochMs
            )
            mediaCryptoDao.markDeleted(
                fileId = action.fileId,
                lamportClock = action.lamportClock,
                deviceId = action.deviceId
            )
        } else {
            // Persist a tombstone so replayed older AssetCreate actions lose the LWW check.
            mediaAssetDao.upsert(
                MediaAssetEntity(
                    fileId = action.fileId,
                    mediaType = "",
                    fileSize = 0L,
                    capturedAt = action.timestampEpochMs,
                    createdAt = action.timestampEpochMs,
                    updatedAt = action.timestampEpochMs,
                    lamportClock = action.lamportClock,
                    deviceId = action.deviceId,
                    isDeleted = true
                )
            )
        }
    }

    private suspend fun applyAlbumCreate(action: CrdtAction.AlbumCreate) {
        val existing = albumDao.getAnyAlbumById(action.albumId)
        if (!shouldApply(existing?.lamportClock, existing?.deviceId, action)) return

        albumDao.upsert(
            AlbumEntity(
                albumId = action.albumId,
                title = action.title,
                description = action.description,
                coverFileId = action.coverFileId,
                createdAt = action.timestampEpochMs,
                updatedAt = action.timestampEpochMs,
                lamportClock = action.lamportClock,
                deviceId = action.deviceId,
                isDeleted = false
            )
        )
    }

    private suspend fun applyAlbumDelete(action: CrdtAction.AlbumDelete) {
        val existing = albumDao.getAnyAlbumById(action.albumId)
        if (!shouldApply(existing?.lamportClock, existing?.deviceId, action)) return

        if (existing != null) {
            albumDao.markDeleted(
                albumId = action.albumId,
                lamportClock = action.lamportClock,
                deviceId = action.deviceId,
                updatedAt = action.timestampEpochMs
            )
        } else {
            albumDao.upsert(
                AlbumEntity(
                    albumId = action.albumId,
                    title = "",
                    createdAt = action.timestampEpochMs,
                    updatedAt = action.timestampEpochMs,
                    lamportClock = action.lamportClock,
                    deviceId = action.deviceId,
                    isDeleted = true
                )
            )
        }
    }

    private suspend fun applyAlbumUpdateTitle(action: CrdtAction.AlbumUpdateTitle) {
        val existing = albumDao.getAnyAlbumById(action.albumId)
        if (existing == null || existing.isDeleted) return
        if (!shouldApply(existing.lamportClock, existing.deviceId, action)) return

        albumDao.updateAlbumDetailsWithClock(
            albumId = action.albumId,
            title = action.newTitle,
            description = action.newDescription,
            lamportClock = action.lamportClock,
            deviceId = action.deviceId,
            updatedAt = action.timestampEpochMs
        )
    }

    private suspend fun applyAlbumAddMedia(action: CrdtAction.AlbumAddMedia) {
        val album = albumDao.getAnyAlbumById(action.albumId)
        val asset = mediaAssetDao.getAnyAssetById(action.fileId)
        if (album?.isDeleted == true || asset?.isDeleted == true) return

        val existing = albumDao.getAnyCrossRef(action.albumId, action.fileId)
        if (!shouldApply(existing?.lamportClock, existing?.deviceId, action)) return

        albumDao.insertCrossRef(
            AlbumMediaCrossRef(
                albumId = action.albumId,
                fileId = action.fileId,
                addedAt = action.timestampEpochMs,
                lamportClock = action.lamportClock,
                deviceId = action.deviceId,
                isDeleted = false
            )
        )
    }

    private suspend fun applyAlbumRemoveMedia(action: CrdtAction.AlbumRemoveMedia) {
        val existing = albumDao.getAnyCrossRef(action.albumId, action.fileId) ?: return
        if (!shouldApply(existing.lamportClock, existing.deviceId, action)) return

        albumDao.markCrossRefDeleted(
            albumId = action.albumId,
            fileId = action.fileId,
            lamportClock = action.lamportClock,
            deviceId = action.deviceId
        )
    }
}
