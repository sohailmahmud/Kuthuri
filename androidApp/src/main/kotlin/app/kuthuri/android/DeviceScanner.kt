package app.kuthuri.android

import android.Manifest.permission.ACCESS_MEDIA_LOCATION
import android.Manifest.permission.READ_EXTERNAL_STORAGE
import android.Manifest.permission.READ_MEDIA_IMAGES
import android.Manifest.permission.READ_MEDIA_VIDEO
import android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import app.kuthuri.domain.BackupSource
import app.kuthuri.domain.SourceKind
import app.kuthuri.imports.ChannelFileHandle
import app.kuthuri.imports.ExportReader
import app.kuthuri.imports.ZipArchive
import app.kuthuri.transfers.SourceFile
import app.kuthuri.transfers.SourceScanner
import app.kuthuri.transfers.SourceUnavailableException
import java.io.FileNotFoundException
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.IOException
import okio.Source
import okio.source

enum class PhotoAccess {
    NONE,

    /** Android 14 and later let the user share only some photos. The others are invisible to the app. */
    SELECTED,
    ALL,
}

private fun Context.has(permission: String) = checkSelfPermission(permission) == PERMISSION_GRANTED

fun Context.photoAccess(): PhotoAccess = when {
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ->
        if (has(READ_EXTERNAL_STORAGE)) PhotoAccess.ALL else PhotoAccess.NONE
    has(READ_MEDIA_IMAGES) && has(READ_MEDIA_VIDEO) -> PhotoAccess.ALL
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && has(READ_MEDIA_VISUAL_USER_SELECTED) ->
        PhotoAccess.SELECTED
    else -> PhotoAccess.NONE
}

/** Without this Android removes the place a photo was taken from the copy it hands out. */
fun Context.hasPhotoLocations() = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || has(ACCESS_MEDIA_LOCATION)

val photoPermissions: Array<String> = buildList {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(READ_MEDIA_IMAGES)
        add(READ_MEDIA_VIDEO)
    } else {
        add(READ_EXTERNAL_STORAGE)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) add(READ_MEDIA_VISUAL_USER_SELECTED)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(ACCESS_MEDIA_LOCATION)
}.toTypedArray()

/** A folder of the photo library, such as Camera or Screenshots. */
data class Album(val id: String, val name: String, val count: Int)

/** Reads the photo library, and folders the user has opened to the app. */
class DeviceScanner(private val context: Context) : SourceScanner {
    private val resolver get() = context.contentResolver

    /** Largest first. */
    suspend fun albums(): List<Album> = withContext(Dispatchers.IO) {
        val names = mutableMapOf<String, String>()
        val counts = mutableMapOf<String, Int>()
        for (collection in COLLECTIONS) {
            query(collection, arrayOf(BUCKET_ID, BUCKET_NAME))?.use { rows ->
                while (rows.moveToNext()) {
                    val id = rows.getString(0) ?: continue
                    // Files at the top of the storage are in a folder without a name.
                    names[id] = rows.getString(1) ?: context.getString(R.string.unnamed_folder)
                    counts[id] = (counts[id] ?: 0) + 1
                }
            }
        }
        names.map { (id, name) -> Album(id, name, counts.getValue(id)) }.sortedByDescending { it.count }
    }

    /** The name of a folder the user has just chosen. */
    suspend fun folderName(tree: Uri): String = withContext(Dispatchers.IO) {
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        try {
            query(root, arrayOf(Document.COLUMN_DISPLAY_NAME))?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } ?: context.getString(R.string.unnamed_folder)
    }

    override suspend fun scan(source: BackupSource): List<SourceFile> = withContext(Dispatchers.IO) {
        try {
            when (source.kind) {
                SourceKind.PHOTOS -> photos(source.locator)
                SourceKind.FOLDER -> folder(Uri.parse(source.locator)) { ensureActive() }
                SourceKind.IMPORT_FOLDER ->
                    ExportReader { ensureActive() }.read(folder(Uri.parse(source.locator)) { ensureActive() })
                SourceKind.IMPORT_ZIP -> ExportReader { ensureActive() }.read(zips(source.locator.lines()))
            }
        } catch (_: SecurityException) {
            unavailable(R.string.source_no_access)
        }
    }

    /** Kept open for a run, because finding one's way in a large ZIP takes time. */
    private val archives = mutableListOf<ZipArchive>()

    override fun release() {
        archives.forEach { it.close() }
        archives.clear()
    }

