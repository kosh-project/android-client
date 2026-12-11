package project.kosh.feature.gallery

import android.content.ContentResolver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import project.kosh.feature.gallery.model.MediaFolder
import project.kosh.feature.gallery.sync.MediaFolderScanner
import project.kosh.feature.gallery.sync.SyncFolderPreferences
import java.util.UUID

/**
 * Manages device media folder discovery, permission rationale visibility, and auto-sync folder
 * enrollment for [GalleryViewModel].
 */
internal class GalleryFolderCoordinator(
    private val scope: CoroutineScope,
    private val ioDispatcherProvider: () -> CoroutineDispatcher,
    private val mediaFolderScanner: MediaFolderScanner,
    private val syncFolderPreferences: SyncFolderPreferences,
    private val uploadCoordinator: GalleryUploadQueueCoordinator
) {
    private val _mediaFolders = MutableStateFlow<List<MediaFolder>>(emptyList())
    val mediaFolders: StateFlow<List<MediaFolder>> = _mediaFolders.asStateFlow()

    private val _isScanningFolders = MutableStateFlow(false)
    val isScanningFolders: StateFlow<Boolean> = _isScanningFolders.asStateFlow()

    private val _showFolderSelectionSheet = MutableStateFlow(false)
    val showFolderSelectionSheet: StateFlow<Boolean> = _showFolderSelectionSheet.asStateFlow()

    private val _showPermissionRationale = MutableStateFlow(false)
    val showPermissionRationale: StateFlow<Boolean> = _showPermissionRationale.asStateFlow()

    init {
        if (!syncFolderPreferences.hasCompletedFolderSetup()) {
            _showPermissionRationale.value = true
        }
    }

    fun loadFolders() {
        scope.launch {
            _isScanningFolders.value = true
            _mediaFolders.value = mediaFolderScanner.queryMediaFolders()
            _isScanningFolders.value = false
        }
    }

    fun saveFolderSelection(selectedBucketIds: Set<String>, contentResolver: ContentResolver) {
        syncFolderPreferences.setEnabledBucketIds(selectedBucketIds)
        syncFolderPreferences.setFolderSetupCompleted(true)
        _showFolderSelectionSheet.value = false
        _showPermissionRationale.value = false

        scope.launch(ioDispatcherProvider()) {
            val discoveredItems = selectedBucketIds.flatMap { bucketId ->
                mediaFolderScanner.queryMediaInFolder(bucketId)
            }
            if (discoveredItems.isEmpty()) return@launch

            val inFlightUris = uploadCoordinator.inFlightUploads.value.values.map { it.uri }.toSet()
            val uniqueItems = discoveredItems
                .distinctBy { it.uri }
                .filter { it.uri !in inFlightUris }
            if (uniqueItems.isEmpty()) return@launch

            val newTasks = uniqueItems.map { item ->
                InFlightUploadItem(
                    fileId = UUID.randomUUID().toString(),
                    uri = item.uri,
                    fileName = item.displayName,
                    contentResolver = contentResolver,
                    dateModified = item.dateModified,
                    mimeType = item.mimeType,
                    fileSize = item.size
                )
            }
            uploadCoordinator.enqueueTasks(newTasks)
        }
    }

    fun openFolderSelection() {
        loadFolders()
        _showFolderSelectionSheet.value = true
    }

    fun dismissFolderSelection() {
        _showFolderSelectionSheet.value = false
    }

    fun onPermissionGranted() {
        _showPermissionRationale.value = false
        openFolderSelection()
    }

    fun dismissPermissionRationale() {
        _showPermissionRationale.value = false
        syncFolderPreferences.setFolderSetupCompleted(true)
    }
}
