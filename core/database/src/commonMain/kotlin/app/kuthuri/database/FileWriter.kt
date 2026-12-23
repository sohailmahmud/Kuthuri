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
import app.kuthuri.domain.isConflicted
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/** Rules for files and their versions, shared by indexing and by the user's own changes. Call inside a transaction. */
internal class FileWriter(db: KuthuriDatabase, private val state: SyncedState) {
    private val index = db.indexQueries
    private val library = db.libraryQueries

    /** Adds a version made on this device. A new file goes in [folderId], or the top level if that folder is gone. */
    fun insertLocal(accountId: AccountId, v: FileVersion, folderId: FolderId?, now: Instant) {
        // A vault file has no place or name that others may see.
        if (v.sealed == null && !index.fileExists(accountId.value, v.fileId.value).executeAsOne()) {
            val folder = folderId?.takeIf { state.isLiveFolder(accountId, it) }
            val name = availableName(accountId, folder, v.name, v.fileId)
            state.set(accountId, v.fileId.value, Property.FILE_FOLDER, folder?.value.orEmpty(), now)
            if (name != v.name) state.set(accountId, v.fileId.value, Property.FILE_NAME, name, now)
        }
        insert(accountId, v)
    }

    /**
     * Adds a version, and its file if new, placed where its settings say. Two devices may have used the same name in
     * the same folder. Both files keep it: renaming one here would make devices disagree about what it is called.
     */
    fun insert(accountId: AccountId, v: FileVersion) {
        val account = accountId.value
        val category = category(v)
        val shown = v.shownAt.toEpochMilliseconds()
        val created = v.createdAt.toEpochMilliseconds()
        val isNewFile = !index.fileExists(account, v.fileId.value).executeAsOne()
        if (isNewFile) index.insertFile(v.fileId.value, account, v.id.value, category, v.sizeBytes, created, shown)
        val inserted = index.insertVersion(
            v.id.value, account, v.fileId.value, v.name, v.mimeType, v.hash.hex, v.sizeBytes,
            v.modifiedAt?.toEpochMilliseconds(), created, v.deviceId.value,
            v.media?.takenAt?.toEpochMilliseconds(), v.media?.width?.toLong(), v.media?.height?.toLong(),
            v.media?.duration?.inWholeMilliseconds, v.parents.joinToString(",") { it.value }, v.sealed,
        ).value > 0
        if (!inserted) return
        if (!isNewFile) {
            index.updateCurrentVersion(v.id.value, category, v.sizeBytes, created, shown, account, v.fileId.value)
            // The user had not seen this version when asking to delete the file for good. It stays in the trash.
            library.setPurging(0, account, v.fileId.value)
        }
        if (!isNewFile || v.parents.isNotEmpty()) refreshConflict(accountId, v.fileId)
        state.projectFile(accountId, v.fileId)
    }

    private fun category(v: FileVersion) = if (v.sealed != null) SEALED else FileCategory.of(v.mimeType).name

    fun versions(accountId: AccountId, fileId: FileId): List<FileVersion> =
        index.selectVersionsOfFile(accountId.value, fileId.value).executeAsList().map { it.toDomain() }

    private fun refreshConflict(accountId: AccountId, fileId: FileId) =
        index.setConflict(if (versions(accountId, fileId).isConflicted()) 1 else 0, accountId.value, fileId.value)

    /** Applies another device's deletion of [ids], or of every version if null. */
    fun deleteVersions(accountId: AccountId, fileId: FileId, ids: Set<VersionId>?) {
        val file = library.selectFile(accountId.value, fileId.value).executeAsOneOrNull() ?: return
        // A file this device is purging still has remote objects to delete, so it is kept until that is done.
        if (file.purging == 1L) return
        val (gone, left) = versions(accountId, fileId).partition { ids == null || it.id in ids }
        if (left.isEmpty()) return forget(accountId, fileId)
        if (gone.isEmpty()) return
        gone.forEach { index.deleteVersion(accountId.value, fileId.value, it.id.value) }
        val newest = left.first()
        index.setCurrentVersion(
            newest.id.value, category(newest), newest.sizeBytes, newest.createdAt.toEpochMilliseconds(),
            newest.shownAt.toEpochMilliseconds(), accountId.value, fileId.value,
        )
        refreshConflict(accountId, fileId)
        state.projectFile(accountId, fileId)
    }

    fun forget(accountId: AccountId, fileId: FileId) {
        index.deleteFile(accountId.value, fileId.value)
        state.forget(accountId, fileId)
        library.deleteUnusedTags(accountId.value)
    }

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
}

/** The category of vault files. Not a [FileCategory], because what they hold is unknown. */
internal const val SEALED = "SEALED"

internal fun fileVersion(
    id: String, fileId: String, name: String, mime: String, sha: String, size: Long, modified: Long?, created: Long,
    device: String, taken: Long?, width: Long?, height: Long?, duration: Long?, parents: String,
    sealed: String?,
) = FileVersion(
    VersionId(id), FileId(fileId), name, mime, ContentHash(sha), size,
    modified?.let(Instant::fromEpochMilliseconds), Instant.fromEpochMilliseconds(created), DeviceId(device),
    MediaInfo(
        taken?.let(Instant::fromEpochMilliseconds), width?.toInt(), height?.toInt(), duration?.milliseconds,
    ).takeIf { it != MediaInfo() },
    parents.split(',').filter { it.isNotEmpty() }.map(::VersionId), sealed,
)

internal fun File_versions.toDomain() = fileVersion(
    id, file_id, name, mime_type, sha256, size_bytes, modified_at, created_at, device_id,
    taken_at, width, height, duration_ms, parents, sealed_,
)
