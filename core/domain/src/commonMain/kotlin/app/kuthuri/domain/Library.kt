package app.kuthuri.domain

import kotlin.jvm.JvmInline
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow

@JvmInline value class FolderId(val value: String)

@JvmInline value class TagId(val value: String)

data class Folder(val id: FolderId, val parentId: FolderId?, val name: String)

data class Tag(val id: TagId, val name: String)

enum class FileCategory {
    IMAGE, VIDEO, AUDIO, DOCUMENT, OTHER;

    companion object {
        fun of(mimeType: String): FileCategory = when {
            mimeType.startsWith("image/") -> IMAGE
            mimeType.startsWith("video/") -> VIDEO
            mimeType.startsWith("audio/") -> AUDIO
            mimeType.startsWith("text/") || mimeType == "application/pdf" || mimeType == "application/msword" ||
                mimeType == "application/rtf" || mimeType.startsWith("application/vnd.ms-") ||
                mimeType.startsWith("application/vnd.openxmlformats-officedocument.") ||
                mimeType.startsWith("application/vnd.oasis.opendocument.") -> DOCUMENT
            else -> OTHER
        }
    }
}

/** A file as the user sees it: its current [name] and place, and its newest [version]. */
data class FileEntry(
    val id: FileId,
    val name: String,
    val folderId: FolderId?,
    val isFavorite: Boolean,
    val version: FileVersion,
    /** False when no usable copy of the content is known to exist remotely. */
    val isAvailable: Boolean,
    /** See [isConflicted]. */
    val hasConflict: Boolean = false,
)

data class StoredVersion(
    val version: FileVersion,
    val isAvailable: Boolean,
    /** Null if that device has not introduced itself. */
    val deviceName: String?,
    /** One of several versions that the user has to choose between. */
    val isCandidate: Boolean,
)

data class FileDetails(
    val entry: FileEntry,
    val path: List<Folder>,
    val tags: List<Tag>,
    /** Newest first. */
    val versions: List<StoredVersion>,
)

sealed interface FileScope {
    /** Directly inside one folder; null is the top level. */
    data class In(val folderId: FolderId?) : FileScope

    data object Everywhere : FileScope

    /** Items the user put in the trash, not the contents of trashed folders. */
    data object Trash : FileScope

    /** Vault files, which appear nowhere else. */
    data object Vault : FileScope

    /** One file, wherever it is. */
    data class Only(val fileId: FileId) : FileScope
}

enum class FileSort { NAME, ADDED, SIZE, SHOWN }

data class FileQuery(
    val scope: FileScope,
    /** Each word must appear in the file's name or tags, anywhere and in any order. */
    val text: String = "",
    val category: FileCategory? = null,
    /** Photos and videos. */
    val mediaOnly: Boolean = false,
    val favoritesOnly: Boolean = false,
    val conflictsOnly: Boolean = false,
    val tagId: TagId? = null,
    val sort: FileSort = FileSort.NAME,
    val descending: Boolean = false,
    val limit: Int,
)

/** How many files are directly in each folder, and in the places that are not folders. Folders in the trash count as one. */
data class LibraryCounts(val inFolder: Map<FolderId, Int> = emptyMap(), val favorites: Int = 0, val trash: Int = 0)

data class Selection(val files: Set<FileId> = emptySet(), val folders: Set<FolderId> = emptySet()) {
    val size get() = files.size + folders.size
}

class LibraryException(val reason: Reason) : Exception(reason.name) {
    enum class Reason { INVALID_NAME, NAME_TAKEN, FOLDER_INTO_ITSELF, NOT_FOUND }
}

/**
 * The user's organisation of their files. It is independent of how content is stored, and works offline.
 * Operations that cannot be carried out throw [LibraryException] and change nothing.
 */
interface FileLibrary {
    fun observeFiles(accountId: AccountId, query: FileQuery): Flow<List<FileEntry>>

    fun observeFolders(accountId: AccountId, parentId: FolderId?): Flow<List<Folder>>

    /** All folders that are not in the trash, by name. */
    fun observeAllFolders(accountId: AccountId): Flow<List<Folder>>

    fun observeCounts(accountId: AccountId): Flow<LibraryCounts>

    fun observeTrashedFolders(accountId: AccountId): Flow<List<Folder>>

    /** Folders from the top level down to [folderId] itself. Empty if it is missing or in the trash. */
    fun observePath(accountId: AccountId, folderId: FolderId): Flow<List<Folder>>

    fun observeDetails(accountId: AccountId, fileId: FileId): Flow<FileDetails?>

    fun observeTags(accountId: AccountId): Flow<List<Tag>>

    /** Returns null for a file that is gone or in the trash. */
    suspend fun findFile(accountId: AccountId, id: FileId): FileEntry?

    /** Returns false for a folder that is gone or in the trash. */
    suspend fun isUsable(accountId: AccountId, id: FolderId): Boolean

    /** Finds the folder called [name], or creates it, changing characters that a name cannot have. */
    suspend fun ensureFolder(accountId: AccountId, parentId: FolderId?, name: String, now: Instant): FolderId

    suspend fun createFolder(accountId: AccountId, parentId: FolderId?, name: String, now: Instant): FolderId

    suspend fun renameFolder(accountId: AccountId, id: FolderId, name: String)

    suspend fun renameFile(accountId: AccountId, id: FileId, name: String)

    /** Moves everything or nothing. A file whose name is taken is numbered; a folder's taken name is an error. */
    suspend fun move(accountId: AccountId, items: Selection, target: FolderId?)

    suspend fun setFavorite(accountId: AccountId, files: Set<FileId>, favorite: Boolean)

    /** Tags [files], creating the tag if there is none by that name. */
    suspend fun addTag(accountId: AccountId, files: Set<FileId>, name: String)

    /** Untags one file. A tag no file uses any more disappears. */
    suspend fun removeTag(accountId: AccountId, fileId: FileId, tagId: TagId)

    suspend fun trash(accountId: AccountId, items: Selection)

    /** Puts trashed items back, at the top level if their folder is gone. Taken names are numbered. */
    suspend fun restoreFromTrash(accountId: AccountId, items: Selection)

    /** Commits to deleting trashed items for good. Their remote content is removed later, when online. */
    suspend fun requestPurge(accountId: AccountId, items: Selection)

    suspend fun emptyTrash(accountId: AccountId)
}
