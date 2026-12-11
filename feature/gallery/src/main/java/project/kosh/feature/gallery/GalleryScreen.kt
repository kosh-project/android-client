package project.kosh.feature.gallery

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import project.kosh.core.auth.PairingState
import project.kosh.core.database.model.MediaWithCryptoDetails
import project.kosh.core.model.UploadStage
import project.kosh.core.network.PingResult
import project.kosh.feature.gallery.model.BatchUploadState
import project.kosh.feature.gallery.ui.GalleryDialogsHost
import project.kosh.feature.gallery.ui.GalleryPreviewTheme
import project.kosh.feature.gallery.ui.GalleryScreenContent
import project.kosh.feature.gallery.ui.GalleryThumbnailProvider
import project.kosh.feature.gallery.ui.PreviewGalleryThumbnailProvider

/**
 * Stateful route orchestrating ViewModel state flows, activity result contracts, hardware
 * camera/media permissions, and modal presentation for the gallery vault, delegating rendering
 * to stateless [GalleryScreenContent].
 */
@Composable
fun GalleryScreen(
    viewModel: GalleryViewModel = hiltViewModel(),
    onLogout: () -> Unit = {},
    onOpenServerConfig: () -> Unit = {}
) {
    val context = LocalContext.current

    val groupedGalleryItems by viewModel.groupedGalleryItems.collectAsStateWithLifecycle()
    val isBatchUploading by viewModel.isBatchUploading.collectAsStateWithLifecycle()
    val batchUploadState by viewModel.batchUploadState.collectAsStateWithLifecycle()
    val activeUploadStagesState = viewModel.activeUploadStages.collectAsStateWithLifecycle()

    val mediaFolders by viewModel.mediaFolders.collectAsStateWithLifecycle()
    val isScanningFolders by viewModel.isScanningFolders.collectAsStateWithLifecycle()
    val showFolderSelectionSheet by viewModel.showFolderSelectionSheet.collectAsStateWithLifecycle()
    val showPermissionRationale by viewModel.showPermissionRationale.collectAsStateWithLifecycle()

    val activeUser by viewModel.activeUser.collectAsStateWithLifecycle()
    val isSessionActive by viewModel.isSessionActive.collectAsStateWithLifecycle()
    val pairingState by viewModel.pairingState.collectAsStateWithLifecycle()
    val activePairingSession by viewModel.activePairingSession.collectAsStateWithLifecycle()
    val pairingSuccessMessage by viewModel.pairingSuccessMessage.collectAsStateWithLifecycle()
    val isSyncing by viewModel.isSyncing.collectAsStateWithLifecycle()
    val isPinging by viewModel.isPinging.collectAsStateWithLifecycle()

    var isSessionExpired by remember(activePairingSession) { mutableStateOf(false) }
    var showLogoutDialog by remember { mutableStateOf(false) }
    var showLinkDeviceBottomSheet by remember { mutableStateOf(false) }
    var showCameraScanner by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.checkAndRestoreSnapshot()
    }

    LaunchedEffect(pairingState) {
        val error = pairingState as? PairingState.Error ?: return@LaunchedEffect
        val err = error.message.lowercase()
        if (err.contains("expire") ||
            err.contains("timed out") ||
            err.contains("404") ||
            err.contains("401")
        ) {
            isSessionExpired = true
        }
    }

    LaunchedEffect(activePairingSession) {
        val session = activePairingSession ?: run {
            isSessionExpired = false
            return@LaunchedEffect
        }
        while (true) {
            val elapsedSec = (System.currentTimeMillis() - session.createdAtEpochMs) / 1000
            if (elapsedSec >= session.expiresInSeconds) {
                isSessionExpired = true
                break
            }
            delay(1_000L)
        }
    }

    val blurRadius by animateDpAsState(
        targetValue = if (isSessionExpired) 16.dp else 0.dp,
        animationSpec = tween(durationMillis = 600),
        label = "galleryMailboxBlur"
    )
    val expiredOverlayAlpha by animateFloatAsState(
        targetValue = if (isSessionExpired) 1f else 0f,
        animationSpec = tween(durationMillis = 600),
        label = "galleryExpiredOverlayAlpha"
    )

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            showCameraScanner = true
        } else {
            Toast.makeText(
                context,
                "Camera permission is required to scan pairing QR code",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val mediaPermissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    val mediaPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (permissions.values.any { it }) {
            viewModel.onPermissionGranted(context.contentResolver)
        } else {
            Toast.makeText(
                context,
                "Media access is required to automatically discover and sync photo folders",
                Toast.LENGTH_SHORT
            ).show()
            viewModel.dismissPermissionRationale()
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.enqueueUploads(context.contentResolver, uris)
        }
    }

    val thumbnailProvider = remember(viewModel, activeUploadStagesState) {
        object : GalleryThumbnailProvider {
            override fun getFromMemoryCache(item: MediaWithCryptoDetails): Bitmap? =
                viewModel.getFromMemoryCache(item)

            override fun hasDiskCache(fileId: String): Boolean = viewModel.hasDiskCache(fileId)

            override fun isInFlight(fileId: String): Boolean = viewModel.isInFlight(fileId)

            override suspend fun loadThumbnail(item: MediaWithCryptoDetails): Bitmap? =
                viewModel.loadThumbnail(item)

            override fun getUploadStage(fileId: String): Flow<UploadStage?> =
                viewModel.getUploadStage(fileId)

            override fun readUploadStage(fileId: String): UploadStage? =
                activeUploadStagesState.value[fileId]
        }
    }

    GalleryScreenContent(
        groupedGalleryItems = groupedGalleryItems,
        isBatchUploading = isBatchUploading,
        batchUploadState = batchUploadState,
        isSyncing = isSyncing,
        activeUser = activeUser,
        isSessionActive = isSessionActive,
        isPinging = isPinging,
        thumbnailProvider = thumbnailProvider,
        onLaunchPhotoPicker = {
            val request = PickVisualMediaRequest(
                ActivityResultContracts.PickVisualMedia.ImageAndVideo
            )
            photoPickerLauncher.launch(request)
        },
        onDismissBatchBar = { viewModel.dismissBatchBar() },
        onRefreshSync = { viewModel.triggerManualSync() },
        onOpenFolderSelection = { viewModel.openFolderSelection() },
        onStartPairing = {
            showLinkDeviceBottomSheet = true
            viewModel.startHostPairing()
        },
        onOpenServerConfig = onOpenServerConfig,
        onPingServer = {
            viewModel.pingServer { result ->
                val msg = when (result) {
                    is PingResult.Success -> "Server online (${result.latencyMs}ms)"
                    is PingResult.Failure -> "Server unreachable (${result.error})"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        },
        onLogoutRequest = { showLogoutDialog = true }
    )

    GalleryDialogsHost(
        showPermissionRationale = showPermissionRationale,
        showFolderSelectionSheet = showFolderSelectionSheet,
        showLogoutDialog = showLogoutDialog,
        showLinkDeviceBottomSheet = showLinkDeviceBottomSheet,
        showCameraScanner = showCameraScanner,
        mediaFolders = mediaFolders,
        isScanningFolders = isScanningFolders,
        thumbnailLoader = viewModel.thumbnailLoader,
        activePairingSession = activePairingSession,
        pairingState = pairingState,
        pairingSuccessMessage = pairingSuccessMessage,
        isSessionExpired = isSessionExpired,
        blurRadius = blurRadius,
        expiredOverlayAlpha = expiredOverlayAlpha,
        contentResolver = context.contentResolver,
        onGrantMediaPermission = { mediaPermissionLauncher.launch(mediaPermissions) },
        onDismissPermissionRationale = { viewModel.dismissPermissionRationale() },
        onSaveFolderSelection = viewModel::saveFolderSelection,
        onDismissFolderSelection = { viewModel.dismissFolderSelection() },
        onConfirmLogout = {
            showLogoutDialog = false
            viewModel.logout()
            onLogout()
        },
        onDismissLogout = { showLogoutDialog = false },
        onRetryPairing = { viewModel.startHostPairing() },
        onScanCameraQr = {
            val hasPermission = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
            if (hasPermission) {
                showCameraScanner = true
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        },
        onFulfillReceiverCode = { code -> viewModel.fulfillReceiverCode(code) },
        onDismissLinkDevice = {
            viewModel.stopHostPairing()
            showLinkDeviceBottomSheet = false
        },
        onDismissCameraScanner = { showCameraScanner = false },
        onCameraQrScanned = { scannedJson -> viewModel.fulfillReceiverQr(scannedJson) }
    )
}

@Preview(name = "Gallery Screen Stateless Preview", showBackground = true)
@Composable
private fun GalleryScreenRoutePreview() {
    GalleryPreviewTheme {
        GalleryScreenContent(
            groupedGalleryItems = emptyList(),
            isBatchUploading = false,
            batchUploadState = BatchUploadState(),
            isSyncing = false,
            activeUser = "alice",
            isSessionActive = true,
            isPinging = false,
            thumbnailProvider = PreviewGalleryThumbnailProvider,
            onLaunchPhotoPicker = {},
            onDismissBatchBar = {},
            onRefreshSync = {},
            onOpenFolderSelection = {},
            onStartPairing = {},
            onOpenServerConfig = {},
            onPingServer = {},
            onLogoutRequest = {}
        )
    }
}
