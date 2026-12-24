package app.kuthuri.android

import androidx.annotation.DrawableRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kuthuri.domain.FileCategory
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.Folder
import app.kuthuri.domain.Selection
import app.kuthuri.domain.Tag
import app.kuthuri.shared.ExplorerModel
import app.kuthuri.shared.LibraryTab
import app.kuthuri.shared.Listing
import app.kuthuri.vault.VaultItem

/** The places people go every day. Each has a tab, or a line in the sidebar. */
enum class Area(@DrawableRes val icon: Int, val label: Int) {
    PHOTOS(R.drawable.i_photo, R.string.photos),
    FILES(R.drawable.i_folder, R.string.files),
    VAULT(R.drawable.i_lock, R.string.vault),
    SEARCH(R.drawable.i_search, R.string.search),
}

/** What can be opened inside Files. */
sealed interface Place {
    enum class Fixed(@DrawableRes val icon: Int, val label: Int) : Place {
        RECENT(R.drawable.i_clock, R.string.recents),
        FAVORITES(R.drawable.i_star, R.string.favorites),
        TRASH(R.drawable.i_trash, R.string.trash),
        CONFLICTS(R.drawable.i_warn, R.string.conflicting),
    }

    data class Tagged(val tag: Tag) : Place

    data class Inside(val folder: Folder) : Place
}

/** Screens shown over the main ones. */
enum class SheetKind { ACTIVITY, SETTINGS, BACKUP }

/** Items on their way to a folder that the user is choosing. */
data class Moving(val items: Selection, val isCopy: Boolean)

/** A question or form shown over everything. */
sealed interface Prompt {
    data object NewFolder : Prompt
    data object Tag : Prompt
    data object DeleteSelected : Prompt
    data object EmptyTrash : Prompt
    data class RenameFile(val file: FileEntry) : Prompt
    data class RenameFolder(val folder: Folder) : Prompt
}

/** Where the user is, as Router.swift on iOS. [model] lists files for one place at a time, and this tells it which. */
class Navigator(private val model: ExplorerModel, startWithPhotos: Boolean) {
    private val start = if (startWithPhotos) Area.PHOTOS else Area.FILES
    var area by mutableStateOf(start)
        private set
    private val path = mutableStateListOf<Place>()
    /** Folders opened from search results. */
    private val searchPath = mutableStateListOf<Place>()
    var searchText by mutableStateOf("")
        private set
    var category by mutableStateOf<FileCategory?>(null)
        private set
    var sheet by mutableStateOf<SheetKind?>(null)
    var prompt by mutableStateOf<Prompt?>(null)
    var moving by mutableStateOf<Moving?>(null)
    var isSelecting by mutableStateOf(false)
    /** The photo or video shown full screen. */
    var viewed by mutableStateOf<FileEntry?>(null)
    /** Forgotten when the vault locks. */
    var vaultItem by mutableStateOf<VaultItem?>(null)

    /** The place in sight, or null for the first page of an area. */
    val place get() = when (area) {
        Area.FILES -> path.lastOrNull()
        Area.SEARCH -> searchPath.lastOrNull()
        else -> null
    }

    val isSearching get() = searchText.isNotBlank() || category != null

    /** What each page showed last, so that going back shows it at once. */
    private val listings = mutableStateMapOf<Pair<Area, Place?>, Listing>()

    val listing get() = listings[area to place]

    /** The model answers a little later. Until then its listing is still about the place before. */
    fun received(listing: Listing) {
        if (area != Area.VAULT && listing.query == model.state.value.toQuery()) listings[area to place] = listing
    }

    fun go(to: Area) {
        // Tapping the current tab returns to its first page.
        if (to == area) stack?.clear()
        area = to
        arrived()
    }

    private val stack get() = when (area) {
        Area.FILES -> path
        Area.SEARCH -> searchPath
        else -> null
    }

    fun open(place: Place) {
        stack?.add(place)
        arrived()
    }

    fun back() {
        val left = place ?: return
        listings.remove(area to left)
        stack?.removeAt(stack!!.lastIndex)
        arrived()
    }

    /** Opens a place in Files from anywhere. */
    fun show(place: Place?) {
        sheet = null
        path.clear()
        if (place != null) path += place
        area = Area.FILES
        arrived()
    }

    fun search(text: String = searchText, category: FileCategory? = this.category) {
        searchText = text
        this.category = category
        if (area == Area.SEARCH && searchPath.isEmpty()) arrived()
    }

    val canGoBack get() = isSelecting || place != null || area == Area.SEARCH && isSearching || area != start

    /** What Android's back gesture does. */
    fun stepBack() = when {
        isSelecting -> endSelecting()
        place != null -> back()
        area == Area.SEARCH && isSearching -> search("", null)
        else -> go(start)
    }

    fun endSelecting() {
        isSelecting = false
        model.clearSelection()
    }

    fun reset() {
        sheet = null
        prompt = null
        moving = null
        viewed = null
        vaultItem = null
        path.clear()
        searchPath.clear()
        searchText = ""
        category = null
        listings.clear()
        area = start
        arrived()
    }

    private fun arrived() {
        isSelecting = false
        when (val place = place) {
            null -> when (area) {
                Area.PHOTOS -> model.open(LibraryTab.PHOTOS)
                Area.VAULT -> model.clearSelection()
                Area.FILES -> model.open(folderId = null)
                Area.SEARCH -> {
                    model.open(folderId = null)
                    model.setSearch(searchText.ifEmpty { null })
                    model.setCategory(category)
                }
            }
            Place.Fixed.RECENT -> model.open(LibraryTab.RECENT)
            Place.Fixed.FAVORITES -> model.open(LibraryTab.FAVORITES)
            Place.Fixed.TRASH -> model.open(LibraryTab.TRASH)
            Place.Fixed.CONFLICTS -> model.showConflicts()
            is Place.Inside -> model.open(place.folder.id)
            is Place.Tagged -> {
                model.open(folderId = null)
                model.setTag(place.tag.id)
            }
        }
    }
}
