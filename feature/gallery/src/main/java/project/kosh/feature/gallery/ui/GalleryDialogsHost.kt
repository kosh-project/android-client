package project.kosh.feature.gallery.ui

import android.content.ContentResolver
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import project.kosh.core.auth.PairingState
import project.kosh.core.model.ActivePairingSession
import project.kosh.feature.auth.QrCameraScannerDialog
import project.kosh.feature.gallery.loader.EncryptedThumbnailLoader
import project.kosh.feature.gallery.model.MediaFolder

/**
 * Coordinates modal sheets, permission dialogs, logout confirmation, and QR scanner overlays for
 * [project.kosh.feature.gallery.GalleryScreen].
 */
@Composable
internal fun GalleryDialogsHost(
    showPermissionRationale: Boolean,
    showFolderSelectionSheet: Boolean,
    showLogoutDialog: Boolean,
    showLinkDeviceBottomSheet: Boolean,
    showCameraScanner: Boolean,
    mediaFolders: List<MediaFolder>,
    isScanningFolders: Boolean,
    thumbnailLoader: EncryptedThumbnailLoader?,
    activePairingSession: ActivePairingSession?,
    pairingState: PairingState?,
    pairingSuccessMessage: String?,
    isSessionExpired: Boolean,
    blurRadius: Dp,
    expiredOverlayAlpha: Float,
    contentResolver: ContentResolver,
    onGrantMediaPermission: () -> Unit,
    onDismissPermissionRationale: () -> Unit,
    onSaveFolderSelection: (Set<String>, ContentResolver) -> Unit,
    onDismissFolderSelection: () -> Unit,
    onConfirmLogout: () -> Unit,
    onDismissLogout: () -> Unit,
    onRetryPairing: () -> Unit,
    onScanCameraQr: () -> Unit,
    onFulfillReceiverCode: (String) -> Unit,
    onDismissLinkDevice: () -> Unit,
    onDismissCameraScanner: () -> Unit,
    onCameraQrScanned: (String) -> Unit
) {
    if (showPermissionRationale) {
        PermissionRationaleDialog(
            onGrantPermission = onGrantMediaPermission,
            onDismiss = onDismissPermissionRationale
        )
    }

    if (showFolderSelectionSheet && thumbnailLoader != null) {
        FolderSelectionBottomSheet(
            folders = mediaFolders,
            isLoading = isScanningFolders,
            onSaveSelection = { selectedBuckets ->
                onSaveFolderSelection(selectedBuckets, contentResolver)
            },
            onDismiss = onDismissFolderSelection,
            thumbnailLoader = thumbnailLoader
        )
    }

    if (showLogoutDialog) {
        LogoutConfirmationDialog(
            onConfirm = onConfirmLogout,
            onDismiss = onDismissLogout
        )
    }

    if (showLinkDeviceBottomSheet) {
        LinkDeviceBottomSheet(
            activePairingSession = activePairingSession,
            pairingState = pairingState,
            pairingSuccessMessage = pairingSuccessMessage,
            isSessionExpired = isSessionExpired,
            blurRadius = blurRadius,
            expiredOverlayAlpha = expiredOverlayAlpha,
            onRetryPairing = onRetryPairing,
            onScanCameraQr = onScanCameraQr,
            onFulfillReceiverCode = onFulfillReceiverCode,
            onDismiss = onDismissLinkDevice
        )
    }

    if (showCameraScanner) {
        QrCameraScannerDialog(
            onDismiss = onDismissCameraScanner,
            onScanned = { _, scannedJson ->
                onDismissCameraScanner()
                if (scannedJson != null) {
                    onCameraQrScanned(scannedJson)
                }
            }
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun GalleryDialogsHostPreview() {
    GalleryPreviewTheme {
        GalleryDialogsHost(
            showPermissionRationale = false,
            showFolderSelectionSheet = false,
            showLogoutDialog = true,
            showLinkDeviceBottomSheet = false,
            showCameraScanner = false,
            mediaFolders = emptyList(),
            isScanningFolders = false,
            thumbnailLoader = null,
            activePairingSession = null,
            pairingState = null,
            pairingSuccessMessage = null,
            isSessionExpired = false,
            blurRadius = 0.dp,
            expiredOverlayAlpha = 0f,
            contentResolver = LocalContext.current.contentResolver,
            onGrantMediaPermission = {},
            onDismissPermissionRationale = {},
            onSaveFolderSelection = { _, _ -> },
            onDismissFolderSelection = {},
            onConfirmLogout = {},
            onDismissLogout = {},
            onRetryPairing = {},
            onScanCameraQr = {},
            onFulfillReceiverCode = {},
            onDismissLinkDevice = {},
            onDismissCameraScanner = {},
            onCameraQrScanned = {}
        )
    }
}
