package project.kosh.core.database.crdt

import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import project.kosh.core.crypto.AesGcmEnvelope
import project.kosh.core.crypto.MasterVaultKey
import project.kosh.core.database.KoshDatabase
import project.kosh.core.database.dao.AlbumDao
import project.kosh.core.database.dao.MediaAssetDao
import project.kosh.core.database.dao.MediaCryptoDao
import project.kosh.core.database.dao.SyncWatermarkDao
import project.kosh.core.database.entity.SyncWatermarkEntity
import project.kosh.core.model.AssetTag
import project.kosh.core.model.NetworkResult
import project.kosh.core.model.SyncNamespace
import project.kosh.core.model.snapshot.GallerySnapshotBundle
import project.kosh.core.network.AssetClient
import project.kosh.core.network.SyncClient
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages creation, AES-256-GCM encryption, CAS upload, server registration, and
 * cold-start bootstrap restoration of encrypted gallery database snapshots.
 */
@OptIn(ExperimentalSerializationApi::class)
@Singleton
class SnapshotSyncManager @Inject constructor(
    private val syncClient: SyncClient,
    private val assetClient: AssetClient,
    private val mediaAssetDao: MediaAssetDao,
    private val mediaCryptoDao: MediaCryptoDao,
    private val albumDao: AlbumDao,
    private val syncWatermarkDao: SyncWatermarkDao,
    private val database: KoshDatabase,
    @ApplicationContext private val context: Context
) {
    private val protoBuf = ProtoBuf { }

    /**
     * Serializes local Room records into an encrypted Protobuf snapshot bundle,
     * uploads it to CAS (`GALLERY_META`), and registers the snapshot with the committer.
     *
     * @return [NetworkResult.Success] containing the registered snapshot row ID, or `0` if empty.
     */
    suspend fun createAndUploadSnapshot(
        masterKey: MasterVaultKey,
        namespace: SyncNamespace = SyncNamespace.GALLERY
    ): NetworkResult<Long> {
        if (masterKey.isClosed) {
            return NetworkResult.fromThrowable(IllegalStateException("MasterVaultKey is closed"))
        }

        return try {
            val assets = mediaAssetDao.getAllAssets()
            val cryptoMappings = mediaCryptoDao.getAll()
            val albums = albumDao.getAllAlbums()
            val crossRefs = albumDao.getAllCrossRefs()

            val watermarkSeq = syncWatermarkDao.getWatermark(namespace.value)?.lastSequenceId ?: 0L
            if ((assets.isEmpty() && albums.isEmpty()) ||
                (watermarkSeq == 0L && assets.isEmpty())
            ) {
                return NetworkResult.Success(0L)
            }

            val assetIds = assets.map { it.fileId }.toSet()
            val albumIds = albums.map { it.albumId }.toSet()
            val validAlbums = albums.map { album ->
                if (album.coverFileId != null && album.coverFileId !in assetIds) {
                    album.copy(coverFileId = null)
                } else {
                    album
                }
            }

            val bundle = GallerySnapshotBundle(
                version = 1,
                generatedAtEpochMs = System.currentTimeMillis(),
                watermarkSeq = watermarkSeq,
                assets = assets.map { it.toSnapshot() },
                cryptoMappings = cryptoMappings.filter { it.fileId in assetIds }
                    .map { it.toSnapshot() },
                albums = validAlbums.map { it.toSnapshot() },
                albumCrossRefs = crossRefs.filter {
                    it.albumId in albumIds && it.fileId in assetIds
                }.map { it.toSnapshot() }
            )

            val payload = protoBuf.encodeToByteArray(GallerySnapshotBundle.serializer(), bundle)
            val encryptedBytes = AesGcmEnvelope.encrypt(payload, masterKey.keyBytes)

            val uploadResult = assetClient.uploadBytes(
                bytes = encryptedBytes,
                tag = AssetTag.GALLERY_META,
                originalFileName = "snapshot_${namespace.value}_$watermarkSeq.bin"
            )
            val blobHash = when (uploadResult) {
                is NetworkResult.Success -> uploadResult.data
                is NetworkResult.Failure -> return uploadResult
            }

            syncClient.registerSnapshot(namespace, watermarkSeq, blobHash)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NetworkResult.fromThrowable(error)
        }
    }

    /**
     * Fetches the latest server snapshot and materializes it into Room in one transaction
     * if local state is missing or behind the snapshot watermark.
     *
     * @return [NetworkResult.Success] with `true` if restored, or `false` if up-to-date or absent.
     */
    suspend fun restoreFromLatestSnapshot(
        masterKey: MasterVaultKey,
        namespace: SyncNamespace = SyncNamespace.GALLERY
    ): NetworkResult<Boolean> {
        if (masterKey.isClosed) {
            return NetworkResult.fromThrowable(IllegalStateException("MasterVaultKey is closed"))
        }

        val snapshot = when (val latestResult = syncClient.getLatestSnapshot(namespace)) {
            is NetworkResult.Success -> latestResult.data ?: return NetworkResult.Success(false)
            is NetworkResult.Failure -> return latestResult
        }

        val watermark = syncWatermarkDao.getWatermark(namespace.value)
        val localWatermarkSeq = watermark?.lastSequenceId ?: 0L
        val localAssetCount = mediaAssetDao.getCount()
        if (localWatermarkSeq >= snapshot.snapshotSeq && localAssetCount > 0) {
            return NetworkResult.Success(false)
        }

        val encryptedBytes = when (val download = assetClient.downloadBlob(snapshot.blobHash)) {
            is NetworkResult.Success -> download.data
            is NetworkResult.Failure -> return download
        }

        val bundle = try {
            val decryptedBytes = AesGcmEnvelope.decrypt(encryptedBytes, masterKey.keyBytes)
            protoBuf.decodeFromByteArray(GallerySnapshotBundle.serializer(), decryptedBytes)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return NetworkResult.fromThrowable(error)
        }

        return materializeSnapshotBundle(bundle, namespace, watermark, snapshot.snapshotSeq)
    }

    /**
     * Returns `true` when [baseUrl] targets loopback, an `.local` mDNS host, or an RFC 1918 IP.
     */
    fun isLocalNetworkEndpoint(baseUrl: String): Boolean {
        val host = extractNormalizedHost(baseUrl)
        if (host == "localhost" || host == "127.0.0.1" || host == "::1" ||
            host.removeSuffix(".").endsWith(".local")
        ) {
            return true
        }

        val octets = host.split(".").mapNotNull { part ->
            if (part.isNotEmpty() && part.all(Char::isDigit)) part.toIntOrNull() else null
        }
        if (octets.size != 4 || octets.any { it !in 0..255 }) return false

        return octets[0] == 10 ||
            (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 192 && octets[1] == 168) ||
            octets[0] == 127
    }

    private suspend fun materializeSnapshotBundle(
        bundle: GallerySnapshotBundle,
        namespace: SyncNamespace,
        existingWatermark: SyncWatermarkEntity?,
        snapshotSeq: Long
    ): NetworkResult<Boolean> = try {
        database.withTransaction {
            val assetIds = bundle.assets.map { it.fileId }.toSet()
            if (bundle.assets.isNotEmpty()) {
                mediaAssetDao.insertAll(bundle.assets.map { it.toEntity() })
            }

            val validCrypto = bundle.cryptoMappings
                .filter { it.fileId in assetIds }
                .map { it.toEntity() }
            if (validCrypto.isNotEmpty()) {
                mediaCryptoDao.insertAll(validCrypto)
            }

            val validAlbums = bundle.albums.map { album ->
                if (album.coverFileId != null && album.coverFileId !in assetIds) {
                    album.copy(coverFileId = null).toEntity()
                } else {
                    album.toEntity()
                }
            }
            if (validAlbums.isNotEmpty()) {
                albumDao.insertAllAlbums(validAlbums)
            }

            val albumIds = bundle.albums.map { it.albumId }.toSet()
            val validCrossRefs = bundle.albumCrossRefs
                .filter { it.albumId in albumIds && it.fileId in assetIds }
                .map { it.toEntity() }
            if (validCrossRefs.isNotEmpty()) {
                albumDao.insertAllCrossRefs(validCrossRefs)
            }

            syncWatermarkDao.upsertWatermark(
                SyncWatermarkEntity(
                    namespace = namespace.value,
                    lastFile = existingWatermark?.lastFile ?: SyncClient.DEFAULT_SEGMENT_FILE,
                    lastOffset = existingWatermark?.lastOffset ?: 0L,
                    lastSequenceId = snapshotSeq,
                    lastSyncedAt = System.currentTimeMillis()
                )
            )
        }
        NetworkResult.Success(true)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        NetworkResult.fromThrowable(error)
    }

    private fun extractNormalizedHost(baseUrl: String): String {
        val rawHost = try {
            val normalized = if (!baseUrl.contains("://")) "http://$baseUrl" else baseUrl
            URI(normalized).host
                ?: normalized.substringAfter("://").substringBefore("/").substringBeforeLast(":")
        } catch (_: Exception) {
            baseUrl.substringAfter("://").substringBefore("/").substringBeforeLast(":")
        }
        return rawHost.trim().lowercase().removeSurrounding("[", "]")
    }
}
