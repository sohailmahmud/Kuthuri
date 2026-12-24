package app.kuthuri.database

import app.cash.sqldelight.Query
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOne
import app.cash.sqldelight.db.SqlDriver
import app.kuthuri.domain.AccountId
import app.kuthuri.domain.FileDetails
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileLibrary
import app.kuthuri.domain.FileQuery
import app.kuthuri.domain.FileScope
import app.kuthuri.domain.Folder
import app.kuthuri.domain.FolderId
import app.kuthuri.domain.LibraryCounts
import app.kuthuri.domain.LibraryException
import app.kuthuri.domain.LibraryException.Reason
import app.kuthuri.domain.Selection
import app.kuthuri.domain.StoredVersion
import app.kuthuri.domain.Tag
import app.kuthuri.domain.TagId
import app.kuthuri.domain.heads
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class SqlFileLibrary(
    private val db: KuthuriDatabase,
    private val driver: SqlDriver,
    private val dispatcher: CoroutineDispatcher,
    private val clock: Clock = Clock.System,
) : FileLibrary {
    private val library = db.libraryQueries
    private val state = SyncedState(db)
    private val writer = FileWriter(db, state)

    private suspend fun <T> write(block: () -> T): T =
        withContext(dispatcher) { db.transactionWithResult { block() } }

    override fun observeFiles(accountId: AccountId, query: FileQuery): Flow<List<FileEntry>> =
        FileListQuery(driver, accountId, query).asFlow().mapToList(dispatcher)

    override fun observeFolders(accountId: AccountId, parentId: FolderId?): Flow<List<Folder>> =
        library.selectFolders(accountId.value, parentId?.value).observeFolders()

    override fun observeAllFolders(accountId: AccountId): Flow<List<Folder>> =
        library.selectLiveFolders(accountId.value).observeFolders()

    override fun observeCounts(accountId: AccountId): Flow<LibraryCounts> = combine(
        library.countFilesInFolders(accountId.value).asFlow().mapToList(dispatcher),
        library.countFavoritesAndTrash(accountId.value).asFlow().mapToOne(dispatcher),
    ) { folders, others ->
        LibraryCounts(folders.associate { FolderId(it.folder_id) to it.files.toInt() }, others.favorites.toInt(), others.trash.toInt())
    }

    override fun observeTrashedFolders(accountId: AccountId): Flow<List<Folder>> =
        library.selectTrashedFolders(accountId.value).observeFolders()

    private fun Query<Folders>.observeFolders(): Flow<List<Folder>> =
        asFlow().mapToList(dispatcher).map { rows -> rows.map { it.toDomain() } }

    override fun observePath(accountId: AccountId, folderId: FolderId): Flow<List<Folder>> =
        // Any folder on the way up may be renamed or moved, so this watches the table.
        library.selectFolder(accountId.value, folderId.value).asFlow()
            .map { withContext(dispatcher) { path(accountId, folderId) } }

    private fun path(accountId: AccountId, folderId: FolderId?): List<Folder> {
        val path = ArrayDeque<Folder>()
        var next = folderId
        while (next != null) {
            val row = library.selectFolder(accountId.value, next.value).executeAsOneOrNull()
            if (row == null || row.trash_root != null) return emptyList()
            path.addFirst(row.toDomain())
            next = path.first().parentId
        }
        return path
    }

    override fun observeDetails(accountId: AccountId, fileId: FileId): Flow<FileDetails?> =
        FileListQuery(driver, accountId, FileQuery(FileScope.Only(fileId), limit = 1)).asFlow().map { query ->
            withContext(dispatcher) {
                query.executeAsOneOrNull()?.let { entry ->
                    val tags = library.selectTagsOfFile(accountId.value, fileId.value).executeAsList()
                    FileDetails(
                        entry, path(accountId, entry.folderId), tags.map { it.toDomain() }, storedVersions(accountId, entry),
                    )
                }
            }
        }

    private fun storedVersions(accountId: AccountId, file: FileEntry): List<StoredVersion> {
        val versions = writer.versions(accountId, file.id)
        val candidates = if (file.hasConflict) versions.heads().map { it.id }.toSet() else emptySet()
        val devices = db.syncQueries.selectDeviceNames(accountId.value).executeAsList().associate { it.entity_id to it.value_ }
        return versions.map {
            StoredVersion(
                version = it,
                isAvailable = db.indexQueries.selectAvailableObjects(accountId.value, it.hash.hex, it.sizeBytes)
                    .executeAsList().isNotEmpty(),
                deviceName = devices[it.deviceId.value],
                isCandidate = it.id in candidates,
            )
        }
    }

    override fun observeTags(accountId: AccountId): Flow<List<Tag>> =
        library.selectTags(accountId.value).asFlow().mapToList(dispatcher).map { rows -> rows.map { it.toDomain() } }

    override suspend fun findFile(accountId: AccountId, id: FileId): FileEntry? = withContext(dispatcher) {
        val isLive = library.selectFile(accountId.value, id.value).executeAsOneOrNull()?.let { it.trash_root == null } ?: false
        if (isLive) FileListQuery(driver, accountId, FileQuery(FileScope.Only(id), limit = 1)).executeAsOneOrNull() else null
    }

    override suspend fun isUsable(accountId: AccountId, id: FolderId): Boolean =
        withContext(dispatcher) { state.isLiveFolder(accountId, id) }

    override suspend fun ensureFolder(
        accountId: AccountId,
        parentId: FolderId?,
        name: String,
        now: Instant,
    ): FolderId = write {
        var clean = name.map { if (it == '/' || it.code < 32) '_' else it }.joinToString("").trim()
        if (clean.isEmpty() || clean == "." || clean == "..") clean = "_"
        while (clean.encodeToByteArray().size > MAX_NAME_BYTES) clean = clean.dropLast(1)
        library.selectFolders(accountId.value, parentId?.value).executeAsList()
            .find { it.name.equals(clean, ignoreCase = true) }?.let { FolderId(it.id) }
            ?: newFolder(accountId, parentId, clean, now)
    }

    override suspend fun createFolder(
        accountId: AccountId,
        parentId: FolderId?,
        name: String,
        now: Instant,
    ): FolderId = write { newFolder(accountId, parentId, validName(name), now) }

    private fun newFolder(accountId: AccountId, parentId: FolderId?, clean: String, now: Instant): FolderId {
        requireTarget(accountId, parentId)
        val id = FolderId(Uuid.random().toString())
        requireFreeFolderName(accountId, parentId, clean, id)
        state.set(accountId, id.value, Property.FOLDER_NAME, clean, now)
        state.set(accountId, id.value, Property.FOLDER_PARENT, parentId?.value.orEmpty(), now)
        state.project(accountId, emptySet(), foldersChanged = true)
        return id
    }

    override suspend fun renameFolder(accountId: AccountId, id: FolderId, name: String) = write {
        val clean = validName(name)
        requireFreeFolderName(accountId, liveFolder(accountId, id).parentId, clean, id)
        state.set(accountId, id.value, Property.FOLDER_NAME, clean, clock.now())
        state.project(accountId, emptySet(), foldersChanged = true)
    }

    override suspend fun renameFile(accountId: AccountId, id: FileId, name: String) = write {
        val clean = validName(name)
        val file = liveFile(accountId, id)
        if (library.fileNameTaken(accountId.value, file.folder_id, clean, id.value).executeAsOne()) {
            throw LibraryException(Reason.NAME_TAKEN)
        }
        change(accountId, id, Property.FILE_NAME, clean)
    }

    private fun change(accountId: AccountId, id: FileId, property: String, value: String) {
        state.set(accountId, id.value, property, value, clock.now())
        state.projectFile(accountId, id)
    }

    override suspend fun move(accountId: AccountId, items: Selection, target: FolderId?) = write {
        requireTarget(accountId, target)
        val ancestors = path(accountId, target).map { it.id }.toSet()
        for (id in items.folders) {
            if (id in ancestors) throw LibraryException(Reason.FOLDER_INTO_ITSELF)
            requireFreeFolderName(accountId, target, liveFolder(accountId, id).name, id)
            state.set(accountId, id.value, Property.FOLDER_PARENT, target?.value.orEmpty(), clock.now())
            state.project(accountId, emptySet(), foldersChanged = true)
        }
        for (id in items.files) place(accountId, liveFile(accountId, id), target)
    }

    /** Puts a file in a folder, numbering it if its name is taken there. */
    private fun place(accountId: AccountId, file: Files, target: FolderId?) {
        val id = FileId(file.id)
        val name = writer.availableName(accountId, target, file.name, id)
        if (name != file.name) state.set(accountId, file.id, Property.FILE_NAME, name, clock.now())
        change(accountId, id, Property.FILE_FOLDER, target?.value.orEmpty())
    }

    override suspend fun setFavorite(accountId: AccountId, files: Set<FileId>, favorite: Boolean) = write {
        files.forEach { change(accountId, it, Property.FILE_FAVORITE, if (favorite) Property.YES else "") }
    }

    override suspend fun addTag(accountId: AccountId, files: Set<FileId>, name: String) = write {
        val clean = name.trim()
        if (clean.isEmpty() || clean.length > MAX_TAG_LENGTH) throw LibraryException(Reason.INVALID_NAME)
        for (id in files) {
            liveFile(accountId, id)
            if (state.tagSettings(accountId, id, clean).isEmpty()) {
                change(accountId, id, Property.FILE_TAG + clean.lowercase(), clean)
            }
        }
    }

    override suspend fun removeTag(accountId: AccountId, fileId: FileId, tagId: TagId) = write {
        val tag = library.selectTagsOfFile(accountId.value, fileId.value).executeAsList().find { it.id == tagId.value }
        if (tag != null) {
            state.tagSettings(accountId, fileId, tag.name).forEach { change(accountId, fileId, it, "") }
            library.deleteUnusedTags(accountId.value)
        }
    }

    override suspend fun trash(accountId: AccountId, items: Selection) = write {
        val now = clock.now()
        // Items already in the trash keep their own entry there.
        for (id in items.files) {
            val file = library.selectFile(accountId.value, id.value).executeAsOneOrNull()
            if (file != null && file.trash_root == null) state.set(accountId, id.value, Property.FILE_TRASHED, Property.YES, now)
        }
        val folders = items.folders.filter { state.isLiveFolder(accountId, it) }
        folders.forEach { state.set(accountId, it.value, Property.FOLDER_TRASHED, Property.YES, now) }
        state.project(accountId, items.files, foldersChanged = folders.isNotEmpty())
    }

    override suspend fun restoreFromTrash(accountId: AccountId, items: Selection) = write {
        val now = clock.now()
        // Folders first, so a file whose folder is restored alongside it returns to that folder.
        for (id in items.folders) {
            val row = library.selectFolder(accountId.value, id.value).executeAsOneOrNull() ?: continue
            if (row.trash_root != id.value) continue
            val parent = row.parent_id?.let(::FolderId)?.takeIf { state.isLiveFolder(accountId, it) }
            val name = writer.availableFolderName(accountId, parent, row.name, id)
            state.set(accountId, id.value, Property.FOLDER_PARENT, parent?.value.orEmpty(), now)
            state.set(accountId, id.value, Property.FOLDER_NAME, name, now)
            state.set(accountId, id.value, Property.FOLDER_TRASHED, "", now)
            state.project(accountId, emptySet(), foldersChanged = true)
        }
        for (id in items.files) {
            val row = library.selectFile(accountId.value, id.value).executeAsOneOrNull() ?: continue
            if (row.trash_root != id.value || row.purging == 1L) continue
            state.set(accountId, id.value, Property.FILE_TRASHED, "", now)
            place(accountId, row, row.folder_id?.let(::FolderId)?.takeIf { state.isLiveFolder(accountId, it) })
        }
    }

    override suspend fun requestPurge(accountId: AccountId, items: Selection) = write {
        purge(accountId, items.files.map { it.value } + items.folders.map { it.value })
    }

    override suspend fun emptyTrash(accountId: AccountId) = write {
        purge(accountId, library.selectTrashRoots(accountId.value).executeAsList())
    }

    private fun purge(accountId: AccountId, roots: List<String>) {
        val now = clock.now()
        val files = roots.flatMap { library.selectTrashedFileIds(accountId.value, it).executeAsList() }
        for (id in files) {
            // Trashed in its own right, or it would reappear at the top level now that its folder goes.
            state.set(accountId, id, Property.FILE_TRASHED, Property.YES, now)
            library.setPurging(1, accountId.value, id)
        }
        val folders = roots.flatMap { library.selectTrashedFolderIds(accountId.value, it).executeAsList() }
        folders.forEach { state.set(accountId, it, Property.FOLDER_DELETED, Property.YES, now) }
        state.project(accountId, files.mapTo(mutableSetOf(), ::FileId), foldersChanged = folders.isNotEmpty())
    }

    private fun validName(name: String): String {
        val clean = name.trim()
        val valid = clean.isNotEmpty() && clean != "." && clean != ".." &&
            clean.encodeToByteArray().size <= MAX_NAME_BYTES && clean.none { it == '/' || it.code < 32 }
        if (!valid) throw LibraryException(Reason.INVALID_NAME)
        return clean
    }

    private fun requireTarget(accountId: AccountId, id: FolderId?) {
        if (id != null) liveFolder(accountId, id)
    }

    private fun liveFolder(accountId: AccountId, id: FolderId): Folder =
        library.selectFolder(accountId.value, id.value).executeAsOneOrNull()?.takeIf { it.trash_root == null }
            ?.toDomain() ?: throw LibraryException(Reason.NOT_FOUND)

    private fun liveFile(accountId: AccountId, id: FileId): Files =
        library.selectFile(accountId.value, id.value).executeAsOneOrNull()?.takeIf { it.trash_root == null }
            ?: throw LibraryException(Reason.NOT_FOUND)

    private fun requireFreeFolderName(accountId: AccountId, parentId: FolderId?, name: String, id: FolderId) {
        if (library.folderNameTaken(accountId.value, parentId?.value, name, id.value).executeAsOne()) {
            throw LibraryException(Reason.NAME_TAKEN)
        }
    }

    private companion object {
        /** The longest name Android's file systems accept, so anything stored can be saved again. */
        const val MAX_NAME_BYTES = 255
        const val MAX_TAG_LENGTH = 50
    }
}

private fun Folders.toDomain() = Folder(FolderId(id), parent_id?.let(::FolderId), name)

private fun Tags.toDomain() = Tag(TagId(id), name)
