package project.kosh.core.database.crdt

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import project.kosh.core.model.ExifMetadata
import java.io.File

internal data class ParsedMediaMetadata(
    val width: Int?,
    val height: Int?,
    val exif: ExifMetadata,
    val capturedAt: Long,
    val durationMs: Long? = null
)

/**
 * Extracts dimensions, video duration, file size, and EXIF attributes from in-memory
 * media bytes or Android content URIs without buffering full video streams on the heap.
 */
internal object MediaMetadataExtractor {

    fun extractFromBytes(
        bytes: ByteArray,
        customCapturedAt: Long?,
        customExif: ExifMetadata?
    ): ParsedMediaMetadata {
        val (width, height) = probeImageBoundsFromBytes(bytes)
        val defaultCapturedAt = customCapturedAt ?: System.currentTimeMillis()
        val (capturedAt, exif) = MediaExifParser.parseFromBytes(
            bytes = bytes,
            defaultCapturedAt = defaultCapturedAt,
            customCapturedAt = customCapturedAt,
            customExif = customExif
        )
        return ParsedMediaMetadata(width, height, exif, capturedAt)
    }

    fun extractFromUri(
        contentResolver: ContentResolver,
        context: Context?,
        uri: Uri,
        mediaType: String,
        customCapturedAt: Long?,
        customExif: ExifMetadata? = null
    ): ParsedMediaMetadata {
        var width: Int? = null
        var height: Int? = null
        var durationMs: Long? = null

        if (mediaType.startsWith("image/", ignoreCase = true)) {
            val (w, h) = probeImageBoundsFromUri(contentResolver, uri)
            width = w
            height = h
        } else if (mediaType.startsWith("video/", ignoreCase = true)) {
            val videoMeta = extractVideoMetadata(contentResolver, uri)
            width = videoMeta.first
            height = videoMeta.second
            durationMs = videoMeta.third
        }

        val defaultCapturedAt = customCapturedAt ?: System.currentTimeMillis()
        val (capturedAt, exif) = MediaExifParser.parseFromUri(
            contentResolver = contentResolver,
            uri = uri,
            defaultCapturedAt = defaultCapturedAt,
            customCapturedAt = customCapturedAt,
            customExif = customExif
        )

        return ParsedMediaMetadata(width, height, exif, capturedAt, durationMs)
    }

    fun resolveFileSize(contentResolver: ContentResolver, uri: Uri): Long {
        var size = -1L
        runCatching {
            contentResolver.query(uri, null, null, null)?.use { cursor ->
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIdx != -1 && cursor.moveToFirst()) {
                    val queried = cursor.getLong(sizeIdx)
                    if (queried >= 0L) size = queried
                }
            }
        }
        if (size <= 0L) {
            runCatching {
                contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                    if (descriptor.statSize >= 0L) size = descriptor.statSize
                }
            }
        }
        if (size <= 0L) {
            val filePath = uri.path
            if (!filePath.isNullOrBlank()) {
                runCatching {
                    val file = File(filePath)
                    if (file.exists() && file.length() >= 0L) size = file.length()
                }
            }
        }
        return size
    }

    fun decodeSampledBitmapFromUri(
        contentResolver: ContentResolver,
        uri: Uri,
        maxDimension: Int
    ): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        val origWidth = bounds.outWidth
        val origHeight = bounds.outHeight
        if (origWidth <= 0 || origHeight <= 0) {
            null
        } else {
            val sampleSize = computeInSampleSize(origWidth, origHeight, maxDimension)
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOptions)
            }
        }
    } catch (_: Exception) {
        null
    }

    fun extractVideoFrameFromUri(
        contentResolver: ContentResolver,
        context: Context?,
        uri: Uri
    ): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            val configured = configureRetrieverForUri(retriever, contentResolver, context, uri)
            if (!configured) return null
            extractBestVideoFrame(retriever)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun extractBestVideoFrame(retriever: MediaMetadataRetriever): Bitmap? =
        retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST)
            ?: retriever.getFrameAtTime(500_000L, MediaMetadataRetriever.OPTION_CLOSEST)
            ?: retriever.getFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST)
            ?: retriever.frameAtTime

    private fun configureRetrieverForUri(
        retriever: MediaMetadataRetriever,
        contentResolver: ContentResolver,
        context: Context?,
        uri: Uri
    ): Boolean {
        val pfd = runCatching { contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (pfd != null) {
            pfd.use { descriptor ->
                try {
                    if (descriptor.statSize > 0) {
                        retriever.setDataSource(descriptor.fileDescriptor, 0, descriptor.statSize)
                    } else {
                        retriever.setDataSource(descriptor.fileDescriptor)
                    }
                } catch (_: Exception) {
                    retriever.setDataSource(descriptor.fileDescriptor)
                }
            }
            return true
        }
        val filePath = uri.path
        if (!filePath.isNullOrBlank() && File(filePath).exists()) {
            retriever.setDataSource(filePath)
            return true
        }
        if (context != null) {
            retriever.setDataSource(context, uri)
            return true
        }
        return false
    }

    private fun extractVideoMetadata(
        contentResolver: ContentResolver,
        uri: Uri
    ): Triple<Int?, Int?, Long?> {
        var width: Int? = null
        var height: Int? = null
        var durationMs: Long? = null
        val retriever = MediaMetadataRetriever()
        try {
            val configured = configureRetrieverForUri(retriever, contentResolver, null, uri)
            if (configured) {
                width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull()?.takeIf { it > 0 }
                height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull()?.takeIf { it > 0 }
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()?.takeIf { it > 0 }
            }
        } catch (_: Exception) {
            // Fall back to null dimensions if container metadata is unreadable.
        } finally {
            runCatching { retriever.release() }
        }
        return Triple(width, height, durationMs)
    }

    private fun probeImageBoundsFromBytes(bytes: ByteArray): Pair<Int?, Int?> {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val w = bounds.outWidth.takeIf { it > 0 }
            val h = bounds.outHeight.takeIf { it > 0 }
            Pair(w, h)
        } catch (_: Exception) {
            Pair(null, null)
        }
    }

    private fun probeImageBoundsFromUri(
        contentResolver: ContentResolver,
        uri: Uri
    ): Pair<Int?, Int?> {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            val w = bounds.outWidth.takeIf { it > 0 }
            val h = bounds.outHeight.takeIf { it > 0 }
            Pair(w, h)
        } catch (_: Exception) {
            Pair(null, null)
        }
    }

    private fun computeInSampleSize(
        origWidth: Int,
        origHeight: Int,
        maxDimension: Int
    ): Int {
        var inSampleSize = 1
        val maxOriginal = maxOf(origWidth, origHeight)
        while (maxOriginal / (inSampleSize * 2) >= maxDimension) {
            inSampleSize *= 2
        }
        return inSampleSize
    }
}
