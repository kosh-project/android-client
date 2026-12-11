package project.kosh.core.database.crdt

import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import project.kosh.core.crypto.LamportClockManager
import project.kosh.core.crypto.LedgerCrypto
import project.kosh.core.crypto.MasterVaultKey
import project.kosh.core.database.KoshDatabase
import project.kosh.core.database.dao.AlbumDao
import project.kosh.core.database.dao.MediaAssetDao
import project.kosh.core.database.dao.MediaCryptoDao
import project.kosh.core.database.dao.SyncQueueDao
import project.kosh.core.database.dao.SyncWatermarkDao
import project.kosh.core.database.entity.SyncQueueEntity
import project.kosh.core.database.entity.SyncWatermarkEntity
import project.kosh.core.model.NetworkResult
import project.kosh.core.model.SyncNamespace
import project.kosh.core.model.crdt.CrdtAction
import project.kosh.core.model.crdt.SyncDeltaBundle
import project.kosh.core.network.SyncClient
import project.kosh.core.network.SyncHttpException
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Metrics summary produced by a completed Delta-CRDT synchronization cycle.
 */
data class SyncResult(
    val pulledFramesCount: Int,
    val pulledActionsCount: Int,
    val reconciledQueueCount: Int,
    val pushedBundlesCount: Int,
    val pushedActionsCount: Int
)

/**
 * Bidirectional Delta-CRDT synchronization coordinator for Kosh.
 *
 * Executes a strict three-phase Pull-Before-Push cycle:
 * 1. **Inbound Pull ([pullInboundDeltas]):** Streams encrypted Big-Endian ledger frames since
 *    the last persisted watermark, decrypts with `K_ledger`, and applies deterministic LWW
 *    mutations via [CrdtRemoteActionApplier].
 * 2. **Queue Reconciliation ([reconcileQueue]):** Purges invalid local actions and advances
 *    Lamport clocks past the observed global clock via [CrdtQueueReconciler].
 * 3. **Sliced Outbound Push ([pushOutboundSlices]):** Batches remaining offline actions into
 *    <= 512 KiB bundles, encrypts with `K_ledger`, and appends to `POST /api/v1/sync/delta`.
 */
