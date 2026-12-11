package project.kosh.core.database.crdt

import android.content.ContentResolver
import android.media.ExifInterface
import android.net.Uri
import project.kosh.core.model.ExifMetadata
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Extracts EXIF camera settings, GPS coordinates, and capture timestamps from media streams.
 */
internal object MediaExifParser {

    private const val EXIF_DATE_PATTERN = "yyyy:MM:dd HH:mm:ss"

    fun parseFromBytes(
        bytes: ByteArray,
        defaultCapturedAt: Long,
        customCapturedAt: Long?,
        customExif: ExifMetadata?
    ): Pair<Long, ExifMetadata> {
        val exifInterface = runCatching { ExifInterface(ByteArrayInputStream(bytes)) }.getOrNull()
        return parse(exifInterface, defaultCapturedAt, customCapturedAt, customExif)
    }

    fun parseFromUri(
        contentResolver: ContentResolver,
        uri: Uri,
        defaultCapturedAt: Long,
        customCapturedAt: Long?,
        customExif: ExifMetadata?
    ): Pair<Long, ExifMetadata> {
        val exifInterface = openExifFromUri(contentResolver, uri)
        return parse(exifInterface, defaultCapturedAt, customCapturedAt, customExif)
    }

    private fun openExifFromUri(
        contentResolver: ContentResolver,
        uri: Uri
    ): ExifInterface? = try {
        val fromDescriptor = runCatching {
            contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                ExifInterface(descriptor.fileDescriptor)
            }
        }.getOrNull()
        fromDescriptor ?: contentResolver.openInputStream(uri)?.use(::ExifInterface)
    } catch (_: Exception) {
        null
    }

    private fun parse(
        exifInterface: ExifInterface?,
        defaultCapturedAt: Long,
        customCapturedAt: Long?,
        customExif: ExifMetadata?
    ): Pair<Long, ExifMetadata> {
        if (exifInterface == null) {
            return Pair(defaultCapturedAt, customExif ?: ExifMetadata())
        }

        val capturedAt = if (customCapturedAt == null) {
            parseCapturedTimestamp(exifInterface) ?: defaultCapturedAt
        } else {
            defaultCapturedAt
        }

        if (customExif != null) return Pair(capturedAt, customExif)

        val latLong = FloatArray(2)
        val hasLatLong = exifInterface.getLatLong(latLong)
        val exif = ExifMetadata(
            deviceMake = exifInterface.getAttribute(ExifInterface.TAG_MAKE),
            deviceModel = exifInterface.getAttribute(ExifInterface.TAG_MODEL),
            lensModel = null,
            focalLength = exifInterface
                .getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).takeIf { it > 0 },
            aperture = exifInterface
                .getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0 },
            iso = exifInterface
                .getAttributeInt(ExifInterface.TAG_ISO_SPEED_RATINGS, 0).takeIf { it > 0 },
            exposureTime = exifInterface
                .getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 },
            latitude = if (hasLatLong) latLong[0].toDouble() else null,
            longitude = if (hasLatLong) latLong[1].toDouble() else null,
            altitude = exifInterface.getAltitude(0.0).takeIf { it != 0.0 }
        )
        return Pair(capturedAt, exif)
    }

    private fun parseCapturedTimestamp(exifInterface: ExifInterface): Long? {
        val dateStr = exifInterface.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            ?: exifInterface.getAttribute(ExifInterface.TAG_DATETIME)
            ?: return null
        return runCatching {
            SimpleDateFormat(EXIF_DATE_PATTERN, Locale.US).parse(dateStr)?.time
        }.getOrNull()
    }
}
