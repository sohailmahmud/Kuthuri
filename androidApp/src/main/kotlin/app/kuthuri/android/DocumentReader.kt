package app.kuthuri.android

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import app.kuthuri.transfers.UploadSource
import java.io.FileNotFoundException
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Source
import okio.source

/** Reads what is known about a document the user chose. */
class DocumentReader(private val context: Context) {
    suspend fun describe(uri: Uri): UploadSource = withContext(Dispatchers.IO) {
        var name: String? = null
        var modified: Long? = null
        var size = 0L
        // No projection: providers may reject columns they do not know.
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = cursor.getString(it) }
                cursor.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cursor.isNull(it) }?.let { size = cursor.getLong(it) }
                cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    .takeIf { it >= 0 && !cursor.isNull(it) }?.let { modified = cursor.getLong(it) }
            }
        }
        UploadSource(
            name = name ?: uri.lastPathSegment ?: "file",
            mimeType = context.contentResolver.getType(uri) ?: "application/octet-stream",
            modifiedAt = modified?.takeIf { it > 0 }?.let(Instant::fromEpochMilliseconds),
            sizeBytes = size,
            open = { open(uri) },
        )
    }

    private fun open(uri: Uri): Source = try {
        context.contentResolver.openInputStream(uri)?.source() ?: throw FileNotFoundException()
    } catch (_: SecurityException) {
        throw FileNotFoundException("Access was withdrawn")
    }
}
