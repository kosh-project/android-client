package project.kosh.core.database.crdt

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import project.kosh.core.crypto.ThumbnailGenerator
import java.io.File

/**
 * Generates WebP preview thumbnails for images and videos, writes them to the local
 * `kosh_thumbnails` cache directory, and provides a deterministic dark-gray fallback
 * for unreadable video containers so remote peers never stall waiting for previews.
 */
internal object MediaThumbnailPreparer {

    private const val THUMBNAIL_CACHE_DIR = "kosh_thumbnails"
    private const val THUMBNAIL_MAX_PX = 512

    fun prepareFromBytes(
        bytes: ByteArray,
        mediaType: String,
        customThumbnailBytes: ByteArray?,
        fileId: String,
        context: Context?
    ): ByteArray? {
        val thumbnailBytes = try {
            when {
                customThumbnailBytes != null -> customThumbnailBytes
                mediaType.startsWith("image/", ignoreCase = true) ->
                    ThumbnailGenerator.generateThumbnail(bytes)
                mediaType.startsWith("video/", ignoreCase = true) ->
                    extractVideoThumbnailFromBytes(bytes, context)
                        ?: createFallbackVideoThumbnail()
                else -> null
            }
        } catch (_: Exception) {
            if (mediaType.startsWith("video/", ignoreCase = true)) {
                runCatching { createFallbackVideoThumbnail() }.getOrNull()
            } else {
                null
            }
        }

        cacheThumbnailLocally(context, fileId, thumbnailBytes)
        return thumbnailBytes
    }

    fun prepareFromUri(
        contentResolver: ContentResolver,
        context: Context?,
        uri: Uri,
        mediaType: String,
        fileId: String
    ): ByteArray? {
        val thumbnailBytes = try {
            when {
                mediaType.startsWith("video/", ignoreCase = true) ->
                    extractVideoThumbnailFromUri(contentResolver, context, uri)
                        ?: createFallbackVideoThumbnail()
                mediaType.startsWith("image/", ignoreCase = true) ->
                    extractImageThumbnailFromUri(contentResolver, uri)
                else -> null
            }
        } catch (_: Exception) {
            null
        }

        cacheThumbnailLocally(context, fileId, thumbnailBytes)
        return thumbnailBytes
    }

    private fun extractImageThumbnailFromUri(
        contentResolver: ContentResolver,
        uri: Uri
    ): ByteArray? {
        val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                contentResolver.loadThumbnail(uri, Size(THUMBNAIL_MAX_PX, THUMBNAIL_MAX_PX), null)
            }.getOrNull() ?: MediaMetadataExtractor.decodeSampledBitmapFromUri(
                contentResolver,
                uri,
                THUMBNAIL_MAX_PX
            )
        } else {
            MediaMetadataExtractor.decodeSampledBitmapFromUri(
                contentResolver,
                uri,
                THUMBNAIL_MAX_PX
            )
        } ?: return null

        return compressAndRecycle(bitmap)
    }

    private fun extractVideoThumbnailFromUri(
        contentResolver: ContentResolver,
        context: Context?,
        uri: Uri
    ): ByteArray? {
        val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                contentResolver.loadThumbnail(uri, Size(THUMBNAIL_MAX_PX, THUMBNAIL_MAX_PX), null)
            }.getOrNull()
                ?: MediaMetadataExtractor.extractVideoFrameFromUri(contentResolver, context, uri)
        } else {
            MediaMetadataExtractor.extractVideoFrameFromUri(contentResolver, context, uri)
        } ?: return null

        return compressAndRecycle(bitmap)
    }

    private fun extractVideoThumbnailFromBytes(bytes: ByteArray, context: Context?): ByteArray? {
        var tempFile: File? = null
        val retriever = MediaMetadataRetriever()
        return try {
            tempFile = File.createTempFile("kosh_vid_thumb_", ".mp4", context?.cacheDir)
            tempFile.writeBytes(bytes)
            retriever.setDataSource(tempFile.absolutePath)
            val bitmap = MediaMetadataExtractor.extractBestVideoFrame(retriever) ?: return null
            compressAndRecycle(bitmap)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
            tempFile?.delete()
        }
    }

    private fun createFallbackVideoThumbnail(): ByteArray {
        val fallbackBitmap = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.DKGRAY)
        }
        return compressAndRecycle(fallbackBitmap)
    }

    private fun compressAndRecycle(bitmap: Bitmap): ByteArray = try {
        ThumbnailGenerator.compressBitmap(bitmap)
    } finally {
        bitmap.recycle()
    }

    private fun cacheThumbnailLocally(
        context: Context?,
        fileId: String,
        thumbnailBytes: ByteArray?
    ) {
        if (thumbnailBytes == null || context == null) return
        runCatching {
            val thumbDir = File(context.cacheDir, THUMBNAIL_CACHE_DIR).apply { mkdirs() }
            File(thumbDir, "$fileId.webp").writeBytes(thumbnailBytes)
        }
    }
}
