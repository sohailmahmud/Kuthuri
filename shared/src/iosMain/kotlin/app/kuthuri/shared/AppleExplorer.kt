package app.kuthuri.shared

import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.FileLibrary
import app.kuthuri.domain.FileSort
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.Folder
import app.kuthuri.domain.Selection
import app.kuthuri.domain.SyncJournal
import app.kuthuri.domain.Tag
import app.kuthuri.domain.TransferJob
import app.kuthuri.domain.TransferStore
import app.kuthuri.transfers.PreviewStore
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.SyncEngine
import app.kuthuri.transfers.TransferEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath
import platform.Foundation.NSURL
import platform.Foundation.NSUserDefaults

/** The same with files and folders in place of ids, which Swift cannot name, and with URLs. */
class AppleExplorer internal constructor(
    auth: AuthGateway,
    coordinator: StorageCoordinator,
    library: FileLibrary,
    transfers: TransferStore,
    engine: TransferEngine,
    previews: PreviewStore,
    sync: SyncEngine,
    journal: SyncJournal,
    requestTransfers: () -> Unit,
    private val named: NamedFiles,
) : ExplorerModel(
    auth, coordinator, library, transfers, engine, previews, sync, journal, SavedViewSettings(),
    startWithPhotos = NSUserDefaults.standardUserDefaults.boolForKey(START_WITH_PHOTOS), requestTransfers,
) {
    fun openFolder(folder: Folder?) = open(folder?.id)

    /** False while [listing] is still about the place shown before. */
    fun isCurrent(listing: Listing) = listing.query == state.value.toQuery()

    fun filesIn(folder: Folder) = counts.value?.inFolder?.get(folder.id) ?: 0

    /** Where a selection can go: not into itself. */
    fun targets(folders: List<Folder>, forSelection: Boolean) =
        folders.asTree(except = if (forSelection) state.value.selection.folders else emptySet())

    fun chooseTag(tag: Tag?) = setTag(tag?.id)

    fun isChosen(tag: Tag) = state.value.tagId == tag.id

    fun showFile(file: FileEntry?) = showDetails(file?.id)

    // Selecting. Actions on what is selected end the selection.

    fun isSelected(file: FileEntry) = file.id in state.value.selection.files

    fun isSelected(folder: Folder) = folder.id in state.value.selection.folders

    fun toggleFile(file: FileEntry) = toggle(file.id)

    fun toggleFolder(folder: Folder) = toggle(folder.id)

    fun selectAll(files: List<FileEntry>, selected: Boolean) = select(files.map { it.id }.toSet(), selected)

    val hasSelectedFolders get() = state.value.selection.folders.isNotEmpty()

    /** Null unless exactly one item is selected. */
    val selectedName: String?
        get() {
            val selection = state.value.selection.takeIf { it.size == 1 } ?: return null
            return listing.value?.folders?.find { it.id in selection.folders }?.name
                ?: listing.value?.files?.find { it.id in selection.files }?.name
        }

    val areSelectedFavorites get() = listing.value?.files.orEmpty().filter(::isSelected).all { it.isFavorite }

    fun renameSelected(name: String) {
        val selection = state.value.selection
        selection.folders.firstOrNull()?.let { return renameFolder(it, name) }
        selection.files.firstOrNull()?.let { renameFile(it, name) }
        clearSelection()
    }

    fun favoriteSelected(favorite: Boolean) = setFavorite(state.value.selection.files, favorite)

    fun tagSelected(name: String) = addTag(state.value.selection.files, name)

    fun shareSelected() = share(state.value.selection.files)

    fun putSelected(target: Folder?, isCopy: Boolean) = put(state.value.selection, target?.id, isCopy)

    fun trashSelected() = trash(state.value.selection)

    fun restoreSelected() = restoreFromTrash(state.value.selection)

    fun deleteSelected() = deleteForever(state.value.selection)

    fun emptyTrash() = deleteForever(null)

    // One file.

    private fun only(file: FileEntry) = setOf(file.id)

    fun rename(file: FileEntry, name: String) = renameFile(file.id, name)

    fun setFavorite(file: FileEntry, favorite: Boolean) = setFavorite(only(file), favorite)

    fun addTag(file: FileEntry, name: String) = addTag(only(file), name)

    fun removeTag(file: FileEntry, tag: Tag) = removeTag(file.id, tag.id)

    fun shareFile(file: FileEntry) = share(only(file))

    fun putFile(file: FileEntry, target: Folder?, isCopy: Boolean) = put(Selection(only(file)), target?.id, isCopy)

    fun trashFile(file: FileEntry) = trash(Selection(only(file)))

    fun restoreFile(file: FileEntry) = restoreFromTrash(Selection(only(file)))

    // One folder.

    private fun only(folder: Folder) = Selection(folders = setOf(folder.id))

    fun renameFolder(folder: Folder, name: String) = renameFolder(folder.id, name)

    fun trashFolder(folder: Folder) = trash(only(folder))

    fun restoreFolder(folder: Folder) = restoreFromTrash(only(folder))

    fun addFiles(files: List<NSURL>, areCopies: Boolean) = add(picked(files, areCopies))

    fun addNewVersion(file: FileEntry, version: NSURL) = addVersion(file, picked(listOf(version), areCopies = false))

    // Transfers.

    fun retryJob(job: TransferJob) = retry(job.id)

    fun cancelJob(job: TransferJob) = cancel(job.id)

    /** The restored file, under its name. */
    fun url(job: TransferJob): NSURL = named.url(SharedFile(job.localPath.toPath(), job.version.name))

    fun urls(shareable: Shareable): List<NSURL> = shareable.files.map(named::url)

    /** Null if there is none. */
    @Throws(CancellationException::class)
    suspend fun previewFile(version: FileVersion): String? = preview(version)?.toString()

    /** The whole file under its name, until [stopLooking]. Null if it cannot be had. */
    @Throws(CancellationException::class)
    suspend fun originalFile(version: FileVersion): NSURL? =
        original(version)?.let { withContext(Dispatchers.IO) { named.url(SharedFile(it, version.name)) } }

    private class SavedViewSettings : ViewSettings {
        private val defaults = NSUserDefaults.standardUserDefaults

        override var sort: FileSort
            get() = FileSort.entries.find { it.name == defaults.stringForKey("sort") } ?: FileSort.NAME
            set(value) = defaults.setObject(value.name, "sort")

        override var grid: Boolean
            get() = defaults.boolForKey("grid")
            set(value) = defaults.setBool(value, "grid")
    }

    companion object {
        /** Also read and written by the settings screen. */
        const val START_WITH_PHOTOS = "startWithPhotos"
    }
}
