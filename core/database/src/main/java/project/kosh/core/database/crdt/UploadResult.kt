package project.kosh.core.database.crdt

import project.kosh.core.model.MediaAsset

/**
 * Outcome of a media upload attempt through [MediaUploadPipeline].
 */
sealed interface UploadResult {
    data class Success(val asset: MediaAsset, val isDeduplicated: Boolean) : UploadResult
    data class Error(val message: String, val throwable: Throwable? = null) : UploadResult
}
