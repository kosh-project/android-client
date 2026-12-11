package project.kosh.core.database.crdt

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import project.kosh.core.crypto.LamportClockManager
import project.kosh.core.database.dao.AlbumDao
import project.kosh.core.database.dao.MediaAssetDao
import project.kosh.core.database.dao.MediaCryptoDao
import project.kosh.core.database.dao.SyncQueueDao
import project.kosh.core.database.entity.SyncQueueEntity
import project.kosh.core.model.crdt.CrdtAction

/**
 * Reconciles pending local [SyncQueueEntity] entries after inbound remote deltas are applied.
 *
 * 1. Purges offline mutations rendered invalid by remote deletions (e.g. adding media to a
 *    deleted album).
 * 2. Advances Lamport clocks of surviving pending actions past the observed global clock so
 *    subsequent outbound pushes are causally ordered after pulled remote state.
 */
@OptIn(ExperimentalSerializationApi::class)
internal class CrdtQueueReconciler(
    private val mediaAssetDao: MediaAssetDao,
    private val mediaCryptoDao: MediaCryptoDao,
    private val albumDao: AlbumDao,
    private val syncQueueDao: SyncQueueDao,
    private val lamportClockManager: LamportClockManager,
    private val protoBuf: ProtoBuf = ProtoBuf { }
) {

    suspend fun reconcile(namespace: String): Int {
        val pendingEntries = syncQueueDao.getAllPending(namespace)
        val currentLocalClock = lamportClockManager.getClock()
        var purgedCount = 0

        for (entry in pendingEntries) {
            val action = decodeActionOrNull(entry.payloadProtobuf) ?: continue
            if (isInvalidatedByRemoteDelete(action)) {
                syncQueueDao.deleteById(entry.queueId)
                purgedCount++
                continue
            }
            if (entry.lamportClock <= currentLocalClock) {
                advanceActionClock(entry, action)
            }
        }
        return purgedCount
    }

    private fun decodeActionOrNull(payload: ByteArray): CrdtAction? = try {
        protoBuf.decodeFromByteArray(CrdtAction.serializer(), payload)
    } catch (_: Exception) {
        null
    }

    private suspend fun isInvalidatedByRemoteDelete(action: CrdtAction): Boolean =
        when (action) {
            is CrdtAction.AlbumAddMedia -> {
                val album = albumDao.getAnyAlbumById(action.albumId)
                val asset = mediaAssetDao.getAnyAssetById(action.fileId)
                album?.isDeleted == true || asset?.isDeleted == true
            }
            is CrdtAction.AlbumUpdateTitle -> {
                albumDao.getAnyAlbumById(action.albumId)?.isDeleted == true
            }
            is CrdtAction.AlbumRemoveMedia -> {
                albumDao.getAnyAlbumById(action.albumId)?.isDeleted == true
            }
            else -> false
        }

    private suspend fun advanceActionClock(entry: SyncQueueEntity, action: CrdtAction) {
        val newClock = lamportClockManager.tick()
        val reclockedAction = reclockAction(action, newClock)
        val encodedBytes = protoBuf.encodeToByteArray(CrdtAction.serializer(), reclockedAction)

        syncQueueDao.updateClockAndPayload(
            queueId = entry.queueId,
            newClock = newClock,
            payloadProtobuf = encodedBytes,
            byteSize = encodedBytes.size
        )
        syncEntityClockWithAction(reclockedAction, newClock)
    }

    private suspend fun syncEntityClockWithAction(action: CrdtAction, newClock: Long) {
        when (action) {
            is CrdtAction.AssetCreate -> {
                val asset = mediaAssetDao.getAnyAssetById(action.fileId)
                if (asset != null && asset.lamportClock < newClock) {
                    mediaAssetDao.upsert(asset.copy(lamportClock = newClock))
                }
                val crypto = mediaCryptoDao.getAnyByFileId(action.fileId)
                if (crypto != null && crypto.lamportClock < newClock) {
                    mediaCryptoDao.upsert(crypto.copy(lamportClock = newClock))
                }
            }
            is CrdtAction.AlbumCreate -> {
                val album = albumDao.getAnyAlbumById(action.albumId)
                if (album != null && album.lamportClock < newClock) {
                    albumDao.upsert(album.copy(lamportClock = newClock))
                }
            }
            is CrdtAction.AlbumAddMedia -> {
                val ref = albumDao.getAnyCrossRef(action.albumId, action.fileId)
                if (ref != null && ref.lamportClock < newClock) {
                    albumDao.insertCrossRef(ref.copy(lamportClock = newClock))
                }
            }
            else -> Unit
        }
    }

    private fun reclockAction(action: CrdtAction, newClock: Long): CrdtAction = when (action) {
        is CrdtAction.AssetCreate -> action.copy(lamportClock = newClock)
        is CrdtAction.AssetDelete -> action.copy(lamportClock = newClock)
        is CrdtAction.AlbumCreate -> action.copy(lamportClock = newClock)
        is CrdtAction.AlbumDelete -> action.copy(lamportClock = newClock)
        is CrdtAction.AlbumUpdateTitle -> action.copy(lamportClock = newClock)
        is CrdtAction.AlbumAddMedia -> action.copy(lamportClock = newClock)
        is CrdtAction.AlbumRemoveMedia -> action.copy(lamportClock = newClock)
    }
}