@OptIn(ExperimentalSerializationApi::class)
@Singleton
class CrdtSyncEngine @Inject constructor(
    private val syncClient: SyncClient,
    private val mediaAssetDao: MediaAssetDao,
    private val mediaCryptoDao: MediaCryptoDao,
    private val albumDao: AlbumDao,
    private val syncQueueDao: SyncQueueDao,
    private val syncWatermarkDao: SyncWatermarkDao,
    private val lamportClockManager: LamportClockManager,
    private val database: KoshDatabase
) {
    private val protoBuf = ProtoBuf { }
    private val remoteActionApplier =
        CrdtRemoteActionApplier(mediaAssetDao, mediaCryptoDao, albumDao)
    private val queueReconciler = CrdtQueueReconciler(
        mediaAssetDao = mediaAssetDao,
        mediaCryptoDao = mediaCryptoDao,
        albumDao = albumDao,
        syncQueueDao = syncQueueDao,
        lamportClockManager = lamportClockManager,
        protoBuf = protoBuf
    )

    companion object {
        const val MAX_SLICE_SIZE = 512 * 1024 // 512 KiB batch ceiling
        const val SEGMENT_HEADER_SIZE = 500L
        private const val WIRE_FRAME_HEADER_BYTES = 12L
    }

    suspend fun getPendingQueueCount(namespace: String = "gallery"): Int =
        syncQueueDao.getPendingCount(namespace)

    /**
     * Executes a full Pull-Reconcile-Push sync cycle for [namespace] using [masterVaultKey].
     */
    suspend fun sync(
        masterVaultKey: MasterVaultKey,
        namespace: SyncNamespace = SyncNamespace.GALLERY
    ): SyncResult {
        val ledgerKey = LedgerCrypto.deriveLedgerKey(masterVaultKey)
        return try {
            val (pulledFrames, pulledActions) = pullInboundDeltas(namespace, ledgerKey)
            val reconciledCount = reconcileQueue(namespace.value)
            val (pushedBundles, pushedActions) = pushOutboundSlices(namespace, ledgerKey)

            SyncResult(
                pulledFramesCount = pulledFrames,
                pulledActionsCount = pulledActions,
                reconciledQueueCount = reconciledCount,
                pushedBundlesCount = pushedBundles,
                pushedActionsCount = pushedActions
            )
        } finally {
            ledgerKey.fill(0)
        }
    }

    /**
     * Pulls and materializes all inbound delta frames past the device's persisted watermark.
     */
    suspend fun pullInboundDeltas(
        namespace: SyncNamespace,
        ledgerKey: ByteArray
    ): Pair<Int, Int> {
        val watermark = syncWatermarkDao.getWatermark(namespace.value)
        val currentFile = watermark?.lastFile ?: SyncClient.DEFAULT_SEGMENT_FILE
        var currentOffset = maxOf(watermark?.lastOffset ?: 0L, SEGMENT_HEADER_SIZE)
        var lastSeq = watermark?.lastSequenceId ?: 0L
        var pulledFrames = 0
        var pulledActions = 0

        if (watermark == null) {
            syncWatermarkDao.upsertWatermark(
                SyncWatermarkEntity(
                    namespace = namespace.value,
                    lastFile = currentFile,
                    lastOffset = currentOffset,
                    lastSequenceId = lastSeq
                )
            )
        }

        try {
            syncClient.streamDeltas(namespace, fileName = currentFile, offset = currentOffset)
                .collect { frame ->
                    pulledFrames++
                    lastSeq = frame.sequenceId
                    currentOffset += WIRE_FRAME_HEADER_BYTES + frame.length.toLong()

                    val decryptedPayload = LedgerCrypto.decryptBundle(frame.payload, ledgerKey)
                    val bundle =
                        protoBuf.decodeFromByteArray(SyncDeltaBundle.serializer(), decryptedPayload)

                    database.withTransaction {
                        for (action in bundle.actions) {
                            pulledActions++
                            remoteActionApplier.apply(action)
                            lamportClockManager.update(action.lamportClock)
                        }
                    }

                    syncWatermarkDao.updatePosition(
                        namespace = namespace.value,
                        lastFile = currentFile,
                        lastOffset = currentOffset,
                        lastSequenceId = lastSeq
                    )
                }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (httpError: SyncHttpException) {
            // 404 indicates no ledger segment exists on the server for this namespace yet.
            if (httpError.code != 404) throw httpError
        }

        return Pair(pulledFrames, pulledActions)
    }

    /**
     * Applies a single inbound [CrdtAction] using LWW conflict resolution.
     */
    suspend fun applyRemoteAction(action: CrdtAction) {
        remoteActionApplier.apply(action)
    }

    /**
     * Purges invalidated offline mutations and advances Lamport clocks on pending entries.
     */
    suspend fun reconcileQueue(namespace: String = "gallery"): Int =
        queueReconciler.reconcile(namespace)

    /**
     * Slices pending local queue actions into <= 512 KiB encrypted bundles and appends them.
     */
    suspend fun pushOutboundSlices(
        namespace: SyncNamespace,
        ledgerKey: ByteArray
    ): Pair<Int, Int> {
        var pushedBundles = 0
        var pushedActions = 0

        while (true) {
            val pendingEntries = syncQueueDao.getPendingActions(namespace.value, limit = 100)
            if (pendingEntries.isEmpty()) break

            val (batch, actions) = buildNextSlice(pendingEntries)
            if (batch.isEmpty()) break

            val bundle = SyncDeltaBundle(
                bundleId = UUID.randomUUID().toString(),
                deviceId = lamportClockManager.getDeviceId(),
                minClock = actions.minOf { it.lamportClock },
                maxClock = actions.maxOf { it.lamportClock },
                actions = actions
            )
            val bundleBytes = protoBuf.encodeToByteArray(SyncDeltaBundle.serializer(), bundle)
            val encryptedPayload = LedgerCrypto.encryptBundle(bundleBytes, ledgerKey)

            when (val appendResult = syncClient.appendDelta(namespace, encryptedPayload)) {
                is NetworkResult.Success -> {
                    pushedBundles++
                    pushedActions += actions.size
                    syncQueueDao.deleteByIds(batch.map { it.queueId })
                }
                is NetworkResult.Failure -> {
                    throw IOException("Failed to append sync delta slice: $appendResult")
                }
            }
        }

        return Pair(pushedBundles, pushedActions)
    }

    /**
     * Evaluates `(remoteClock, remoteDeviceId) > (localClock, localDeviceId)`.
     */
    fun isRemoteWinner(
        remoteClock: Long,
        remoteDeviceId: String,
        localClock: Long,
        localDeviceId: String
    ): Boolean = remoteActionApplier.isRemoteWinner(
        remoteClock = remoteClock,
        remoteDeviceId = remoteDeviceId,
        localClock = localClock,
        localDeviceId = localDeviceId
    )

    private suspend fun buildNextSlice(
        pendingEntries: List<SyncQueueEntity>
    ): Pair<List<SyncQueueEntity>, List<CrdtAction>> {
        val batch = mutableListOf<SyncQueueEntity>()
        val actions = mutableListOf<CrdtAction>()
        var accumulatedSize = 0

        for (entry in pendingEntries) {
            val action = try {
                protoBuf.decodeFromByteArray(CrdtAction.serializer(), entry.payloadProtobuf)
            } catch (_: Exception) {
                syncQueueDao.deleteById(entry.queueId)
                continue
            }

            if (batch.isNotEmpty() && accumulatedSize + entry.byteSize > MAX_SLICE_SIZE) {
                break
            }

            batch.add(entry)
            actions.add(action)
            accumulatedSize += entry.byteSize
        }

        return Pair(batch, actions)
    }
}
