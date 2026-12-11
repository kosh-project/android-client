package project.kosh.core.database.crdt

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import project.kosh.core.database.entity.MediaAssetEntity
import project.kosh.core.database.entity.MediaCryptoMappingEntity
import project.kosh.core.database.entity.SyncQueueEntity
import project.kosh.core.model.AssetTag
import project.kosh.core.model.UploadStatus
import project.kosh.core.model.crdt.CrdtAction
import java.util.UUID

internal data class UploadPersistenceBundle(
    val assetEntity: MediaAssetEntity,
    val cryptoEntity: MediaCryptoMappingEntity,
    val queueEntity: SyncQueueEntity
)

/**
 * Constructs Room entities and outbound CRDT `AssetCreate` protobuf payloads for newly uploaded
 * media assets.
 */
@OptIn(ExperimentalSerializationApi::class)
internal object UploadEntityBuilder {

    private val protoBuf = ProtoBuf { }

    fun build(
        fileId: String,
        mediaType: String,
        metadata: ParsedMediaMetadata,
        fileSize: Long,
        plaintextSha256: String,
        assetCiphertextHash: String,
        thumbCiphertextHash: String?,
        wrappedDekHex: String,
        localClock: Long,
        deviceId: String,
        now: Long
    ): UploadPersistenceBundle {
        val exif = metadata.exif

        val assetEntity = MediaAssetEntity(
            fileId = fileId,
            thumbnailHash = thumbCiphertextHash,
            mediaType = mediaType,
            width = metadata.width,
            height = metadata.height,
            durationMs = metadata.durationMs,
            fileSize = fileSize,
            deviceMake = exif.deviceMake,
            deviceModel = exif.deviceModel,
            lensModel = exif.lensModel,
            focalLength = exif.focalLength,
            aperture = exif.aperture,
            iso = exif.iso,
            exposureTime = exif.exposureTime,
            latitude = exif.latitude,
            longitude = exif.longitude,
            altitude = exif.altitude,
            capturedAt = metadata.capturedAt,
            createdAt = now,
            updatedAt = now,
            assetTag = AssetTag.GALLERY_ITEM,
            lamportClock = localClock,
            deviceId = deviceId,
            isDeleted = false
        )

        val cryptoEntity = MediaCryptoMappingEntity(
            fileId = fileId,
            plaintextSha256 = plaintextSha256,
            ciphertextHash = assetCiphertextHash,
            thumbnailCiphertextHash = thumbCiphertextHash,
            wrappedDek = wrappedDekHex,
            uploadStatus = UploadStatus.SYNCED,
            lastSyncedAt = now,
            lamportClock = localClock,
            deviceId = deviceId,
            isDeleted = false,
            thumbnailFileId = if (thumbCiphertextHash != null) "${fileId}_thumb" else null
        )

        val crdtAction = CrdtAction.AssetCreate(
            actionId = UUID.randomUUID().toString(),
            lamportClock = localClock,
            deviceId = deviceId,
            timestampEpochMs = now,
            fileId = fileId,
            mediaType = mediaType,
            width = metadata.width,
            height = metadata.height,
            durationMs = metadata.durationMs,
            fileSize = fileSize,
            capturedAt = metadata.capturedAt,
            plaintextSha256 = plaintextSha256,
            ciphertextHash = assetCiphertextHash,
            thumbnailCiphertextHash = thumbCiphertextHash,
            wrappedDek = wrappedDekHex,
            deviceMake = exif.deviceMake,
            deviceModel = exif.deviceModel,
            lensModel = exif.lensModel,
            focalLength = exif.focalLength,
            aperture = exif.aperture,
            iso = exif.iso,
            exposureTime = exif.exposureTime,
            latitude = exif.latitude,
            longitude = exif.longitude,
            altitude = exif.altitude
        )

        val actionBytes = protoBuf.encodeToByteArray(CrdtAction.serializer(), crdtAction)
        val queueEntity = SyncQueueEntity(
            actionId = crdtAction.actionId,
            namespace = "gallery",
            actionType = "AssetCreate",
            entityId = fileId,
            payloadProtobuf = actionBytes,
            byteSize = actionBytes.size,
            lamportClock = localClock,
            status = "PENDING",
            createdAt = now
        )

        return UploadPersistenceBundle(assetEntity, cryptoEntity, queueEntity)
    }
}
