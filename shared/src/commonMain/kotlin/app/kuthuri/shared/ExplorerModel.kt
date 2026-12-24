package app.kuthuri.shared

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.kuthuri.domain.Account
import app.kuthuri.domain.AuthException
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.FileCategory
import app.kuthuri.domain.FileDetails
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileLibrary
import app.kuthuri.domain.FileQuery
import app.kuthuri.domain.FileScope
import app.kuthuri.domain.FileSort
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.Folder
import app.kuthuri.domain.FolderId
import app.kuthuri.domain.JobId
import app.kuthuri.domain.LibraryCounts
import app.kuthuri.domain.LibraryException
import app.kuthuri.domain.Selection
import app.kuthuri.domain.SyncJournal
import app.kuthuri.domain.SyncOverview
import app.kuthuri.domain.Tag
import app.kuthuri.domain.TagId
import app.kuthuri.domain.TransferJob
import app.kuthuri.domain.TransferState
import app.kuthuri.domain.TransferStore
import app.kuthuri.storage.StorageException
import app.kuthuri.transfers.PreviewStore
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.StorageStatus
import app.kuthuri.transfers.SyncEngine
import app.kuthuri.transfers.TransferEngine
import app.kuthuri.transfers.UploadSource
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath

/** RECENT is only on iOS so far. */
enum class LibraryTab { FILES, PHOTOS, RECENT, FAVORITES, TRASH, TRANSFERS }

/** Items picked up in one folder, waiting to be put down in another. */
data class Carried(val items: Selection, val isCopy: Boolean)

data class ExplorerState(
    val tab: LibraryTab = LibraryTab.FILES,
    val folderId: FolderId? = null,
    /** Null when the search bar is closed. */
    val search: String? = null,
    val category: FileCategory? = null,
    val tagId: TagId? = null,
    val conflictsOnly: Boolean = false,
    val sort: FileSort = FileSort.NAME,
    val grid: Boolean = false,
    val selection: Selection = Selection(),
    val carried: Carried? = null,
    val detailsOf: FileId? = null,
    val limit: Int = PAGE,
) {
    /** While searching or filtering, results come from every folder. */
    val isFiltered get() = !search.isNullOrBlank() || category != null || tagId != null || conflictsOnly

    fun toQuery() = FileQuery(
        scope = when {
            tab == LibraryTab.TRASH -> FileScope.Trash
            tab == LibraryTab.FAVORITES || tab == LibraryTab.PHOTOS || tab == LibraryTab.RECENT || isFiltered -> FileScope.Everywhere
            else -> FileScope.In(folderId)
        },
        text = search.orEmpty(),
        category = category,
        mediaOnly = tab == LibraryTab.PHOTOS,
        favoritesOnly = tab == LibraryTab.FAVORITES,
        tagId = tagId,
        conflictsOnly = conflictsOnly,
        sort = if (tab == LibraryTab.PHOTOS) FileSort.SHOWN else if (tab == LibraryTab.RECENT) FileSort.ADDED else sort,
        descending = tab == LibraryTab.PHOTOS || tab == LibraryTab.RECENT || sort != FileSort.NAME,
        limit = limit,
    )

    companion object {
        const val PAGE = 200
    }
}

data class SharedFile(val path: Path, val name: String)

data class Shareable(val files: List<SharedFile>, val type: String)

/** How the user last chose to see lists, kept on this device. */
interface ViewSettings {
    var sort: FileSort
    var grid: Boolean
}

/** What was found for a [query]. */
data class Listing(val query: FileQuery, val folders: List<Folder>, val files: List<FileEntry>)

/** A folder in a list of all of them, [depth] levels below the top. */
data class FolderRow(val folder: Folder, val depth: Int)

/** Each folder followed by those inside it, without the folders in [except] and what is inside them. */
fun List<Folder>.asTree(except: Set<FolderId> = emptySet()): List<FolderRow> {
    val inside = groupBy { it.parentId }
    fun rows(parent: FolderId?, depth: Int): List<FolderRow> = inside[parent].orEmpty().filter { it.id !in except }
        .flatMap { listOf(FolderRow(it, depth)) + rows(it.id, depth + 1) }
    return rows(null, 0)
}

