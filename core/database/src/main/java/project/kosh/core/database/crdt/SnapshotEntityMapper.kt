package project.kosh.core.database.crdt

import project.kosh.core.database.entity.AlbumEntity
import project.kosh.core.database.entity.AlbumMediaCrossRef
import project.kosh.core.database.entity.MediaAssetEntity
import project.kosh.core.database.entity.MediaCryptoMappingEntity
import project.kosh.core.model.snapshot.SnapshotAlbum
import project.kosh.core.model.snapshot.SnapshotAlbumCrossRef
import project.kosh.core.model.snapshot.SnapshotMediaAsset
import project.kosh.core.model.snapshot.SnapshotMediaCrypto

internal fun MediaAssetEntity.toSnapshot(): SnapshotMediaAsset = SnapshotMediaAsset(
    fileId = fileId,
    thumbnailHash = thumbnailHash,
    mediaType = mediaType,
    width = width,
    height = height,
    durationMs = durationMs,
    fileSize = fileSize,
    deviceMake = deviceMake,
    deviceModel = deviceModel,
    lensModel = lensModel,
    focalLength = focalLength,
    aperture = aperture,
    iso = iso,
    exposureTime = exposureTime,
    latitude = latitude,
    longitude = longitude,
    altitude = altitude,
    capturedAt = capturedAt,
    createdAt = createdAt,
    updatedAt = updatedAt,
    assetTag = assetTag,
    lamportClock = lamportClock,
    deviceId = deviceId,
    isDeleted = isDeleted
)

internal fun SnapshotMediaAsset.toEntity(): MediaAssetEntity = MediaAssetEntity(
    fileId = fileId,
    thumbnailHash = thumbnailHash,
    mediaType = mediaType,
    width = width,
    height = height,
    durationMs = durationMs,
    fileSize = fileSize,
    deviceMake = deviceMake,
    deviceModel = deviceModel,
    lensModel = lensModel,
    focalLength = focalLength,
    aperture = aperture,
    iso = iso,
    exposureTime = exposureTime,
    latitude = latitude,
    longitude = longitude,
    altitude = altitude,
    capturedAt = capturedAt,
    createdAt = createdAt,
    updatedAt = updatedAt,
    assetTag = assetTag,
    lamportClock = lamportClock,
    deviceId = deviceId,
    isDeleted = isDeleted
)

internal fun MediaCryptoMappingEntity.toSnapshot(): SnapshotMediaCrypto = SnapshotMediaCrypto(
    fileId = fileId,
    plaintextSha256 = plaintextSha256,
    ciphertextHash = ciphertextHash,
    thumbnailCiphertextHash = thumbnailCiphertextHash,
    wrappedDek = wrappedDek,
    wrappedThumbnailDek = wrappedThumbnailDek,
    uploadStatus = uploadStatus,
    lastSyncedAt = lastSyncedAt,
    errorMessage = errorMessage,
    lamportClock = lamportClock,
    deviceId = deviceId,
    isDeleted = isDeleted,
    thumbnailFileId = thumbnailFileId
)

internal fun SnapshotMediaCrypto.toEntity(): MediaCryptoMappingEntity = MediaCryptoMappingEntity(
    fileId = fileId,
    plaintextSha256 = plaintextSha256,
    ciphertextHash = ciphertextHash,
    thumbnailCiphertextHash = thumbnailCiphertextHash,
    wrappedDek = wrappedDek,
    wrappedThumbnailDek = wrappedThumbnailDek,
    uploadStatus = uploadStatus,
    lastSyncedAt = lastSyncedAt,
    errorMessage = errorMessage,
    lamportClock = lamportClock,
    deviceId = deviceId,
    isDeleted = isDeleted,
    thumbnailFileId = thumbnailFileId
)

internal fun AlbumEntity.toSnapshot(): SnapshotAlbum = SnapshotAlbum(
    albumId = albumId,
    title = title,
    description = description,
    coverFileId = coverFileId,
    createdAt = createdAt,
    updatedAt = updatedAt,
    lamportClock = lamportClock,
    deviceId = deviceId,
    isDeleted = isDeleted
)

internal fun SnapshotAlbum.toEntity(): AlbumEntity = AlbumEntity(
    albumId = albumId,
    title = title,
    description = description,
    coverFileId = coverFileId,
    createdAt = createdAt,
    updatedAt = updatedAt,
    lamportClock = lamportClock,
    deviceId = deviceId,
    isDeleted = isDeleted
)

internal fun AlbumMediaCrossRef.toSnapshot(): SnapshotAlbumCrossRef = SnapshotAlbumCrossRef(
    albumId = albumId,
    fileId = fileId,
    addedAt = addedAt,
    positionIndex = positionIndex,
    lamportClock = lamportClock,
    deviceId = deviceId,
    isDeleted = isDeleted
)

internal fun SnapshotAlbumCrossRef.toEntity(): AlbumMediaCrossRef = AlbumMediaCrossRef(
    albumId = albumId,
    fileId = fileId,
    addedAt = addedAt,
    positionIndex = positionIndex,
    lamportClock = lamportClock,
    deviceId = deviceId,
    isDeleted = isDeleted
)
