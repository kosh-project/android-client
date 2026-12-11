package project.kosh.feature.gallery

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import project.kosh.core.database.model.MediaWithCryptoDetails
import project.kosh.feature.gallery.model.GalleryDateGroup
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Stateless timeline grouping and ContentResolver metadata lookup helpers for [GalleryViewModel].
 */
internal object GalleryUriMetadata {

    fun computeDateGroups(items: List<MediaWithCryptoDetails>): List<GalleryDateGroup> {
        if (items.isEmpty()) return emptyList()
        val zoneId = ZoneId.systemDefault()
        val today = LocalDate.now(zoneId)
        val yesterday = today.minusDays(1)
        val sameYearFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
        val diffYearFormatter = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault())

        val groupedByDate = linkedMapOf<LocalDate, MutableList<MediaWithCryptoDetails>>()
        for (item in items) {
            val timestampMs =
                if (item.asset.capturedAt > 0) item.asset.capturedAt else item.asset.createdAt
            val localDate = Instant.ofEpochMilli(timestampMs).atZone(zoneId).toLocalDate()
            groupedByDate.getOrPut(localDate) { mutableListOf() }.add(item)
        }

        return groupedByDate.map { (date, groupItems) ->
            val title = when {
                date.isEqual(today) -> "Today"
                date.isEqual(yesterday) -> "Yesterday"
                date.year == today.year -> sameYearFormatter.format(date)
                else -> diffYearFormatter.format(date)
            }
            GalleryDateGroup(key = date.toString(), title = title, items = groupItems)
        }
    }

    fun queryNameAndSize(resolver: ContentResolver, uri: Uri): Pair<String?, Long> {
        var displayName: String? = null
        var sizeBytes = 0L

        try {
            val projection = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            resolver.query(uri, projection, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst()) {
                    if (nameIndex != -1) displayName = cursor.getString(nameIndex)
                    if (sizeIndex != -1) sizeBytes = cursor.getLong(sizeIndex)
                }
            }
        } catch (_: Exception) {
            // Fall through to descriptor / file inspection.
        }

        if (sizeBytes <= 0L) {
            try {
                resolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                    if (descriptor.statSize > 0L) sizeBytes = descriptor.statSize
                }
            } catch (_: Exception) {
                // Fall through to path inspection.
            }
        }

        val uriPath = uri.path
        if (sizeBytes <= 0L && uriPath != null) {
            try {
                val localFile = File(uriPath)
                if (localFile.exists() && localFile.length() > 0L) {
                    sizeBytes = localFile.length()
                }
            } catch (_: Exception) {
                // Size remains 0L; upload pipeline calculates exact size during encryption.
            }
        }

        return displayName to sizeBytes
    }
}
