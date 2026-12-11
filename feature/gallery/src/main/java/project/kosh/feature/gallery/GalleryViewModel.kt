package project.kosh.feature.gallery

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import project.kosh.core.auth.AuthRepository
import project.kosh.core.auth.DevicePairingManager
import project.kosh.core.auth.PairingState
import project.kosh.core.database.UserDataPurgeCoordinator
import project.kosh.core.database.crdt.CrdtSyncEngine
import project.kosh.core.database.crdt.MediaUploadPipeline
import project.kosh.core.database.crdt.SnapshotSyncManager
import project.kosh.core.database.dao.MediaAssetDao
import project.kosh.core.database.model.MediaWithCryptoDetails
import project.kosh.core.database.repository.MediaRepository
import project.kosh.core.model.ActivePairingSession
import project.kosh.core.model.UploadStage
import project.kosh.core.network.AssetClient
import project.kosh.core.network.PingResult
import project.kosh.core.network.ServerConfigurationStore
import project.kosh.core.network.ServerHealthPinger
import project.kosh.feature.gallery.loader.EncryptedThumbnailLoader
import project.kosh.feature.gallery.model.BatchUploadState
import project.kosh.feature.gallery.model.GalleryDateGroup
import project.kosh.feature.gallery.model.MediaFolder
import project.kosh.feature.gallery.sync.MediaFolderScanner
import project.kosh.feature.gallery.sync.SnapshotWorkManagerScheduler
import project.kosh.feature.gallery.sync.SyncFolderPreferences
import javax.inject.Inject

/**
 * ViewModel managing gallery timeline state, zero-knowledge streaming uploads, folder sync
 * configuration, CRDT synchronization, and device pairing.
 */
