package project.kosh.feature.gallery

import android.content.ContentResolver
import android.net.Uri
import project.kosh.core.database.entity.MediaAssetEntity
import project.kosh.core.database.entity.MediaCryptoMappingEntity
import project.kosh.core.database.model.MediaWithCryptoDetails
import project.kosh.core.model.UploadStatus

/**
 * Legacy single-item UI state describing upload progression.
 */
sealed interface UploadUiState {
    data object Idle : UploadUiState
    data class Uploading(val fileName: String) : UploadUiState
    data class Success(
        val fileName: String,
        val message: String = "Uploaded to vault"
    ) : UploadUiState
    data class Error(val message: String) : UploadUiState
}

/**
 * Descriptor for a locally queued media upload with an allocated vault UUID.
 */
data class InFlightUploadItem(
    val fileId: String,
    val uri: Uri,
    val fileName: String,
    val contentResolver: ContentResolver,
    val dateModified: Long = System.currentTimeMillis(),
    val mimeType: String = "image/jpeg",
    val fileSize: Long = 0L
) {
    /**
     * Converts this in-flight task into a synthetic [MediaWithCryptoDetails] row so it renders
     * immediately in the gallery timeline before Room persistence finishes.
     */
    fun toMediaWithCryptoDetails(): MediaWithCryptoDetails =
        MediaWithCryptoDetails(
            asset = MediaAssetEntity(
                fileId = fileId,
                mediaType = mimeType,
                fileSize = fileSize,
                capturedAt = dateModified
            ),
            cryptoMapping = MediaCryptoMappingEntity(
                fileId = fileId,
                plaintextSha256 = "",
                wrappedDek = "",
                uploadStatus = UploadStatus.UPLOADING
            )
        )
}
