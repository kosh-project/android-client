package project.kosh.feature.gallery.loader

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.annotation.RequiresApi
import androidx.core.graphics.scale
import java.io.File
import java.nio.ByteBuffer

/**
 * Stateless bitmap and video-frame decoding helpers for [EncryptedThumbnailLoader].
 *
 * Uses [ImageDecoder] with [ImageDecoder.ALLOCATOR_HARDWARE] on API 28+ for square center-cropped
 * hardware bitmaps and falls back to sub-sampled [BitmapFactory] decoding on older devices or JVM
 * test environments.
 */
internal object ThumbnailBitmapDecoder {

    fun decodeHardwareBitmap(file: File, targetPx: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val source = ImageDecoder.createSource(file)
                return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    configureHardwareDownsampleAndCenterCrop(decoder, info, targetPx)
                }
            } catch (_: Throwable) {
                // Fall back to BitmapFactory on devices/tests without ImageDecoder support.
            }
        }
        return decodeFileFallback(file, targetPx)
    }

    fun decodeHardwareBitmap(bytes: ByteArray, targetPx: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    configureHardwareDownsampleAndCenterCrop(decoder, info, targetPx)
                }
            } catch (_: Throwable) {
                // Fall back to BitmapFactory when ImageDecoder fails or runs in unit tests.
            }
        }
        return decodeBytesFallback(bytes, targetPx)
    }

    fun decodeLocalPreview(
        context: Context,
        contentResolver: ContentResolver,
        uri: Uri,
        mimeType: String?,
        targetPx: Int
    ): Bitmap? {
        val resolvedMime = mimeType ?: contentResolver.getType(uri)
        val isVideo = resolvedMime?.startsWith("video/", ignoreCase = true) == true
        return if (isVideo) {
            extractVideoThumbnail(context, contentResolver, uri, targetPx)
        } else {
            decodeLocalImageStream(contentResolver, uri, targetPx)
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun configureHardwareDownsampleAndCenterCrop(
        decoder: ImageDecoder,
        info: ImageDecoder.ImageInfo,
        targetPx: Int
    ) {
        decoder.allocator = ImageDecoder.ALLOCATOR_HARDWARE
        val sourceWidth = info.size.width
        val sourceHeight = info.size.height

        if (sourceWidth > targetPx && sourceHeight > targetPx) {
            val scale = targetPx.toFloat() / minOf(sourceWidth, sourceHeight)
            val scaledWidth = (sourceWidth * scale).toInt().coerceAtLeast(targetPx)
            val scaledHeight = (sourceHeight * scale).toInt().coerceAtLeast(targetPx)
            decoder.setTargetSize(scaledWidth, scaledHeight)

            val cropLeft = (scaledWidth - targetPx) / 2
            val cropTop = (scaledHeight - targetPx) / 2
            decoder.crop = Rect(cropLeft, cropTop, cropLeft + targetPx, cropTop + targetPx)
        }
    }

    private fun decodeFileFallback(file: File, targetPx: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val sampleSize = computeMinSideSampleSize(bounds.outWidth, bounds.outHeight, targetPx)
            val hardwareOptions = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.HARDWARE
                inSampleSize = sampleSize
            }
            BitmapFactory.decodeFile(file.absolutePath, hardwareOptions)
                ?: BitmapFactory.decodeFile(file.absolutePath)
        } catch (_: Exception) {
            try {
                BitmapFactory.decodeFile(file.absolutePath)
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun decodeBytesFallback(bytes: ByteArray, targetPx: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val sampleSize = computeMinSideSampleSize(bounds.outWidth, bounds.outHeight, targetPx)
            val hardwareOptions = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.HARDWARE
                inSampleSize = sampleSize
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, hardwareOptions)
                ?: BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            try {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun decodeLocalImageStream(
        contentResolver: ContentResolver,
        uri: Uri,
        targetSize: Int
    ): Bitmap? {
        return try {
            val sampleSize = calculateMaxSideSampleSize(contentResolver, uri, targetSize)
            val hardwareOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.HARDWARE
            }
            contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, hardwareOptions)
            } ?: contentResolver.openInputStream(uri)?.use { stream ->
                val softwareOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                BitmapFactory.decodeStream(stream, null, softwareOptions)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun extractVideoThumbnail(
        context: Context,
        contentResolver: ContentResolver,
        uri: Uri,
        targetSize: Int
    ): Bitmap? {
        val rawFrame = loadSystemVideoThumbnail(contentResolver, uri, targetSize)
            ?: retrieveFirstVideoFrame(context, contentResolver, uri)
            ?: return null

        val maxDim = maxOf(rawFrame.width, rawFrame.height)
        if (maxDim <= targetSize) return rawFrame

        val scale = targetSize.toFloat() / maxDim
        val dstWidth = (rawFrame.width * scale).toInt().coerceAtLeast(1)
        val dstHeight = (rawFrame.height * scale).toInt().coerceAtLeast(1)
        val scaled = rawFrame.scale(dstWidth, dstHeight)
        if (scaled != rawFrame) {
            rawFrame.recycle()
        }
        return scaled
    }

    private fun loadSystemVideoThumbnail(
        contentResolver: ContentResolver,
        uri: Uri,
        targetSize: Int
    ): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return try {
            contentResolver.loadThumbnail(uri, Size(targetSize, targetSize), null)
        } catch (_: Exception) {
            null
        }
    }

    private fun retrieveFirstVideoFrame(
        context: Context,
        contentResolver: ContentResolver,
        uri: Uri
    ): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            val pfd = try {
                contentResolver.openFileDescriptor(uri, "r")
            } catch (_: Exception) {
                null
            }
            when {
                pfd != null -> pfd.use { descriptor ->
                    retriever.setDataSource(descriptor.fileDescriptor)
                }
                uri.path?.let { path -> File(path).exists() } == true -> {
                    retriever.setDataSource(uri.path)
                }
                else -> retriever.setDataSource(context, uri)
            }
            retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.frameAtTime
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
                // Best-effort native retriever cleanup.
            }
        }
    }

    private fun calculateMaxSideSampleSize(
        contentResolver: ContentResolver,
        uri: Uri,
        targetSize: Int
    ): Int {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return 1
            var sampleSize = 1
            val maxOriginal = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxOriginal / (sampleSize * 2) >= targetSize) {
                sampleSize *= 2
            }
            sampleSize
        } catch (_: Exception) {
            1
        }
    }

    private fun computeMinSideSampleSize(width: Int, height: Int, targetPx: Int): Int {
        if (width <= targetPx || height <= targetPx) return 1
        var sampleSize = 1
        val minDimension = minOf(width, height)
        while (minDimension / (sampleSize * 2) >= targetPx) {
            sampleSize *= 2
        }
        return sampleSize
    }
}
