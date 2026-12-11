package project.kosh.feature.gallery

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import project.kosh.core.auth.AuthRepository
import project.kosh.core.crypto.MasterVaultKey
import project.kosh.core.database.crdt.CrdtSyncEngine
import project.kosh.core.database.crdt.MediaUploadPipeline
import project.kosh.core.database.crdt.UploadResult
import project.kosh.core.model.SyncNamespace
import project.kosh.core.model.UploadStage
import project.kosh.feature.gallery.model.BatchUploadState
import java.util.UUID

/**
 * Coordinates sequential encrypted media uploads and periodic background CRDT ledger flushes
 * for [GalleryViewModel], delegating progress and byte accounting to
 * [GalleryBatchTelemetryTracker].
 */
internal class GalleryUploadQueueCoordinator(
    private val scope: CoroutineScope,
    private val ioDispatcherProvider: () -> CoroutineDispatcher,
    private val authRepository: AuthRepository,
    private val mediaUploadPipeline: MediaUploadPipeline,
    private val crdtSyncEngine: CrdtSyncEngine
) {
    private val telemetry = GalleryBatchTelemetryTracker()

    private val _inFlightUploads = MutableStateFlow<Map<String, InFlightUploadItem>>(emptyMap())
    val inFlightUploads: StateFlow<Map<String, InFlightUploadItem>> = _inFlightUploads.asStateFlow()

    val activeUploadStages: StateFlow<Map<String, UploadStage>> = telemetry.activeUploadStages
    val batchUploadState: StateFlow<BatchUploadState> = telemetry.batchUploadState
    val uploadState: StateFlow<UploadUiState> = telemetry.uploadState
    val uploadStatus: StateFlow<String> = telemetry.uploadStatus

    private val uploadChannel = Channel<InFlightUploadItem>(Channel.UNLIMITED)
    private var uploadWorkerJob: Job? = null
    private var ledgerTickerJob: Job? = null

    fun enqueueUris(contentResolver: ContentResolver, uris: List<Uri>) {
        if (uris.isEmpty()) return

        scope.launch(ioDispatcherProvider()) {
            val inFlightUris = _inFlightUploads.value.values.map { it.uri }.toSet()
            val uniqueUris = uris.distinct().filter { it !in inFlightUris }
            if (uniqueUris.isEmpty()) return@launch

            val newTasks = uniqueUris.map { uri ->
                val (fileName, fileSize) = GalleryUriMetadata.queryNameAndSize(contentResolver, uri)
                InFlightUploadItem(
                    fileId = UUID.randomUUID().toString(),
                    uri = uri,
                    fileName = fileName ?: "kosh_${System.currentTimeMillis()}.jpg",
                    contentResolver = contentResolver,
                    mimeType = contentResolver.getType(uri) ?: "image/jpeg",
                    fileSize = fileSize
                )
            }
            enqueueTasks(newTasks)
        }
    }

    fun enqueueTasks(newTasks: List<InFlightUploadItem>) {
        val tasksById = newTasks.associateBy { it.fileId }
        telemetry.onBatchEnqueued(newTasks)
        _inFlightUploads.value = _inFlightUploads.value + tasksById
        newTasks.forEach { uploadChannel.trySend(it) }
        ensureUploadWorkerRunning()
    }

    fun dismissBatchBar() = telemetry.dismissBatchBar()

    fun dismissUploadState() = telemetry.dismissUploadState()

    fun stopLedgerTicker() {
        ledgerTickerJob?.cancel()
        ledgerTickerJob = null
    }

    private fun startLedgerTicker(masterKey: MasterVaultKey) {
        if (ledgerTickerJob?.isActive == true) return
        ledgerTickerJob = scope.launch(ioDispatcherProvider()) {
            while (isActive) {
                delay(LEDGER_TICK_INTERVAL_MS)
                val currentKey = authRepository.getVaultKey() ?: masterKey
                val sessionInvalid =
                    !authRepository.isLoggedIn() && authRepository.getVaultKey() == null
                if (currentKey.isClosed || sessionInvalid) break
                try {
                    if (crdtSyncEngine.getPendingQueueCount("gallery") > 0) {
                        crdtSyncEngine.sync(currentKey, SyncNamespace.GALLERY)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // CAS uploads continue uninterrupted if periodic CRDT flush fails.
                }
            }
        }
    }

    private fun ensureUploadWorkerRunning() {
        val masterKey = authRepository.getVaultKey()
        if (masterKey != null && !masterKey.isClosed) {
            startLedgerTicker(masterKey)
        }
        if (uploadWorkerJob?.isActive == true) return

        uploadWorkerJob = scope.launch(ioDispatcherProvider()) {
            for (task in uploadChannel) {
                processSingleUpload(task)
                if (telemetry.isBatchComplete()) {
                    finalizeCompletedBatch(masterKey)
                }
            }
        }
    }

    private suspend fun finalizeCompletedBatch(fallbackKey: MasterVaultKey?) {
        stopLedgerTicker()
        val key = authRepository.getVaultKey() ?: fallbackKey
        if (key != null && !key.isClosed) {
            try {
                crdtSyncEngine.sync(key, SyncNamespace.GALLERY)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Safe isolation.
            }
        }

        delay(BATCH_COMPLETION_HOLD_MS)
        telemetry.finalizeBatchIfComplete()
    }

    private suspend fun processSingleUpload(task: InFlightUploadItem) {
        val masterKey = authRepository.getVaultKey()
        if (masterKey == null) {
            telemetry.recordTaskFailure(
                task = task,
                stageMessage = "Master Vault Key locked. Please sign in.",
                uiMessage = "Master Vault Key locked",
                onCleanupTask = ::removeInFlightTask
            )
            return
        }

        if (ledgerTickerJob?.isActive != true) {
            startLedgerTicker(masterKey)
        }

        telemetry.initializeTaskProgress(task)
        val result = mediaUploadPipeline.uploadFromUri(
            contentResolver = task.contentResolver,
            uri = task.uri,
            masterVaultKey = masterKey,
            mediaType = task.mimeType,
            originalFileName = task.fileName,
            customFileId = task.fileId,
            customCapturedAt = task.dateModified,
            onProgress = telemetry.createThrottledProgressListener(task)
        )
        when (result) {
            is UploadResult.Success -> telemetry.recordTaskSuccess(
                task = task,
                result = result,
                onCleanupTask = ::removeInFlightTask
            )
            is UploadResult.Error -> telemetry.recordTaskFailure(
                task = task,
                stageMessage = result.message,
                uiMessage = result.message,
                onCleanupTask = ::removeInFlightTask
            )
        }
    }

    private fun removeInFlightTask(fileId: String) {
        _inFlightUploads.value = _inFlightUploads.value - fileId
    }

    private companion object {
        const val LEDGER_TICK_INTERVAL_MS = 90_000L
        const val BATCH_COMPLETION_HOLD_MS = 800L
    }
}
