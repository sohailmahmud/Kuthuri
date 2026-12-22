package app.kuthuri.database

import app.cash.sqldelight.Query
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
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
import app.kuthuri.domain.LibraryException
import app.kuthuri.domain.LibraryException.Reason
import app.kuthuri.domain.Selection
import app.kuthuri.domain.Tag
import app.kuthuri.domain.TagId
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class SqlFileLibrary(
    private val db: KuthuriDatabase,
    private val driver: SqlDriver,
    private val dispatcher: CoroutineDispatcher,
) : FileLibrary {
    private val library = db.libraryQueries
    private val writer = FileWriter(db)

    private suspend fun <T> write(block: () -> T): T =
        withContext(dispatcher) { db.transactionWithResult { block() } }

    override fun observeFiles(accountId: AccountId, query: FileQuery): Flow<List<FileEntry>> =
        FileListQuery(driver, accountId, query).asFlow().mapToList(dispatcher)

    override fun observeFolders(accountId: AccountId, parentId: FolderId?): Flow<List<Folder>> =
        library.selectFolders(accountId.value, parentId?.value).observeFolders()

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
                    FileDetails(entry, path(accountId, entry.folderId), tags.map { it.toDomain() })
                }
            }
        }

    override fun observeTags(accountId: AccountId): Flow<List<Tag>> =
        library.selectTags(accountId.value).asFlow().mapToList(dispatcher).map { rows -> rows.map { it.toDomain() } }

    override suspend fun createFolder(
        accountId: AccountId,
        parentId: FolderId?,
        name: String,
        now: Instant,
    ): FolderId = write {
        val clean = validName(name)
        requireTarget(accountId, parentId)
        val id = FolderId(Uuid.random().toString())
        requireFreeFolderName(accountId, parentId, clean, id)
        library.insertFolder(id.value, accountId.value, parentId?.value, clean, now.toEpochMilliseconds())
        id
    }

    override suspend fun renameFolder(accountId: AccountId, id: FolderId, name: String) = write {
        val clean = validName(name)
        val folder = liveFolder(accountId, id)
        requireFreeFolderName(accountId, folder.parentId, clean, id)
        library.renameFolder(clean, accountId.value, id.value)
        Unit
    }

    override suspend fun renameFile(accountId: AccountId, id: FileId, name: String) = write {
        val clean = validName(name)
        val file = liveFile(accountId, id)
        if (library.fileNameTaken(accountId.value, file.folder_id, clean, id.value).executeAsOne()) {
            throw LibraryException(Reason.NAME_TAKEN)
        }
        setName(accountId, id, clean)
    }

    private fun setName(accountId: AccountId, id: FileId, name: String) {
        library.renameFile(name, "", accountId.value, id.value)
        writer.refreshSearchText(accountId, id)
    }

    override suspend fun move(accountId: AccountId, items: Selection, target: FolderId?) = write {
        requireTarget(accountId, target)
        val ancestors = path(accountId, target).map { it.id }.toSet()
        for (id in items.folders) {
            if (id in ancestors) throw LibraryException(Reason.FOLDER_INTO_ITSELF)
            requireFreeFolderName(accountId, target, liveFolder(accountId, id).name, id)
            library.moveFolder(target?.value, accountId.value, id.value)
        }
        for (id in items.files) {
            val name = writer.availableName(accountId, target, liveFile(accountId, id).name, id)
            library.moveFile(target?.value, accountId.value, id.value)
            setName(accountId, id, name)
        }
    }

    override suspend fun setFavorite(accountId: AccountId, files: Set<FileId>, favorite: Boolean) = write {
        files.forEach { library.setFavorite(if (favorite) 1 else 0, accountId.value, it.value) }
    }

    override suspend fun addTag(accountId: AccountId, files: Set<FileId>, name: String) = write {
        val clean = name.trim()
        if (clean.isEmpty() || clean.length > MAX_TAG_LENGTH) throw LibraryException(Reason.INVALID_NAME)
        val existing = library.selectTags(accountId.value).executeAsList().find { it.name.equals(clean, ignoreCase = true) }
        val tagId = existing?.id ?: Uuid.random().toString().also { library.insertTag(it, accountId.value, clean) }
        for (id in files) {
            liveFile(accountId, id)
            library.tagFile(accountId.value, id.value, tagId)
            writer.refreshSearchText(accountId, id)
        }
    }

    override suspend fun removeTag(accountId: AccountId, fileId: FileId, tagId: TagId) = write {
        library.untagFile(accountId.value, fileId.value, tagId.value)
        writer.refreshSearchText(accountId, fileId)
        library.deleteUnusedTags(accountId.value)
        Unit
    }

    override suspend fun trash(accountId: AccountId, items: Selection) = write {
        // Items already in the trash keep their own entry there.
        items.files.forEach { library.trashFile(it.value, accountId.value, it.value) }
        for (root in items.folders) {
            val pending = ArrayDeque(listOf(root.value))
            while (pending.isNotEmpty()) {
                val id = pending.removeFirst()
                pending += library.selectChildFolderIds(accountId.value, id).executeAsList()
                library.trashFilesInFolder(root.value, accountId.value, id)
                library.trashFolder(root.value, accountId.value, id)
            }
        }
    }

    override suspend fun restoreFromTrash(accountId: AccountId, items: Selection) = write {
        // Folders first, so a file whose folder is restored alongside it returns to that folder.
        for (id in items.folders) {
            val row = library.selectFolder(accountId.value, id.value).executeAsOneOrNull() ?: continue
            if (row.trash_root != id.value) continue
            val parent = row.parent_id?.let(::FolderId)?.takeIf { writer.isLiveFolder(accountId, it) }
            val name = writer.availableFolderName(accountId, parent, row.name, id)
            library.moveFolder(parent?.value, accountId.value, id.value)
            library.renameFolder(name, accountId.value, id.value)
            library.restoreFolders(accountId.value, id.value)
            library.restoreFiles(accountId.value, id.value)
        }
        for (id in items.files) {
            val row = library.selectFile(accountId.value, id.value).executeAsOneOrNull() ?: continue
            if (row.trash_root != id.value || row.purging == 1L) continue
            val folder = row.folder_id?.let(::FolderId)?.takeIf { writer.isLiveFolder(accountId, it) }
            val name = writer.availableName(accountId, folder, row.name, id)
            library.moveFile(folder?.value, accountId.value, id.value)
            setName(accountId, id, name)
            library.restoreFiles(accountId.value, id.value)
        }
    }

    override suspend fun requestPurge(accountId: AccountId, items: Selection) = write {
        for (root in items.files.map { it.value } + items.folders.map { it.value }) {
            library.purgeFiles(accountId.value, root)
            library.deleteTrashedFolders(accountId.value, root)
        }
    }

    override suspend fun emptyTrash(accountId: AccountId) = write {
        library.purgeAllTrashedFiles(accountId.value)
        library.deleteAllTrashedFolders(accountId.value)
        Unit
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
