package project.kosh.feature.gallery

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import project.kosh.core.auth.AuthRepository
import project.kosh.core.crypto.MasterVaultKey
import project.kosh.core.database.UserDataPurgeCoordinator
import project.kosh.core.database.crdt.CrdtSyncEngine
import project.kosh.core.database.crdt.SnapshotSyncManager
import project.kosh.core.database.dao.MediaAssetDao
import project.kosh.core.model.SyncNamespace
import project.kosh.feature.gallery.loader.EncryptedThumbnailLoader
import project.kosh.feature.gallery.sync.SyncFolderPreferences

/**
 * Coordinates snapshot restoration, manual CRDT delta syncs, periodic snapshot uploads, and
 * cross-account local cache isolation for [GalleryViewModel].
 */
internal class GallerySyncCoordinator(
    private val scope: CoroutineScope,
    private val ioDispatcherProvider: () -> CoroutineDispatcher,
    private val authRepository: AuthRepository,
    private val crdtSyncEngine: CrdtSyncEngine,
    private val snapshotSyncManager: SnapshotSyncManager,
    private val mediaAssetDao: MediaAssetDao,
    private val thumbnailLoader: EncryptedThumbnailLoader,
    private val syncFolderPreferences: SyncFolderPreferences,
    private val userDataPurgeCoordinator: UserDataPurgeCoordinator?
) {
    private val _isManualRefreshing = MutableStateFlow(false)
    val isManualRefreshing: StateFlow<Boolean> = _isManualRefreshing.asStateFlow()

    private var manualSyncJob: Job? = null

    fun cancelManualSync() {
        manualSyncJob?.cancel()
        manualSyncJob = null
        _isManualRefreshing.value = false
    }

    fun checkAndRestoreSnapshot(): Job = scope.launch(ioDispatcherProvider()) {
        val masterKey = authRepository.getVaultKey() ?: return@launch
        if (masterKey.isClosed) return@launch
        try {
            isolateAccountIfNeeded(masterKey)
            if (mediaAssetDao.getCount() == 0) {
                try {
                    snapshotSyncManager.restoreFromLatestSnapshot(masterKey, SyncNamespace.GALLERY)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Proceed to delta sync if snapshot is missing or fails to restore.
                }
            }
            crdtSyncEngine.sync(masterKey, SyncNamespace.GALLERY)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Isolate background sync errors from UI crash paths.
        }
    }

    fun triggerManualSync(): Job {
        val masterKey = authRepository.getVaultKey()
        if (masterKey == null || masterKey.isClosed || !authRepository.isLoggedIn()) {
            return Job().apply { complete() }
        }
        if (!_isManualRefreshing.compareAndSet(expect = false, update = true)) {
            return manualSyncJob ?: Job().apply { complete() }
        }
        val job = scope.launch(ioDispatcherProvider()) {
            try {
                withTimeoutOrNull(MANUAL_SYNC_TIMEOUT_MS) {
                    crdtSyncEngine.sync(masterKey, SyncNamespace.GALLERY)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Network or ledger errors leave local gallery state intact.
            } finally {
                _isManualRefreshing.value = false
            }
        }
        manualSyncJob = job
        return job
    }

    fun createSnapshot(): Job = scope.launch(ioDispatcherProvider()) {
        val masterKey = authRepository.getVaultKey() ?: return@launch
        if (masterKey.isClosed) return@launch
        try {
            snapshotSyncManager.createAndUploadSnapshot(masterKey, SyncNamespace.GALLERY)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Snapshot creation is periodic/best-effort.
        }
    }

    private suspend fun isolateAccountIfNeeded(masterKey: MasterVaultKey) {
        val currentAccountId = authRepository.computeAccountId(masterKey)
        val lastAccountId = authRepository.getLastActiveAccountId()
        if (lastAccountId != null && lastAccountId != currentAccountId) {
            userDataPurgeCoordinator?.purgeAllUserData()
            thumbnailLoader.clearMemoryCache()
            thumbnailLoader.clearDiskCache()
            syncFolderPreferences.reset()
            authRepository.saveLastActiveAccountId(currentAccountId)
        } else if (lastAccountId == null) {
            authRepository.saveLastActiveAccountId(currentAccountId)
        }
    }

    private companion object {
        const val MANUAL_SYNC_TIMEOUT_MS = 15_000L
    }
}
