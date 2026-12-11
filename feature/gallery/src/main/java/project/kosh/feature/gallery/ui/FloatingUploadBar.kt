package project.kosh.feature.gallery.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import project.kosh.core.model.UploadStage
import project.kosh.feature.gallery.model.BatchUploadState

/**
 * Backwards-compatible alias for [BatchUploadFloatingBar].
 *
 * @param batchState Current snapshot of the multi-file batch upload progress.
 * @param onDismiss Invoked when the user taps the close button to dismiss the banner.
 * @param modifier Composable modifier applied to the outer layout container.
 */
@Composable
fun FloatingUploadBar(
    batchState: BatchUploadState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    BatchUploadFloatingBar(
        batchState = batchState,
        onDismiss = onDismiss,
        modifier = modifier
    )
}

@Preview(name = "FloatingUploadBar Active Preview", showBackground = true)
@Composable
private fun FloatingUploadBarPreview() {
    GalleryPreviewTheme {
        FloatingUploadBar(
            batchState = BatchUploadState(
                isUploading = true,
                totalItems = 8,
                completedItems = 3,
                currentItemIndex = 4,
                currentFileName = "IMG_20261211_104512.jpg",
                currentStage = UploadStage.Uploading(
                    progress = 0.65f,
                    bytesSent = 2_400_000L,
                    totalBytes = 3_700_000L,
                    speedBytesPerSec = 5_200_000L
                ),
                totalBatchBytes = 24_000_000L,
                completedBatchBytes = 9_500_000L,
                currentItemBytesSent = 2_400_000L
            ),
            onDismiss = {}
        )
    }
}