/** What the main screens show and do. [requestTransfers] is called after adding to the transfer queue. */
@OptIn(ExperimentalCoroutinesApi::class)
open class ExplorerModel(
    private val auth: AuthGateway,
    private val coordinator: StorageCoordinator,
    private val library: FileLibrary,
    private val transfers: TransferStore,
    private val engine: TransferEngine,
    private val previews: PreviewStore,
    private val sync: SyncEngine,
    private val journal: SyncJournal,
    private val settings: ViewSettings,
    startWithPhotos: Boolean,
    private val requestTransfers: () -> Unit,
) : ViewModel() {
    private val account: Account? get() = (coordinator.status.value as? StorageStatus.Ready)?.account
    private val messageQueue = Channel<Message>(Channel.BUFFERED)
    val messages: Flow<Message> = messageQueue.receiveAsFlow()

    val state: StateFlow<ExplorerState> field = MutableStateFlow(
        ExplorerState(
            tab = if (startWithPhotos) LibraryTab.PHOTOS else LibraryTab.FILES,
            sort = settings.sort,
            grid = settings.grid,
        ),
    )

    val listing: StateFlow<Listing?> = forAccount { account ->
        state.map { it.toQuery() }.distinctUntilChanged().flatMapLatest { query ->
            combine(observeFolders(account, query), library.observeFiles(account.id, query)) { folders, files -> Listing(query, folders, files) }
        }
    }

    private fun observeFolders(account: Account, query: FileQuery): Flow<List<Folder>> {
        val words = query.text.lowercase().split(' ').filter { it.isNotEmpty() }
        val isPlain = query.category == null && query.tagId == null && !query.conflictsOnly && !query.favoritesOnly && !query.mediaOnly
        val scope = query.scope
        return when {
            !isPlain -> flowOf(emptyList())
            words.isNotEmpty() -> if (scope != FileScope.Everywhere) flowOf(emptyList()) else {
                library.observeAllFolders(account.id).map { all ->
                    all.filter { folder -> words.all { it in folder.name.lowercase() } }
                }
            }
            scope is FileScope.In -> library.observeFolders(account.id, scope.folderId)
            scope == FileScope.Trash -> library.observeTrashedFolders(account.id)
            else -> flowOf(emptyList())
        }
    }

    val allFolders: StateFlow<List<Folder>?> = forAccount { library.observeAllFolders(it.id) }
    val counts: StateFlow<LibraryCounts?> = forAccount { library.observeCounts(it.id) }

    val path: StateFlow<List<Folder>?> = forAccount { account ->
        state.map { it.folderId }.distinctUntilChanged().flatMapLatest { id ->
            if (id == null) flowOf(emptyList()) else library.observePath(account.id, id)
        }
    }

    val details: StateFlow<FileDetails?> = forAccount { account ->
        state.map { it.detailsOf }.distinctUntilChanged().flatMapLatest { id ->
            if (id == null) flowOf(null) else library.observeDetails(account.id, id)
        }
    }

    val tags: StateFlow<List<Tag>?> = forAccount { library.observeTags(it.id) }
    val overview: StateFlow<SyncOverview?> = forAccount { journal.observeOverview(it.id) }
    val jobs: StateFlow<List<TransferJob>?> = forAccount { transfers.observeJobs(it.id) }

    private fun <T> forAccount(source: (Account) -> Flow<T>): StateFlow<T?> =
        coordinator.status
            .flatMapLatest { if (it is StorageStatus.Ready) source(it.account) else emptyFlow() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    // Navigation and view options. Anything that changes what is listed starts again from the first page.

    fun open(tab: LibraryTab) = state.update {
        it.copy(
            tab = tab, search = null, category = null, tagId = null, conflictsOnly = false,
            selection = Selection(), limit = ExplorerState.PAGE,
            // Tapping the current tab returns to its top.
            folderId = if (tab == it.tab) null else it.folderId,
            carried = it.carried?.takeIf { _ -> tab == LibraryTab.FILES },
        )
    }

    fun open(folderId: FolderId?) = state.update {
        it.copy(
            tab = LibraryTab.FILES, folderId = folderId, search = null, category = null, tagId = null, conflictsOnly = false,
            selection = Selection(), limit = ExplorerState.PAGE,
        )
    }

    fun setSearch(text: String?) = state.update { it.copy(search = text, limit = ExplorerState.PAGE) }

    fun setCategory(category: FileCategory?) = state.update { it.copy(category = category, limit = ExplorerState.PAGE) }

    fun setTag(id: TagId?) = state.update { it.copy(tagId = id, limit = ExplorerState.PAGE) }

    fun setConflictsOnly(only: Boolean) =
        state.update { it.copy(conflictsOnly = only, limit = ExplorerState.PAGE) }

    fun showConflicts() {
        open(LibraryTab.FILES)
        setConflictsOnly(true)
    }

    fun setSort(sort: FileSort) {
        state.update { it.copy(sort = sort, limit = ExplorerState.PAGE) }
        settings.sort = sort
    }

    fun setGrid(grid: Boolean) {
        state.update { it.copy(grid = grid) }
        settings.grid = grid
    }

    fun showMore() = state.update { current ->
        val full = (listing.value?.files?.size ?: 0) >= current.limit
        if (full) current.copy(limit = current.limit + ExplorerState.PAGE) else current
    }

    fun showDetails(id: FileId?) = state.update { it.copy(detailsOf = id) }

    fun toggle(file: FileId) = state.update { it.copy(selection = it.selection.copy(files = it.selection.files.toggled(file))) }

    fun select(files: Set<FileId>, selected: Boolean) = state.update {
        val now = it.selection.files
        it.copy(selection = it.selection.copy(files = if (selected) now + files else now - files))
    }

    fun toggle(folder: FolderId) =
        state.update { it.copy(selection = it.selection.copy(folders = it.selection.folders.toggled(folder))) }

    private fun <T> Set<T>.toggled(item: T) = if (item in this) this - item else this + item

    fun clearSelection() = state.update { it.copy(selection = Selection()) }

    // Changes to the library.

    fun createFolder(name: String) = createFolder(name, state.value.folderId)

    fun createFolder(name: String, parent: FolderId?) = act { library.createFolder(it.id, parent, name, Clock.System.now()) }

    fun renameFile(id: FileId, name: String) = act { library.renameFile(it.id, id, name) }

    fun renameFolder(id: FolderId, name: String) = act {
        library.renameFolder(it.id, id, name)
        clearSelection()
    }

    fun setFavorite(files: Set<FileId>, favorite: Boolean) = act {
        library.setFavorite(it.id, files, favorite)
        clearSelection()
    }

    fun addTag(files: Set<FileId>, name: String) = act {
        library.addTag(it.id, files, name)
        clearSelection()
    }

    fun removeTag(file: FileId, tag: TagId) = act { library.removeTag(it.id, file, tag) }

    fun pickUp(items: Selection, isCopy: Boolean) = state.update {
        it.copy(
            tab = LibraryTab.FILES, carried = Carried(items, isCopy), selection = Selection(), detailsOf = null, search = null,
            category = null, tagId = null, conflictsOnly = false,
        )
    }

    fun dropCarried() = state.update { it.copy(carried = null) }

    fun putDown() = act { account ->
        val (items, isCopy) = state.value.carried ?: return@act
        put(account, items, state.value.folderId, isCopy)
        dropCarried()
    }

    /** Moves or copies at once, without picking up. */
    fun put(items: Selection, target: FolderId?, isCopy: Boolean) = act {
        put(it, items, target, isCopy)
        clearSelection()
        showDetails(null)
    }

    private suspend fun put(account: Account, items: Selection, target: FolderId?, isCopy: Boolean) {
        if (isCopy) {
            for (id in items.files) {
                val file = library.observeDetails(account.id, id).firstOrNull()?.entry ?: continue
                engine.enqueueCopy(account.id, file.version, file.name, target)
            }
            requestTransfers()
            say(Notice.COPYING)
        } else {
            library.move(account.id, items, target)
        }
    }

    fun trash(items: Selection) = act {
        library.trash(it.id, items)
        clearSelection()
        showDetails(null)
    }

    fun restoreFromTrash(items: Selection) = act {
        library.restoreFromTrash(it.id, items)
        clearSelection()
    }

    /** Null empties the trash. */
    fun deleteForever(items: Selection?) = act {
        if (items == null) library.emptyTrash(it.id) else library.requestPurge(it.id, items)
        clearSelection()
        requestTransfers()
    }

    // Transfers.

    /** Collects the next file only once the one before it has been read. Reading fails with an [IOException]. */
    fun add(sources: Flow<UploadSource>) {
        // Where the user was when they chose the files, even if they move on while these are being read.
        val folder = state.value.folderId.takeIf { state.value.tab == LibraryTab.FILES }
        store(sources) { account, source -> engine.enqueueUpload(account.id, source, folder) }
    }

    /** Stores a chosen document as the newest version of [file]. */
    fun addVersion(file: FileEntry, source: Flow<UploadSource>) = store(source) { account, it ->
        engine.enqueueUpload(account.id, it, replaces = file)
    }

    private fun store(sources: Flow<UploadSource>, enqueue: suspend (Account, UploadSource) -> Unit) {
        val account = account ?: return
        viewModelScope.launch {
            sources.collect { source ->
                try {
                    enqueue(account, source)
                    requestTransfers()
                } catch (e: StorageException) {
                    messageQueue.send(Message.NotAdded(source.name, e.message))
                } catch (_: IOException) {
                    messageQueue.send(Message.NotAdded(source.name, reason = null))
                }
            }
        }
    }

    /** Makes an earlier or conflicting version the current one. The others stay in the history. */
    fun useVersion(file: FileEntry, version: FileVersion) = act {
        engine.enqueueRevert(it.id, file, version)
        requestTransfers()
        say(Notice.VERSION_CHOSEN)
    }

    fun download(version: FileVersion) = act {
        engine.enqueueRestore(it.id, version.id)
        requestTransfers()
        showDetails(null)
        say(Notice.DOWNLOAD_STARTED)
    }

    fun retry(id: JobId) = act {
        engine.retry(id)
        requestTransfers()
    }

    fun cancel(id: JobId) = act { engine.cancel(id) }

    fun clearFinished() = act { account ->
        jobs.value.orEmpty()
            .filter { it.state == TransferState.COMPLETED || it.state == TransferState.CANCELLED }
            .forEach { engine.discardRestored(it) }
        transfers.clearFinished(account.id)
    }

    /** Files ready to be handed to another app, until [shared] is called. */
    val sharing: StateFlow<Shareable?> field = MutableStateFlow(null)

    /**
     * Downloads files, and then offers them to other apps. This sends copies: nobody gets access to the channel, and
     * what was sent cannot be taken back.
     */
    fun share(ids: Set<FileId>) = act { account ->
        val files = listing.value?.files.orEmpty().filter { it.id in ids }
            .ifEmpty { listOfNotNull(details.value?.entry?.takeIf { it.id in ids }) }
            .filter { it.isAvailable }
        if (files.isEmpty()) return@act say(Notice.NOTHING_TO_SHARE)
        clearSelection()
        showDetails(null)
        say(Notice.PREPARING_SHARE)
        val jobs = files.map { engine.fetch(account.id, it.version) { requestTransfers() } }
        val types = files.map { it.version.mimeType }.distinct()
        val kinds = types.map { it.substringBefore('/') }.distinct()
        sharing.value = Shareable(
            files.zip(jobs) { file, job -> SharedFile(job.localPath.toPath(), file.name) },
            types.singleOrNull() ?: kinds.singleOrNull()?.let { "$it/*" } ?: "*/*",
        )
    }

    fun shared() {
        sharing.value = null
    }

    /** Downloads made for looking at files, which go when the user stops looking. */
    private val looked = mutableMapOf<JobId, TransferJob>()

    /** The whole file, to be shown until [stopLooking]. Null if it cannot be had. */
    suspend fun original(version: FileVersion): Path? {
        val account = account ?: return null
        val kept = transfers.observeJobs(account.id).first().map { it.id }.toSet()
        return try {
            val job = engine.fetch(account.id, version) { requestTransfers() }
            if (job.id !in kept) looked[job.id] = job
            job.localPath.toPath()
        } catch (_: StorageException) {
            null
        }
    }

    fun stopLooking() = act {
        val done = looked.values.toList()
        looked.clear()
        done.forEach { engine.forgetRestored(it) }
    }

    suspend fun preview(version: FileVersion): Path? = account?.let { previews.load(it.id, version) }

    fun report(notice: Notice) {
        messageQueue.trySend(Message.Simple(notice))
    }

    private suspend fun say(notice: Notice) = messageQueue.send(Message.Simple(notice))

    fun checkStorage() = act {
        val report = sync.sync(it, complete = true)
        messageQueue.send(Message.Checked(report.entries, report.newlyMissing))
    }

    fun syncNow() = act {
        sync.sync(it)
        say(Notice.SYNCED)
    }

    fun signOut() {
        viewModelScope.launch {
            try {
                auth.signOut()
            } catch (e: AuthException) {
                messageQueue.send(Message.Text(e.message.orEmpty()))
            }
        }
    }

    private fun act(block: suspend (Account) -> Unit) {
        val account = account ?: return
        viewModelScope.launch {
            try {
                block(account)
            } catch (e: StorageException) {
                messageQueue.send(Message.Text(e.message.orEmpty()))
            } catch (e: LibraryException) {
                say(
                    when (e.reason) {
                        LibraryException.Reason.INVALID_NAME -> Notice.INVALID_NAME
                        LibraryException.Reason.NAME_TAKEN -> Notice.NAME_TAKEN
                        LibraryException.Reason.FOLDER_INTO_ITSELF -> Notice.FOLDER_INTO_ITSELF
                        LibraryException.Reason.NOT_FOUND -> Notice.NOT_FOUND
                    },
                )
            }
        }
    }
}
