package app.kuthuri.database

import app.kuthuri.domain.AccountId
import app.kuthuri.domain.ContentHash
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.FileCategory
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.FolderId
import app.kuthuri.domain.MediaInfo
import app.kuthuri.domain.VersionId
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/** Rules for file rows shared by indexing and by the user's own changes. Call inside a transaction. */
internal class FileWriter(db: KuthuriDatabase) {
    private val index = db.indexQueries
    private val library = db.libraryQueries

    /** Adds a version, and its file if new, in [folderId] or at the top level if that folder is gone. */
    fun insert(accountId: AccountId, v: FileVersion, folderId: FolderId?) {
        val account = accountId.value
        val category = FileCategory.of(v.mimeType).name
        val created = v.createdAt.toEpochMilliseconds()
        if (index.fileExists(account, v.fileId.value).executeAsOne()) {
            index.updateCurrentVersion(v.id.value, category, v.sizeBytes, created, account, v.fileId.value)
        } else {
            val folder = folderId?.takeIf { isLiveFolder(accountId, it) }
            val name = availableName(accountId, folder, v.name, v.fileId)
            index.insertFile(
                v.fileId.value, account, folder?.value, name, searchText(name, emptyList()), v.id.value, category,
                v.sizeBytes, created,
            )
        }
        index.insertVersion(
            v.id.value, account, v.fileId.value, v.name, v.mimeType, v.hash.hex, v.sizeBytes,
            v.modifiedAt?.toEpochMilliseconds(), created, v.deviceId.value,
            v.media?.takenAt?.toEpochMilliseconds(), v.media?.width?.toLong(), v.media?.height?.toLong(),
            v.media?.duration?.inWholeMilliseconds,
        )
    }

    fun isLiveFolder(accountId: AccountId, id: FolderId): Boolean =
        library.selectFolder(accountId.value, id.value).executeAsOneOrNull()?.let { it.trash_root == null } ?: false

    /** Returns [name], or "name (2).ext" and so on if another file in the folder has it. */
    fun availableName(accountId: AccountId, folderId: FolderId?, name: String, fileId: FileId): String =
        numbered(name, count = { from, until ->
            library.countNumberedNames(accountId.value, folderId?.value, from, until).executeAsOne()
        }) { library.fileNameTaken(accountId.value, folderId?.value, it, fileId.value).executeAsOne() }

    fun availableFolderName(accountId: AccountId, parentId: FolderId?, name: String, id: FolderId): String =
        numbered(name, isFolder = true, count = { _, _ -> 0 }) {
            library.folderNameTaken(accountId.value, parentId?.value, it, id.value).executeAsOne()
        }

    private fun numbered(
        name: String,
        isFolder: Boolean = false,
        count: (from: String, until: String) -> Long,
        taken: (String) -> Boolean,
    ): String {
        if (!taken(name)) return name
        val dot = if (isFolder) -1 else name.lastIndexOf('.')
        // A leading dot marks a hidden file, not an extension.
        val stem = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        // Starting near the end matters when a rebuilt index holds thousands of files with one name.
        var n = maxOf(2, count("$stem (", "$stem )"))
        while (taken("$stem ($n)$extension")) n++
        return "$stem ($n)$extension"
    }

    fun refreshSearchText(accountId: AccountId, fileId: FileId) {
        val file = library.selectFile(accountId.value, fileId.value).executeAsOneOrNull() ?: return
        val tags = library.selectTagsOfFile(accountId.value, fileId.value).executeAsList().map { it.name }
        library.setSearchText(searchText(file.name, tags), accountId.value, fileId.value)
    }

    private fun searchText(name: String, tags: List<String>) = (listOf(name) + tags).joinToString("\n").lowercase()
}

internal fun fileVersion(
    id: String, fileId: String, name: String, mime: String, sha: String, size: Long, modified: Long?, created: Long,
    device: String, taken: Long?, width: Long?, height: Long?, duration: Long?,
) = FileVersion(
    VersionId(id), FileId(fileId), name, mime, ContentHash(sha), size,
    modified?.let(Instant::fromEpochMilliseconds), Instant.fromEpochMilliseconds(created), DeviceId(device),
    MediaInfo(
        taken?.let(Instant::fromEpochMilliseconds), width?.toInt(), height?.toInt(), duration?.milliseconds,
    ).takeIf { it != MediaInfo() },
)

internal fun File_versions.toDomain() = fileVersion(
    id, file_id, name, mime_type, sha256, size_bytes, modified_at, created_at, device_id,
    taken_at, width, height, duration_ms,
)