    private fun zips(uris: List<String>): List<SourceFile> {
        release()
        return uris.flatMapIndexed { i, uri ->
            val archive = try {
                val file = resolver.openFileDescriptor(Uri.parse(uri), "r") ?: unavailable(R.string.zip_missing)
                val channel = ParcelFileDescriptor.AutoCloseInputStream(file).channel
                ZipArchive(ChannelFileHandle(channel)) { name ->
                    val extension = name.substringAfterLast('.', "").lowercase()
                    MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: UNKNOWN_TYPE
                }
            } catch (_: FileNotFoundException) {
                unavailable(R.string.zip_missing)
            } catch (_: IOException) {
                // Also if an online storage app only offers it as a stream.
                unavailable(R.string.zip_unreadable)
            }
            archives += archive
            archive.files("$i/")
        }
    }

    /** What to call an import of ZIP files. */
    fun zipName(uri: Uri): String = try {
        query(uri, arrayOf(OpenableColumns.DISPLAY_NAME))?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: SecurityException) {
        null
    }?.removeSuffix(".zip") ?: "ZIP"

    private fun unavailable(message: Int): Nothing = throw SourceUnavailableException(context.getString(message))

    private fun query(uri: Uri, columns: Array<String>, where: String? = null, vararg values: String): Cursor? =
        resolver.query(uri, columns, where, values, null)

    private fun photos(album: String): List<SourceFile> {
        // Without permission the library looks empty instead of refusing.
        if (context.photoAccess() == PhotoAccess.NONE) unavailable(R.string.source_no_access)
        val withLocations = context.hasPhotoLocations()
        return COLLECTIONS.flatMap { collection ->
            val rows = query(collection, PHOTO_COLUMNS, "$BUCKET_ID = ?", album) ?: unavailable(R.string.source_missing)
            rows.use {
                it.map {
                    var uri = ContentUris.withAppendedId(collection, getLong(0))
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && withLocations) {
                        uri = MediaStore.setRequireOriginal(uri)
                    }
                    val path = getString(1) ?: uri.toString()
                    SourceFile(
                        // Ids change when the system rebuilds its library, and paths do not.
                        key = path,
                        folders = emptyList(),
                        name = getString(2) ?: path.substringAfterLast('/'),
                        mimeType = getString(3) ?: UNKNOWN_TYPE,
                        sizeBytes = getLong(4),
                        modifiedAt = getLong(5).takeIf { seconds -> seconds > 0 }?.let(Instant::fromEpochSeconds),
                        open = { open(uri) },
                    )
                }
            }
        }
    }

    private fun folder(tree: Uri, checkActive: () -> Unit): List<SourceFile> {
        val files = mutableListOf<SourceFile>()
        val root = DocumentsContract.getTreeDocumentId(tree)
        val waiting = ArrayDeque(listOf(root to emptyList<String>()))
        while (waiting.isNotEmpty()) {
            checkActive()
            val (id, path) = waiting.removeFirst()
            val rows = try {
                query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), DOCUMENT_COLUMNS)
                    ?: unavailable(R.string.source_missing)
            } catch (_: IllegalArgumentException) {
                // How providers report a missing folder. One inside may have been deleted a moment ago.
                if (id == root) unavailable(R.string.source_missing) else continue
            }
            rows.use {
                while (it.moveToNext()) {
                    val child = it.getString(0) ?: continue
                    val name = it.getString(1) ?: continue
                    val type = it.getString(2) ?: UNKNOWN_TYPE
                    if (type == Document.MIME_TYPE_DIR) {
                        waiting += child to path + name
                        continue
                    }
                    files += SourceFile(
                        key = child,
                        folders = path,
                        name = name,
                        mimeType = type,
                        sizeBytes = it.getLong(3),
                        modifiedAt = it.getLong(4).takeIf { at -> at > 0 }?.let(Instant::fromEpochMilliseconds),
                        open = { open(DocumentsContract.buildDocumentUriUsingTree(tree, child)) },
                    )
                }
            }
        }
        return files
    }

    private fun open(uri: Uri): Source = try {
        resolver.openInputStream(uri)?.source() ?: throw FileNotFoundException()
    } catch (e: SecurityException) {
        throw IOException(context.getString(R.string.source_no_access), e)
    } catch (e: UnsupportedOperationException) {
        // Access to photo locations was withdrawn after the scan.
        throw IOException(context.getString(R.string.source_no_access), e)
    }

    private fun <T> Cursor.map(transform: Cursor.() -> T): List<T> = buildList { while (moveToNext()) add(transform()) }

    private companion object {
        const val UNKNOWN_TYPE = "application/octet-stream"
        const val BUCKET_ID = MediaStore.Images.Media.BUCKET_ID
        const val BUCKET_NAME = MediaStore.Images.Media.BUCKET_DISPLAY_NAME
        val COLLECTIONS = listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)

        @Suppress("DEPRECATION") // DATA is only used to recognise a file, never to open it.
        val PHOTO_COLUMNS = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED,
        )
        val DOCUMENT_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
        )
    }
}
