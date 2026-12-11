package project.kosh.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Wire-level JSON response envelope returned by the Content-Addressable Storage (CAS)
 * binary upload endpoint (`POST /api/v1/upload/{tag}`).
 *
 * **Backend Envelope Semantics:**
 * The Kosh Rust/Axum backend uses an untagged envelope pattern for upload results. Under certain
 * failure conditions (such as SQLite row insertion errors or disk persistence commit issues),
 * the server may still respond with HTTP 200 OK while returning an error message in the payload:
 * - Success envelope: `{"file_name": "...", "hash": "<blake3_hex_64_chars>"}`
 * - Failure envelope: `{"file_name": "...", "error": "Description of storage error"}`
 *
 * Consequently, callers must not rely solely on HTTP 200 status codes. Instead, inspect the
 * computed [isSuccess] property to confirm that the asset was committed and indexed.
 *
 * @property fileName Synthetic or original file identifier echoed by server (`X-File-Name`).
 * @property hash 64-character hex BLAKE3 content hash of the stored asset on successful commit.
 * @property error Error description populated if ingestion failed.
 */
@Serializable
data class UploadResponse(
    @SerialName("file_name")
    val fileName: String,
    val hash: String? = null,
    val error: String? = null
) {
    /**
     * Determines whether the upload transaction succeeded.
     *
     * Returns `true` if a non-blank BLAKE3 content [hash] was assigned and [error] is blank.
     */
    val isSuccess: Boolean get() = !hash.isNullOrBlank() && error.isNullOrBlank()
}
