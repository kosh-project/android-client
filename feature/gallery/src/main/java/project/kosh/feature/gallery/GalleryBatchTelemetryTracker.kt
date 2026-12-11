package project.kosh.feature.gallery

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import project.kosh.core.database.crdt.UploadResult
import project.kosh.core.model.UploadStage
import project.kosh.feature.gallery.model.BatchUploadState

/**
 * Tracks batch upload counters, throttled per-item [UploadStage] progress, and hold timers
 * for [GalleryUploadQueueCoordinator].
 */
internal class GalleryBatchTelemetryTracker {

    private val _activeUploadStages = MutableStateFlow<Map<String, UploadStage>>(emptyMap())
    val activeUploadStages: StateFlow<Map<String, UploadStage>> = _activeUploadStages.asStateFlow()

    private val _batchUploadState = MutableStateFlow(BatchUploadState())
    val batchUploadState: StateFlow<BatchUploadState> = _batchUploadState.asStateFlow()

    private val _uploadState = MutableStateFlow<UploadUiState>(UploadUiState.Idle)
    val uploadState: StateFlow<UploadUiState> = _uploadState.asStateFlow()

    private val _uploadStatus = MutableStateFlow("Idle")
    val uploadStatus: StateFlow<String> = _uploadStatus.asStateFlow()

    private val batchLock = Any()
    private var totalBatchCount = 0
    private var completedBatchCount = 0
    private var totalBatchBytes = 0L
    private var completedBatchBytes = 0L

    fun onBatchEnqueued(newTasks: List<InFlightUploadItem>) {
        val addedBytes = newTasks.sumOf { it.fileSize }
        synchronized(batchLock) {
            totalBatchCount += newTasks.size
            totalBatchBytes += addedBytes
            _batchUploadState.value = _batchUploadState.value.copy(
                totalItems = totalBatchCount,
                completedItems = completedBatchCount,
                totalBatchBytes = totalBatchBytes,
                completedBatchBytes = completedBatchBytes,
                isUploading = true
            )
        }
    }

    fun isBatchComplete(): Boolean = synchronized(batchLock) {
        completedBatchCount >= totalBatchCount
    }

    fun finalizeBatchIfComplete() {
        synchronized(batchLock) {
            if (completedBatchCount >= totalBatchCount) {
                _batchUploadState.value = _batchUploadState.value.copy(
                    isUploading = false,
                    totalItems = 0,
                    completedItems = 0,
                    totalBatchBytes = 0L,
                    completedBatchBytes = 0L,
                    currentItemBytesSent = 0L,
                    currentStage = UploadStage.Completed
                )
                resetBatchCountersLocked()
            }
        }
    }

    fun dismissBatchBar() {
        synchronized(batchLock) {
            _batchUploadState.value = _batchUploadState.value.copy(
                isUploading = false,
                totalItems = 0,
                completedItems = 0,
                totalBatchBytes = 0L,
                completedBatchBytes = 0L,
                currentItemBytesSent = 0L
            )
            resetBatchCountersLocked()
        }
    }

    fun dismissUploadState() {
        _uploadState.value = UploadUiState.Idle
        _uploadStatus.value = "Idle"
    }

    fun initializeTaskProgress(task: InFlightUploadItem) {
        synchronized(batchLock) {
            _batchUploadState.value = _batchUploadState.value.copy(
                currentItemIndex = completedBatchCount + 1,
                currentFileName = task.fileName,
                currentStage = UploadStage.Hashing(0f),
                totalBatchBytes = totalBatchBytes,
                completedBatchBytes = completedBatchBytes,
                currentItemBytesSent = 0L
            )
        }
        _uploadState.value = UploadUiState.Uploading(task.fileName)
        publishStage(task, UploadStage.Hashing(0f))
    }

