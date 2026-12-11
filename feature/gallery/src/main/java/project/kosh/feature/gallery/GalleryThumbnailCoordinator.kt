package project.kosh.feature.gallery

import android.graphics.Bitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import project.kosh.core.auth.AuthRepository
import project.kosh.core.database.model.MediaWithCryptoDetails
import project.kosh.feature.gallery.loader.EncryptedThumbnailLoader

/**
 * Handles background thumbnail pre-fetching, in-flight local URI preview decoding, and memory
 * cache lookup for [GalleryViewModel].
 */
internal class GalleryThumbnailCoordinator(
    private val scope: CoroutineScope,
    private val ioDispatcherProvider: () -> CoroutineDispatcher,
    private val authRepository: AuthRepository,
    private val thumbnailLoader: EncryptedThumbnailLoader,
    private val galleryItems: StateFlow<List<MediaWithCryptoDetails>>,
    private val inFlightUploads: StateFlow<Map<String, InFlightUploadItem>>
) {
    private var prefetchJob: Job? = null

    fun getFromMemoryCache(item: MediaWithCryptoDetails): Bitmap? {
        val fileId = item.asset.fileId
        thumbnailLoader.getFromMemoryCache(fileId)?.let { return it }
        val inFlight = inFlightUploads.value[fileId]
        return inFlight?.let { thumbnailLoader.getFromMemoryCache(it.uri.toString()) }
    }

    fun startThumbnailPrefetch() {
        if (prefetchJob?.isActive == true) return
        prefetchJob = scope.launch(ioDispatcherProvider()) {
            galleryItems.collect { items ->
                val masterKey = authRepository.getVaultKey() ?: return@collect
                if (masterKey.isClosed) return@collect

                val candidates = items.filter { item ->
                    !thumbnailLoader.hasDiskCache(item.asset.fileId) &&
                        (item.cryptoMapping?.thumbnailCiphertextHash != null ||
                            item.asset.thumbnailHash != null)
                }
                for (item in candidates) {
                    if (!isActive) break
                    if (thumbnailLoader.hasDiskCache(item.asset.fileId)) continue
                    try {
                        thumbnailLoader.loadThumbnail(item, masterKey)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Prefetch is best-effort; visible tiles retry on demand.
                    }
                }
            }
        }
    }

    suspend fun loadThumbnail(item: MediaWithCryptoDetails, targetPx: Int = 256): Bitmap? {
        val inFlight = inFlightUploads.value[item.asset.fileId]
        if (inFlight != null) {
            val localBitmap = withContext(ioDispatcherProvider()) {
                thumbnailLoader.loadLocalThumbnail(
                    contentResolver = inFlight.contentResolver,
                    uri = inFlight.uri,
                    fileId = item.asset.fileId,
                    mimeType = inFlight.mimeType,
                    targetPx = targetPx
                )
            }
            if (localBitmap != null) return localBitmap
        }
        return thumbnailLoader.loadThumbnail(item, authRepository.getVaultKey(), targetPx)
    }
}
