package project.kosh.feature.auth.ui

import androidx.camera.core.ImageProxy
import com.google.zxing.PlanarYUVLuminanceSource
import project.kosh.feature.auth.QrCodeDecoder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Extracts the CameraX luminance Y-plane into a ZXing [PlanarYUVLuminanceSource] and decodes
 * standard or terminal-inverted QR codes.
 */
internal fun analyzeQrFrame(
    imageProxy: ImageProxy,
    hasScanned: AtomicBoolean,
    onSuccess: (rawBytes: ByteArray?, rawValue: String?) -> Unit
) {
    try {
        if (hasScanned.get()) return

        val yPlane = imageProxy.planes[0]
        val buffer = yPlane.buffer
        buffer.rewind()
        val width = imageProxy.width
        val height = imageProxy.height
        val rowStride = yPlane.rowStride
        val pixelStride = yPlane.pixelStride

        val source = if (pixelStride == 1) {
            val yBytes = ByteArray(buffer.remaining())
            buffer.get(yBytes)
            PlanarYUVLuminanceSource(yBytes, rowStride, height, 0, 0, width, height, false)
        } else {
            val yBytes = ByteArray(width * height)
            val rowBuffer = ByteArray(rowStride)
            var outOffset = 0
            for (y in 0 until height) {
                val length = minOf(buffer.remaining(), rowStride)
                buffer.get(rowBuffer, 0, length)
                for (x in 0 until width) {
                    val srcIndex = x * pixelStride
                    if (srcIndex < length) {
                        yBytes[outOffset + x] = rowBuffer[srcIndex]
                    }
                }
                outOffset += width
            }
            PlanarYUVLuminanceSource(yBytes, width, height, 0, 0, width, height, false)
        }

        val result = QrCodeDecoder.decode(source) ?: return
        if (hasScanned.compareAndSet(false, true)) {
            onSuccess(QrCodeDecoder.extractPayloadBytes(result), result.text)
        }
    } catch (_: Exception) {
        // Suppress per-frame decode failures so the next camera frame can succeed cleanly.
    } finally {
        imageProxy.close()
    }
}