    fun createThrottledProgressListener(task: InFlightUploadItem): (UploadStage) -> Unit {
        var lastUpdateMs = 0L
        var lastStageKind: String? = null
        return listener@{ stage ->
            val now = System.currentTimeMillis()
            val currentKind = when (stage) {
                is UploadStage.Hashing -> "hashing"
                is UploadStage.Uploading -> "uploading"
                else -> "other"
            }
            val isThrottled = when (stage) {
                is UploadStage.Hashing ->
                    lastStageKind == "hashing" &&
                        now - lastUpdateMs < PROGRESS_THROTTLE_MS &&
                        stage.progress < 1f
                is UploadStage.Uploading ->
                    lastStageKind == "uploading" &&
                        now - lastUpdateMs < PROGRESS_THROTTLE_MS &&
                        stage.progress < 1f
                else -> false
            }
            if (isThrottled) return@listener

            lastUpdateMs = now
            lastStageKind = currentKind
            publishStage(task, stage)

            val bytesSent = computeCurrentItemBytesSent(task, stage)
            synchronized(batchLock) {
                _batchUploadState.value = _batchUploadState.value.copy(
                    currentStage = stage,
                    currentItemBytesSent = bytesSent
                )
            }
        }
    }

    suspend fun recordTaskSuccess(
        task: InFlightUploadItem,
        result: UploadResult.Success,
        onCleanupTask: (String) -> Unit
    ) {
        val actualSize = if (task.fileSize > 0L) task.fileSize else result.asset.fileSize
        synchronized(batchLock) {
            completedBatchCount++
            if (task.fileSize <= 0L && actualSize > 0L) {
                totalBatchBytes += actualSize
            }
            completedBatchBytes += actualSize
            _batchUploadState.value = _batchUploadState.value.copy(
                completedItems = completedBatchCount,
                totalBatchBytes = totalBatchBytes,
                completedBatchBytes = completedBatchBytes,
                currentItemBytesSent = 0L,
                currentStage = UploadStage.Completed
            )
        }
        val resolvedFileId = result.asset.fileId
        _activeUploadStages.value = _activeUploadStages.value +
            (task.fileId to UploadStage.Completed) +
            (resolvedFileId to UploadStage.Completed) +
            (task.uri.toString() to UploadStage.Completed)
        _uploadState.value = UploadUiState.Success(task.fileName, "Stored in vault")

        delay(SUCCESS_INDICATOR_HOLD_MS)
        _activeUploadStages.value =
            _activeUploadStages.value - task.fileId - resolvedFileId - task.uri.toString()
        onCleanupTask(task.fileId)
    }

    suspend fun recordTaskFailure(
        task: InFlightUploadItem,
        stageMessage: String,
        uiMessage: String,
        onCleanupTask: (String) -> Unit
    ) {
        val errorStage = UploadStage.Failed(stageMessage)
        synchronized(batchLock) {
            completedBatchCount++
            completedBatchBytes += task.fileSize
            _batchUploadState.value = _batchUploadState.value.copy(
                completedItems = completedBatchCount,
                totalBatchBytes = totalBatchBytes,
                completedBatchBytes = completedBatchBytes,
                currentItemBytesSent = 0L,
                currentStage = errorStage
            )
        }
        publishStage(task, errorStage)
        _uploadState.value = UploadUiState.Error(uiMessage)

        delay(ERROR_INDICATOR_HOLD_MS)
        _activeUploadStages.value = _activeUploadStages.value - task.fileId - task.uri.toString()
        onCleanupTask(task.fileId)
    }

    private fun publishStage(task: InFlightUploadItem, stage: UploadStage) {
        _activeUploadStages.value = _activeUploadStages.value +
            (task.fileId to stage) +
            (task.uri.toString() to stage)
    }

    private fun computeCurrentItemBytesSent(
        task: InFlightUploadItem,
        stage: UploadStage
    ): Long = when (stage) {
        is UploadStage.Uploading -> {
            if (task.fileSize > 0L && stage.totalBytes > 0L) {
                minOf(task.fileSize, (stage.progress * task.fileSize).toLong())
            } else {
                stage.bytesSent
            }
        }
        is UploadStage.Finalizing, is UploadStage.Completed -> {
            if (task.fileSize > 0L) task.fileSize else _batchUploadState.value.currentItemBytesSent
        }
        else -> 0L
    }

    private fun resetBatchCountersLocked() {
        totalBatchCount = 0
        completedBatchCount = 0
        totalBatchBytes = 0L
        completedBatchBytes = 0L
    }

    private companion object {
        const val PROGRESS_THROTTLE_MS = 500L
        const val SUCCESS_INDICATOR_HOLD_MS = 600L
        const val ERROR_INDICATOR_HOLD_MS = 1200L
    }
}
