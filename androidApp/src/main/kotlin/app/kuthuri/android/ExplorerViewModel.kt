package app.kuthuri.android

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.content.edit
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
import java.io.File
import java.io.IOException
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
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Path

enum class Tab { FILES, PHOTOS, FAVORITES, TRASH, TRANSFERS }

/** Items picked up in one folder, waiting to be put down in another. */
data class Carried(val items: Selection, val isCopy: Boolean)

data class ExplorerState(
    val tab: Tab = Tab.FILES,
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
    /** While searching or filtering, results come from every folder and folders themselves are hidden. */
    val isFiltered get() = !search.isNullOrBlank() || category != null || tagId != null || conflictsOnly

    fun toQuery() = FileQuery(
        scope = when {
            tab == Tab.TRASH -> FileScope.Trash
            tab == Tab.FAVORITES || tab == Tab.PHOTOS || isFiltered -> FileScope.Everywhere
            else -> FileScope.In(folderId)
        },
        text = search.orEmpty(),
        category = category,
        mediaOnly = tab == Tab.PHOTOS,
        favoritesOnly = tab == Tab.FAVORITES,
        tagId = tagId,
        conflictsOnly = conflictsOnly,
        sort = if (tab == Tab.PHOTOS) FileSort.SHOWN else sort,
        descending = tab == Tab.PHOTOS || sort != FileSort.NAME,
        limit = limit,
    )

    companion object {
        const val PAGE = 200
    }
}

data class Shareable(val uris: List<Uri>, val type: String)

data class Listing(val folders: List<Folder>, val files: List<FileEntry>)