@HiltViewModel
class GalleryViewModel @Inject constructor(
    @Suppress("unused") private val assetClient: AssetClient,
    private val authRepository: AuthRepository,
    devicePairingManager: DevicePairingManager,
    mediaRepository: MediaRepository,
    mediaUploadPipeline: MediaUploadPipeline,
    mediaFolderScanner: MediaFolderScanner,
    private val syncFolderPreferences: SyncFolderPreferences,
    val thumbnailLoader: EncryptedThumbnailLoader,
    crdtSyncEngine: CrdtSyncEngine,
    snapshotSyncManager: SnapshotSyncManager,
    mediaAssetDao: MediaAssetDao,
    private val snapshotScheduler: SnapshotWorkManagerScheduler,
    private val serverHealthPinger: ServerHealthPinger? = null,
    private val serverConfigStore: ServerConfigurationStore? = null,
    userDataPurgeCoordinator: UserDataPurgeCoordinator? = null
) : ViewModel() {

    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    internal var defaultDispatcher: CoroutineDispatcher = Dispatchers.Default

    private val pairingCoordinator = GalleryPairingCoordinator(
        scope = viewModelScope,
        devicePairingManager = devicePairingManager,
        serverConfigStore = serverConfigStore
    )

    private val uploadCoordinator = GalleryUploadQueueCoordinator(
        scope = viewModelScope,
        ioDispatcherProvider = { ioDispatcher },
        authRepository = authRepository,
        mediaUploadPipeline = mediaUploadPipeline,
        crdtSyncEngine = crdtSyncEngine
    )

    private val folderCoordinator = GalleryFolderCoordinator(
        scope = viewModelScope,
        ioDispatcherProvider = { ioDispatcher },
        mediaFolderScanner = mediaFolderScanner,
        syncFolderPreferences = syncFolderPreferences,
        uploadCoordinator = uploadCoordinator
    )

    private val syncCoordinator = GallerySyncCoordinator(
        scope = viewModelScope,
        ioDispatcherProvider = { ioDispatcher },
        authRepository = authRepository,
        crdtSyncEngine = crdtSyncEngine,
        snapshotSyncManager = snapshotSyncManager,
        mediaAssetDao = mediaAssetDao,
        thumbnailLoader = thumbnailLoader,
        syncFolderPreferences = syncFolderPreferences,
        userDataPurgeCoordinator = userDataPurgeCoordinator
    )

    private val _pingResult = MutableStateFlow<PingResult?>(null)
    val pingResult: StateFlow<PingResult?> = _pingResult.asStateFlow()

    private val _isPinging = MutableStateFlow(false)
    val isPinging: StateFlow<Boolean> = _isPinging.asStateFlow()

    val galleryItems: StateFlow<List<MediaWithCryptoDetails>> =
        combine(
            mediaRepository.observeAllMediaWithCrypto()
                .map { list -> list.filter { !it.asset.isDeleted } },
            uploadCoordinator.inFlightUploads
        ) { persistedList, inFlightMap ->
            withContext(defaultDispatcher) {
                val persistedIds = persistedList.mapTo(HashSet(persistedList.size)) {
                    it.asset.fileId
                }
                val inFlightItems = inFlightMap.values
                    .filter { it.fileId !in persistedIds }
                    .map { it.toMediaWithCryptoDetails() }
                (inFlightItems + persistedList).sortedWith(
                    compareByDescending<MediaWithCryptoDetails> { it.asset.capturedAt }
                        .thenByDescending { it.asset.fileId }
                )
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    val groupedGalleryItems: StateFlow<List<GalleryDateGroup>> =
        galleryItems
            .map { items ->
                withContext(defaultDispatcher) { GalleryUriMetadata.computeDateGroups(items) }
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = emptyList()
            )

    val activeUploadStages: StateFlow<Map<String, UploadStage>> =
        uploadCoordinator.activeUploadStages
    val batchUploadState: StateFlow<BatchUploadState> = uploadCoordinator.batchUploadState
    val isBatchUploading: StateFlow<Boolean> = batchUploadState
        .map { it.isUploading }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = false
        )

    val mediaFolders: StateFlow<List<MediaFolder>> = folderCoordinator.mediaFolders
    val isScanningFolders: StateFlow<Boolean> = folderCoordinator.isScanningFolders
    val showFolderSelectionSheet: StateFlow<Boolean> = folderCoordinator.showFolderSelectionSheet
    val showPermissionRationale: StateFlow<Boolean> = folderCoordinator.showPermissionRationale

    val uploadState: StateFlow<UploadUiState> = uploadCoordinator.uploadState
    val uploadStatus: StateFlow<String> = uploadCoordinator.uploadStatus

    val isManualRefreshing: StateFlow<Boolean> = syncCoordinator.isManualRefreshing
    val isSyncing: StateFlow<Boolean> = syncCoordinator.isManualRefreshing

    private val _isSessionActive = MutableStateFlow(authRepository.isLoggedIn())
    val isSessionActive: StateFlow<Boolean> = _isSessionActive.asStateFlow()

    private val _activeUser = MutableStateFlow(authRepository.getActiveUsername())
    val activeUser: StateFlow<String?> = _activeUser.asStateFlow()

    val pairingState: StateFlow<PairingState?> = pairingCoordinator.pairingState
    val activePairingSession: StateFlow<ActivePairingSession?> =
        pairingCoordinator.activePairingSession
    val pairingSuccessMessage: StateFlow<String?> = pairingCoordinator.pairingSuccessMessage

    private val thumbnailCoordinator = GalleryThumbnailCoordinator(
        scope = viewModelScope,
        ioDispatcherProvider = { ioDispatcher },
        authRepository = authRepository,
        thumbnailLoader = thumbnailLoader,
        galleryItems = galleryItems,
        inFlightUploads = uploadCoordinator.inFlightUploads
    )

    init {
        val currentKey = authRepository.getVaultKey()
        if (currentKey != null && !currentKey.isClosed) {
            val currentAccountId = authRepository.computeAccountId(currentKey)
            if (authRepository.getLastActiveAccountId() == null) {
                authRepository.saveLastActiveAccountId(currentAccountId)
            }
        }
        if (authRepository.isLoggedIn()) {
            snapshotScheduler.schedulePeriodicSnapshot()
            startThumbnailPrefetch()
        }
    }

    fun getUploadStage(fileId: String): Flow<UploadStage?> =
        activeUploadStages.map { it[fileId] }.distinctUntilChanged()

    fun pingServer(onResult: ((PingResult) -> Unit)? = null) {
        val pinger = serverHealthPinger
        val store = serverConfigStore
        if (pinger == null || store == null) {
            val failure = PingResult.Failure("Pinger not initialized", false)
            _pingResult.value = failure
            onResult?.invoke(failure)
            return
        }
        viewModelScope.launch(ioDispatcher) {
            _isPinging.value = true
            val config = store.getServerConfig()
            val result = pinger.ping(config.host, config.port, config.useTls)
            _pingResult.value = result
            _isPinging.value = false
            withContext(Dispatchers.Main) {
                onResult?.invoke(result)
            }
        }
    }

    fun enqueueUploads(contentResolver: ContentResolver, uris: List<Uri>) =
        uploadCoordinator.enqueueUris(contentResolver, uris)

    fun uploadPhoto(contentResolver: ContentResolver, uri: Uri) {
        enqueueUploads(contentResolver, listOf(uri))
    }

    fun getFromMemoryCache(item: MediaWithCryptoDetails): Bitmap? =
        thumbnailCoordinator.getFromMemoryCache(item)

    internal fun startThumbnailPrefetch() = thumbnailCoordinator.startThumbnailPrefetch()

    suspend fun loadThumbnail(item: MediaWithCryptoDetails, targetPx: Int = 256): Bitmap? =
        thumbnailCoordinator.loadThumbnail(item, targetPx)

    fun isInFlight(fileId: String): Boolean =
        uploadCoordinator.inFlightUploads.value.containsKey(fileId)

    fun hasDiskCache(fileId: String): Boolean = thumbnailLoader.hasDiskCache(fileId)

    suspend fun loadThumbnailStaggered(
        item: MediaWithCryptoDetails,
        targetPx: Int = 256
    ): Bitmap? = getFromMemoryCache(item) ?: loadThumbnail(item, targetPx)

    fun loadFolders() = folderCoordinator.loadFolders()
    fun saveFolderSelection(selectedBucketIds: Set<String>, contentResolver: ContentResolver) =
        folderCoordinator.saveFolderSelection(selectedBucketIds, contentResolver)
    fun openFolderSelection() = folderCoordinator.openFolderSelection()
    fun dismissFolderSelection() = folderCoordinator.dismissFolderSelection()
    fun onPermissionGranted(@Suppress("UNUSED_PARAMETER") contentResolver: ContentResolver) =
        folderCoordinator.onPermissionGranted()
    fun dismissPermissionRationale() = folderCoordinator.dismissPermissionRationale()

    fun dismissBatchBar() = uploadCoordinator.dismissBatchBar()
    fun dismissUploadState() = uploadCoordinator.dismissUploadState()

    fun startHostPairing() = pairingCoordinator.startHostPairing()
    fun fulfillReceiverQr(qrJson: String) = pairingCoordinator.fulfillReceiverQr(qrJson)
    fun fulfillReceiverCode(code: String) = pairingCoordinator.fulfillReceiverCode(code)
    fun stopHostPairing() = pairingCoordinator.stopHostPairing()

    override fun onCleared() {
        stopHostPairing()
        thumbnailLoader.clearMemoryCache()
    }

    fun isSessionActive(): Boolean = authRepository.isLoggedIn()

    fun logout() {
        syncCoordinator.cancelManualSync()
        uploadCoordinator.stopLedgerTicker()
        authRepository.logout()
        _isSessionActive.value = false
        _activeUser.value = null
        thumbnailLoader.clearMemoryCache()
        snapshotScheduler.cancelPeriodicSnapshot()
    }

    fun checkAndRestoreSnapshot(): Job = syncCoordinator.checkAndRestoreSnapshot()
    fun triggerManualSync(): Job = syncCoordinator.triggerManualSync()
    fun createSnapshot(): Job = syncCoordinator.createSnapshot()
}
