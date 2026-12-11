package project.kosh.feature.gallery.loader

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import project.kosh.core.crypto.AesGcmEnvelope
import project.kosh.core.crypto.MasterVaultKey
import project.kosh.core.database.UserDataPurgeCoordinator
import project.kosh.core.database.model.MediaWithCryptoDetails
import project.kosh.core.model.NetworkResult
import project.kosh.core.network.AssetClient
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Three-tier Zero-Knowledge thumbnail cache and on-demand AES-256-GCM decryption engine:
 * 1. **L1 memory ([LruCache]):** 32 MiB hardware-bitmap cache for smooth grid scrolling.
 * 2. **L2 disk cache:** Decrypted WebP files under `cacheDir/kosh_thumbnails`.
 * 3. **Remote CAS fallback:** Downloads encrypted thumbnail blobs via [AssetClient], unwraps the
 *    thumbnail DEK under [MasterVaultKey], and decrypts + caches on the client.
 */
@Singleton
class EncryptedThumbnailLoader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val assetClient: AssetClient,
    private val purgeCoordinator: UserDataPurgeCoordinator? = null
) {
    internal val memoryCache = object : LruCache<String, Bitmap>(MAX_MEMORY_BYTES) {
        override fun sizeOf(key: String, bitmap: Bitmap): Int {
            val bytes = try {
                bitmap.allocationByteCount
            } catch (_: Exception) {
                bitmap.byteCount
            }
            return if (bytes > 0) bytes else DEFAULT_BITMAP_ESTIMATE_BYTES
        }
    }

    internal val diskCacheDir = File(context.cacheDir, "kosh_thumbnails").apply { mkdirs() }
    private val downloadSemaphore = Semaphore(MAX_CONCURRENT_DOWNLOADS)
    private val decodeSemaphore = Semaphore(MAX_CONCURRENT_DECODES)

    init {
        purgeCoordinator?.registerListener {
            clearMemoryCache()
            clearDiskCache()
        }
    }

    internal fun ensureDiskCacheDir(): File {
        if (!diskCacheDir.exists()) {
            diskCacheDir.mkdirs()
        }
        return diskCacheDir
    }

    fun getFromMemoryCache(key: String): Bitmap? = memoryCache.get(key)

    fun hasDiskCache(fileId: String): Boolean {
        val diskFile = File(ensureDiskCacheDir(), "$fileId.webp")
        return diskFile.exists() && diskFile.length() > 0
    }

    /**
     * Persists decrypted WebP [plaintextBytes] into both L2 disk and L1 memory caches.
     */
    fun cacheDecryptedThumbnail(
        fileId: String,
        plaintextBytes: ByteArray,
        targetPx: Int = DEFAULT_TARGET_PX
    ): Bitmap? {
        val diskFile = File(ensureDiskCacheDir(), "$fileId.webp")
        if (!diskFile.exists() || diskFile.length() == 0L) {
            try {
                diskFile.writeBytes(plaintextBytes)
            } catch (_: Exception) {
                // Non-fatal: still decode into L1 memory cache below.
            }
        }
        val bitmap = ThumbnailBitmapDecoder.decodeHardwareBitmap(plaintextBytes, targetPx)
            ?: ThumbnailBitmapDecoder.decodeHardwareBitmap(diskFile, targetPx)
        if (bitmap != null) {
            memoryCache.put(fileId, bitmap)
        }
        return bitmap
    }

    /**
     * Decodes and caches a local preview bitmap for an in-flight upload item.
     */
    suspend fun loadLocalThumbnail(
        contentResolver: ContentResolver,
        uri: Uri,
        fileId: String? = null,
        mimeType: String? = null,
        targetPx: Int = DEFAULT_TARGET_PX
    ): Bitmap? = withContext(Dispatchers.IO) {
        val cacheKey = fileId ?: uri.toString()
        memoryCache.get(cacheKey)?.let { return@withContext it }

        decodeSemaphore.withPermit {
            memoryCache.get(cacheKey)?.let { return@withPermit it }
            ThumbnailBitmapDecoder.decodeLocalPreview(
                context = context,
                contentResolver = contentResolver,
                uri = uri,
                mimeType = mimeType,
                targetPx = targetPx
            )?.also { memoryCache.put(cacheKey, it) }
        }
    }

    /**
     * Synchronously decodes and caches a small preview bitmap keyed by URI string.
     */
    fun loadLocalUriPreview(
        contentResolver: ContentResolver,
        uri: Uri,
        targetSize: Int = DEFAULT_LOCAL_PREVIEW_PX,
        mimeType: String? = null
    ): Bitmap? {
        val cacheKey = uri.toString()
        memoryCache.get(cacheKey)?.let { return it }

        return ThumbnailBitmapDecoder.decodeLocalPreview(
            context = context,
            contentResolver = contentResolver,
            uri = uri,
            mimeType = mimeType,
            targetPx = targetSize
        )?.also { memoryCache.put(cacheKey, it) }
    }

    /**
     * Resolves and decodes a thumbnail preview for [item] from L1 memory, L2 disk, or remote CAS.
     */
    suspend fun loadThumbnail(
        item: MediaWithCryptoDetails,
        masterKey: MasterVaultKey?,
        targetPx: Int = DEFAULT_TARGET_PX
    ): Bitmap? = withContext(Dispatchers.IO) {
        val fileId = item.asset.fileId
        memoryCache.get(fileId)?.let { return@withContext it }

        decodeFromDiskCache(fileId, targetPx)?.let { return@withContext it }

        val thumbHash = item.cryptoMapping?.thumbnailCiphertextHash
            ?: item.asset.thumbnailHash
            ?: return@withContext null
        val wrappedDek = item.cryptoMapping?.wrappedThumbnailDek
            ?: item.cryptoMapping?.wrappedDek
            ?: return@withContext null
        if (masterKey == null) return@withContext null

        downloadSemaphore.withPermit {
            memoryCache.get(fileId)?.let { return@withPermit it }
            decodeFromDiskCache(fileId, targetPx)?.let { return@withPermit it }

            fetchDecryptAndCacheRemoteThumbnail(
                fileId = fileId,
                thumbHash = thumbHash,
                wrappedDek = wrappedDek,
                masterKey = masterKey,
                targetPx = targetPx
            )
        }
    }

    fun clearMemoryCache() {
        memoryCache.evictAll()
    }

    fun clearDiskCache() {
        ensureDiskCacheDir().listFiles()?.forEach { it.delete() }
    }

    private suspend fun decodeFromDiskCache(fileId: String, targetPx: Int): Bitmap? {
        val diskFile = File(ensureDiskCacheDir(), "$fileId.webp")
        if (!diskFile.exists() || diskFile.length() == 0L) return null

        return decodeSemaphore.withPermit {
            memoryCache.get(fileId)?.let { return@withPermit it }
            withContext(Dispatchers.Default) {
                try {
                    ThumbnailBitmapDecoder.decodeHardwareBitmap(diskFile, targetPx)?.also {
                        memoryCache.put(fileId, it)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    diskFile.delete()
                    null
                }
            }
        }
    }

    private suspend fun fetchDecryptAndCacheRemoteThumbnail(
        fileId: String,
        thumbHash: String,
        wrappedDek: String,
        masterKey: MasterVaultKey,
        targetPx: Int
    ): Bitmap? {
        val diskFile = File(ensureDiskCacheDir(), "$fileId.webp")
        var attempts = 0
        while (attempts < MAX_DOWNLOAD_ATTEMPTS) {
            attempts++
            val tempFile = File.createTempFile("thumb_dl_", ".bin", context.cacheDir)
            try {
                when (val result = assetClient.downloadAsset(thumbHash, tempFile)) {
                    is NetworkResult.Success -> {
                        return decryptRemoteBlob(
                            fileId = fileId,
                            downloadedFile = result.data,
                            diskFile = diskFile,
                            wrappedDek = wrappedDek,
                            masterKey = masterKey,
                            targetPx = targetPx
                        )
                    }
                    is NetworkResult.Http.RateLimited -> {
                        val waitMs = result.retryAfterSeconds
                            ?.coerceAtLeast(1)
                            ?.times(1000L)
                            ?: DEFAULT_RATE_LIMIT_RETRY_MS
                        delay(waitMs)
                    }
                    else -> return null
                }
            } finally {
                tempFile.delete()
            }
        }
        return null
    }

    private suspend fun decryptRemoteBlob(
        fileId: String,
        downloadedFile: File,
        diskFile: File,
        wrappedDek: String,
        masterKey: MasterVaultKey,
        targetPx: Int
    ): Bitmap? {
        return try {
            val encryptedBytes = downloadedFile.readBytes()
            val bitmap = withContext(Dispatchers.Default) {
                val rawDek = AesGcmEnvelope.unwrapKey(wrappedDek, masterKey.keyBytes)
                val plaintextWebp = try {
                    AesGcmEnvelope.decrypt(encryptedBytes, rawDek)
                } finally {
                    rawDek.fill(0)
                }
                withContext(Dispatchers.IO) {
                    try {
                        ensureDiskCacheDir()
                        diskFile.writeBytes(plaintextWebp)
                    } catch (_: Exception) {
                        // Non-fatal disk cache write failure.
                    }
                }
                decodeSemaphore.withPermit {
                    ThumbnailBitmapDecoder.decodeHardwareBitmap(plaintextWebp, targetPx)
                        ?: ThumbnailBitmapDecoder.decodeHardwareBitmap(diskFile, targetPx)
                }
            }
            bitmap?.also { memoryCache.put(fileId, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        const val MAX_MEMORY_BYTES = 32 * 1024 * 1024
        const val DEFAULT_BITMAP_ESTIMATE_BYTES = 512 * 512 * 4
        const val DEFAULT_TARGET_PX = 256
        const val DEFAULT_LOCAL_PREVIEW_PX = 180
        const val MAX_CONCURRENT_DOWNLOADS = 4
        const val MAX_CONCURRENT_DECODES = 4
        const val MAX_DOWNLOAD_ATTEMPTS = 3
        const val DEFAULT_RATE_LIMIT_RETRY_MS = 70L
    }
}