@OptIn(ExperimentalCoroutinesApi::class)
class ExplorerViewModel(
    private val app: Application,
    private val auth: AuthGateway,
    private val coordinator: StorageCoordinator,
    private val library: FileLibrary,
    private val transfers: TransferStore,
    private val engine: TransferEngine,
    private val previews: PreviewStore,
    private val sync: SyncEngine,
    private val journal: SyncJournal,
    private val documents: DocumentReader,
    appearance: Appearance,
) : ViewModel() {
    private val preferences = app.getSharedPreferences("explorer", Context.MODE_PRIVATE)
    private val account: Account? get() = (coordinator.status.value as? StorageStatus.Ready)?.account
    private val messageQueue = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageQueue.receiveAsFlow()

    val state: StateFlow<ExplorerState> field = MutableStateFlow(
        ExplorerState(
            tab = if (appearance.look.value.startWithPhotos) Tab.PHOTOS else Tab.FILES,
            sort = FileSort.entries.find { it.name == preferences.getString("sort", null) } ?: FileSort.NAME,
            grid = preferences.getBoolean("grid", false),
        ),
    )

    private data class Place(val tab: Tab, val folderId: FolderId?, val filtered: Boolean)

    val listing: StateFlow<Listing?> = forAccount { account ->
        combine(
            state.map { Place(it.tab, it.folderId, it.isFiltered) }.distinctUntilChanged().flatMapLatest { place ->
                when {
                    place.tab == Tab.TRASH && !place.filtered -> library.observeTrashedFolders(account.id)
                    place.tab == Tab.FILES && !place.filtered -> library.observeFolders(account.id, place.folderId)
                    else -> flowOf(emptyList())
                }
            },
            state.map { it.toQuery() }.distinctUntilChanged().flatMapLatest { library.observeFiles(account.id, it) },
            ::Listing,
        )
    }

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

    fun open(tab: Tab) = state.update {
        it.copy(
            tab = tab, search = null, category = null, tagId = null, conflictsOnly = false,
            selection = Selection(), limit = ExplorerState.PAGE,
            // Tapping the current tab returns to its top.
            folderId = if (tab == it.tab) null else it.folderId,
            carried = it.carried?.takeIf { _ -> tab == Tab.FILES },
        )
    }

    fun open(folderId: FolderId?) = state.update {
        it.copy(tab = Tab.FILES, folderId = folderId, selection = Selection(), limit = ExplorerState.PAGE)
    }

    fun setSearch(text: String?) = state.update { it.copy(search = text, limit = ExplorerState.PAGE) }

    fun setCategory(category: FileCategory?) = state.update { it.copy(category = category, limit = ExplorerState.PAGE) }

    fun setTag(id: TagId?) = state.update { it.copy(tagId = id, limit = ExplorerState.PAGE) }

    fun setConflictsOnly(only: Boolean) =
        state.update { it.copy(conflictsOnly = only, limit = ExplorerState.PAGE) }

    fun showConflicts() {
        open(Tab.FILES)
        setConflictsOnly(true)
    }

    fun setSort(sort: FileSort) {
        state.update { it.copy(sort = sort, limit = ExplorerState.PAGE) }
        preferences.edit { putString("sort", sort.name) }
    }

    fun setGrid(grid: Boolean) {
        state.update { it.copy(grid = grid) }
        preferences.edit { putBoolean("grid", grid) }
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

    fun createFolder(name: String) = act { library.createFolder(it.id, state.value.folderId, name, Clock.System.now()) }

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
            tab = Tab.FILES, carried = Carried(items, isCopy), selection = Selection(), detailsOf = null, search = null,
            category = null, tagId = null, conflictsOnly = false,
        )
    }

    fun dropCarried() = state.update { it.copy(carried = null) }

    fun putDown() = act { account ->
        val (items, isCopy) = state.value.carried ?: return@act
        val target = state.value.folderId
        if (isCopy) {
            for (id in items.files) {
                val file = library.observeDetails(account.id, id).firstOrNull()?.entry ?: continue
                engine.enqueueCopy(account.id, file.version, file.name, target)
            }
            TransferWorker.enqueue(app)
            messageQueue.send(app.getString(R.string.copy_started))
        } else {
            library.move(account.id, items, target)
        }
        dropCarried()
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
        TransferWorker.enqueue(app)
    }

    // Transfers.

    fun add(uris: List<Uri>) {
        // Where the user was when they chose the files, even if they move on while these are being read.
        val folder = state.value.folderId.takeIf { state.value.tab == Tab.FILES }
        store(uris) { account, source -> engine.enqueueUpload(account.id, source, folder) }
    }

    private fun store(uris: List<Uri>, enqueue: suspend (Account, UploadSource) -> Unit) {
        val account = account ?: return
        viewModelScope.launch {
            for (uri in uris) {
                val source = documents.describe(uri)
                try {
                    enqueue(account, source)
                    TransferWorker.enqueue(app)
                } catch (e: StorageException) {
                    messageQueue.send(app.getString(R.string.add_failed, source.name, e.message))
                } catch (_: IOException) {
                    reportUnreadable(source.name)
                } catch (_: SecurityException) {
                    reportUnreadable(source.name)
                }
            }
        }
    }

    private suspend fun reportUnreadable(name: String) =
        messageQueue.send(app.getString(R.string.add_failed, name, app.getString(R.string.unreadable_file)))

    /** Stores a chosen document as the newest version of [file]. */
    fun addVersion(file: FileEntry, uri: Uri) = store(listOf(uri)) { account, source ->
        engine.enqueueUpload(account.id, source, replaces = file)
    }

    /** Makes an earlier or conflicting version the current one. The others stay in the history. */
    fun useVersion(file: FileEntry, version: FileVersion) = act {
        engine.enqueueRevert(it.id, file, version)
        TransferWorker.enqueue(app)
        messageQueue.send(app.getString(R.string.version_chosen))
    }

    fun download(version: FileVersion) = act {
        engine.enqueueRestore(it.id, version.id)
        TransferWorker.enqueue(app)
        showDetails(null)
        messageQueue.send(app.getString(R.string.download_started))
    }

    fun retry(id: JobId) = act {
        engine.retry(id)
        TransferWorker.enqueue(app)
    }

    fun cancel(id: JobId) = act { engine.cancel(id) }

    fun clearFinished() = act { account ->
        jobs.value.orEmpty()
            .filter { it.state == TransferState.COMPLETED || it.state == TransferState.CANCELLED }
            .forEach { engine.discardRestored(it) }
        transfers.clearFinished(account.id)
    }

    /** A link that lets one chosen app read a restored file. */
    fun shareableUri(job: TransferJob): Uri =
        FileProvider.getUriForFile(app, "${app.packageName}.files", File(job.localPath), job.version.name)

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
        if (files.isEmpty()) return@act report(R.string.nothing_to_share)
        clearSelection()
        showDetails(null)
        report(R.string.preparing_share)
        val jobs = files.map { engine.fetch(account.id, it.version) { TransferWorker.enqueue(app) } }
        val types = files.map { it.version.mimeType }.distinct()
        val kinds = types.map { it.substringBefore('/') }.distinct()
        sharing.value = Shareable(
            files.zip(jobs) { file, job ->
                FileProvider.getUriForFile(app, "${app.packageName}.files", File(job.localPath), file.name)
            },
            types.singleOrNull() ?: kinds.singleOrNull()?.let { "$it/*" } ?: "*/*",
        )
    }

    fun shared() {
        sharing.value = null
    }

    fun export(id: JobId, target: Uri) = act {
        val job = transfers.find(id) ?: return@act
        val saved = withContext(Dispatchers.IO) {
            try {
                // "wt" truncates, in case an existing longer file was chosen.
                app.contentResolver.openOutputStream(target, "wt")?.use { out ->
                    File(job.localPath).inputStream().use { it.copyTo(out) }
                } != null
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }
        messageQueue.send(app.getString(if (saved) R.string.saved else R.string.save_failed))
    }

    suspend fun preview(version: FileVersion): Path? = account?.let { previews.load(it.id, version) }

    fun report(message: Int) {
        messageQueue.trySend(app.getString(message))
    }

    fun checkStorage() = act {
        val report = sync.sync(it, complete = true)
        messageQueue.send(app.getString(R.string.check_result, report.entries, report.newlyMissing))
    }

    fun syncNow() = act {
        sync.sync(it)
        messageQueue.send(app.getString(R.string.synced))
    }

    fun signOut() {
        viewModelScope.launch {
            try {
                auth.signOut()
            } catch (e: AuthException) {
                messageQueue.send(e.message.orEmpty())
            }
        }
    }

    private fun act(block: suspend (Account) -> Unit) {
        val account = account ?: return
        viewModelScope.launch {
            try {
                block(account)
            } catch (e: StorageException) {
                messageQueue.send(e.message.orEmpty())
            } catch (e: LibraryException) {
                report(
                    when (e.reason) {
                        LibraryException.Reason.INVALID_NAME -> R.string.invalid_name
                        LibraryException.Reason.NAME_TAKEN -> R.string.name_taken
                        LibraryException.Reason.FOLDER_INTO_ITSELF -> R.string.folder_into_itself
                        LibraryException.Reason.NOT_FOUND -> R.string.not_found
                    },
                )
            }
        }
    }
}
