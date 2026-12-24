package app.kuthuri.android

import android.graphics.BitmapFactory
import android.text.format.Formatter
import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kuthuri.domain.FileCategory
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.FileSort
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.Folder
import app.kuthuri.domain.Selection
import app.kuthuri.shared.ExplorerState
import app.kuthuri.shared.Listing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What touching files and folders does, wherever they are shown. */
class Touch(private val viewModel: ExplorerViewModel, val state: ExplorerState, val isInTrash: Boolean = false) {
    private val nav get() = viewModel.navigator
    val isSelecting get() = nav.isSelecting

    fun tap(file: FileEntry) {
        if (isSelecting) return viewModel.toggle(file.id)
        // Files in the trash are not opened.
        if (isInTrash) return
        val category = FileCategory.of(file.version.mimeType)
        if ((category == FileCategory.IMAGE || category == FileCategory.VIDEO) && !file.hasConflict) nav.viewed = file else viewModel.showDetails(file.id)
    }

    fun tap(folder: Folder) {
        if (isSelecting) viewModel.toggle(folder.id) else if (!isInTrash) nav.open(Place.Inside(folder))
    }

    private fun select(toggle: () -> Unit) = if (isSelecting) null else Entry(R.string.select, R.drawable.i_check) {
        nav.isSelecting = true
        toggle()
    }

    fun menu(file: FileEntry): Array<List<Entry>> {
        val only = setOf(file.id)
        val select = select { viewModel.toggle(file.id) }
        if (isInTrash) return arrayOf(listOfNotNull(Entry(R.string.restore, R.drawable.i_clock) { viewModel.restoreFromTrash(Selection(only)) }, select))
        return arrayOf(
            listOfNotNull(
                Entry(R.string.details, R.drawable.i_info) { viewModel.showDetails(file.id) },
                Entry(R.string.share, R.drawable.i_share) { viewModel.share(only) }.takeIf { file.isAvailable },
                Entry(if (file.isFavorite) R.string.unfavorite else R.string.favorite, R.drawable.i_star) { viewModel.setFavorite(only, !file.isFavorite) },
                Entry(R.string.rename, R.drawable.i_edit) { nav.prompt = Prompt.RenameFile(file) },
                select,
            ),
            listOf(Entry(R.string.move_to_trash, R.drawable.i_trash, isDangerous = true) { viewModel.trash(Selection(only)) }),
        )
    }

    fun menu(folder: Folder): Array<List<Entry>> {
        val only = Selection(folders = setOf(folder.id))
        val select = select { viewModel.toggle(folder.id) }
        if (isInTrash) return arrayOf(listOfNotNull(Entry(R.string.restore, R.drawable.i_clock) { viewModel.restoreFromTrash(only) }, select))
        return arrayOf(
            listOfNotNull(Entry(R.string.rename, R.drawable.i_edit) { nav.prompt = Prompt.RenameFolder(folder) }, select),
            listOf(Entry(R.string.move_to_trash, R.drawable.i_trash, isDangerous = true) { viewModel.trash(only) }),
        )
    }

    fun restore(items: Selection) = viewModel.restoreFromTrash(items)
}

/** Opens [menu] when held. */
@Composable
fun Touchable(isSelected: Boolean, onTap: () -> Unit, menu: () -> Array<List<Entry>>, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    Box(
        modifier.combinedClickable(onLongClickLabel = stringResource(R.string.more), onLongClick = { isOpen = true }, onClick = onTap)
            .semantics { selected = isSelected },
    ) {
        content()
        if (isOpen) Menu(true, { isOpen = false }, *menu())
    }
}

/** A line for something with a picture. */
@Composable
private fun PictureLine(
    name: String, isSelected: Boolean, touch: Touch, picture: @Composable () -> Unit, note: @Composable () -> Unit, end: @Composable () -> Unit,
) = Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 14.dp, vertical = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
    if (touch.isSelecting) Mark(isSelected)
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(9.dp)), Alignment.Center) { picture() }
    Column(Modifier.weight(1f)) {
        Text(name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        note()
    }
    end()
}

@Composable
private fun FolderLine(folder: Folder, count: Int?, touch: Touch, modifier: Modifier) {
    val isSelected = folder.id in touch.state.selection.folders
    Touchable(isSelected, { touch.tap(folder) }, { touch.menu(folder) }, modifier) {
        PictureLine(
            folder.name, isSelected, touch, { Symbol(R.drawable.i_folder, tint = MaterialTheme.colorScheme.primary) },
            { if (count != null) Note(pluralStringResource(R.plurals.files, count, count)) },
        ) {
            if (touch.isInTrash && !touch.isSelecting) Link(stringResource(R.string.restore)) { touch.restore(Selection(folders = setOf(folder.id))) }
            else if (!touch.isSelecting) Chevron()
        }
    }
}

@Composable
private fun FileLine(file: FileEntry, touch: Touch, viewModel: ExplorerViewModel, modifier: Modifier) {
    val isSelected = file.id in touch.state.selection.files
    Touchable(isSelected, { touch.tap(file) }, { touch.menu(file) }, modifier) {
        PictureLine(file.name, isSelected, touch, { Preview(file.version, viewModel) }, { FileNote(file) }) {
            if (touch.isInTrash && !touch.isSelecting) Link(stringResource(R.string.restore)) { touch.restore(Selection(setOf(file.id))) }
            else if (file.isFavorite) Symbol(R.drawable.i_star, Modifier.padding(3.dp), stringResource(R.string.favorite), MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun FileNote(file: FileEntry) = when {
    file.hasConflict -> Note(stringResource(R.string.conflicting), isProblem = true, maxLines = 1)
    file.isAvailable -> Note(formatSize(file.version.sizeBytes), maxLines = 1)
    else -> Note(stringResource(R.string.unavailable), isProblem = true, maxLines = 1)
}

/** A picture with its name below. */
@Composable
fun Tile(
    name: String, isSelected: Boolean, isSelecting: Boolean, onTap: () -> Unit, menu: () -> Array<List<Entry>>, note: @Composable () -> Unit,
    picture: @Composable () -> Unit,
) = Touchable(isSelected, onTap, menu, Modifier.clip(RoundedCornerShape(18.dp))) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surface), Alignment.Center) {
            Box(Modifier.fillMaxSize().alpha(if (isSelected) 0.7f else 1f), Alignment.Center) { picture() }
            if (isSelecting) Mark(isSelected, Modifier.align(Alignment.BottomEnd).padding(8.dp), onPicture = true)
        }
        Text(
            name, Modifier.padding(top = 7.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium,
        )
        note()
    }
}

/** Folders and files as pictures, or as lines on one card. */
private fun LazyGridScope.items(listing: Listing, touch: Touch, viewModel: ExplorerViewModel, counts: (Folder) -> Int?, asGrid: Boolean) {
    val (_, folders, files) = listing
    val total = folders.size + files.size
    if (!asGrid) {
        lines(folders, 0, total, touch, counts)
        lines(files, folders.size, total, touch, viewModel)
        return
    }
    itemsIndexed(folders, { _, it -> it.id.value }) { _, folder ->
        Tile(folder.name, folder.id in touch.state.selection.folders, touch.isSelecting, { touch.tap(folder) }, { touch.menu(folder) }, {
            counts(folder)?.let { Note(pluralStringResource(R.plurals.files, it, it), maxLines = 1) }
        }) { Symbol(R.drawable.i_folder, Modifier.size(46.dp), tint = MaterialTheme.colorScheme.primary) }
    }
    itemsIndexed(files, { _, it -> it.id.value }) { _, file ->
        Tile(file.name, file.id in touch.state.selection.files, touch.isSelecting, { touch.tap(file) }, { touch.menu(file) }, { FileNote(file) }) {
            Preview(file.version, viewModel, iconSize = 44)
        }
    }
}

private fun LazyGridScope.lines(folders: List<Folder>, before: Int, total: Int, touch: Touch, counts: (Folder) -> Int?) =
    itemsIndexed(folders, { _, it -> it.id.value }, { _, _ -> GridItemSpan(maxLineSpan) }) { index, folder ->
        FolderLine(folder, counts(folder), touch, Modifier.partOfGroup(before + index, total))
    }

private fun LazyGridScope.lines(files: List<FileEntry>, before: Int, total: Int, touch: Touch, viewModel: ExplorerViewModel) =
    itemsIndexed(files, { _, it -> it.id.value }, { _, _ -> GridItemSpan(maxLineSpan) }) { index, file ->
        FileLine(file, touch, viewModel, Modifier.partOfGroup(before + index, total))
    }

fun LazyGridScope.whole(key: String, content: @Composable () -> Unit) = item(key, { GridItemSpan(maxLineSpan) }) { content() }

@Composable
fun LargeTitle(text: String) = Text(
    text, Modifier.padding(start = 4.dp, bottom = 12.dp).semantics { heading() }, style = MaterialTheme.typography.headlineLarge,
)

/** Whether the large title has scrolled away, so that the bar shows it instead. */
@Composable
fun LazyGridState.hasLeftTop(): Boolean = remember(this) { derivedStateOf { firstVisibleItemIndex > 0 } }.value

@Composable
private fun rememberCounts(viewModel: ExplorerViewModel): (Folder) -> Int? {
    val counts by viewModel.counts.collectAsStateWithLifecycle()
    return { folder -> counts?.let { it.inFolder[folder.id] ?: 0 } }
}

/** The first page of Files: places, folders, files that are in no folder, and tags. */
@Composable
fun FilesPage(state: ExplorerState, listing: Listing?, showsPlaces: Boolean, viewModel: ExplorerViewModel) {
    val nav = viewModel.navigator
    val counts by viewModel.counts.collectAsStateWithLifecycle()
    val overview by viewModel.overview.collectAsStateWithLifecycle()
    val tags by viewModel.tags.collectAsStateWithLifecycle()
    val inFolder = rememberCounts(viewModel)
    val scroll = rememberLazyGridState()
    LoadMoreNearEnd(scroll, viewModel)
    val touch = Touch(viewModel, state)
    Screen(
        if (nav.isSelecting) stringResource(R.string.selected_count, state.selection.size) else stringResource(R.string.files),
        nav.isSelecting || scroll.hasLeftTop(),
        { if (nav.isSelecting) SelectionLeading(listing, state, viewModel) },
        {
            if (nav.isSelecting) return@Screen SelectionTrailing(nav)
            Pill { AddMenu(viewModel, canAddFolder = true) }
            Pill { AccountButtons(viewModel) }
        },
    ) { room ->
        LazyVerticalGrid(GridCells.Fixed(1), Modifier.fillMaxSize(), scroll, room) {
            whole("title") { LargeTitle(stringResource(R.string.files)) }
            if (!nav.isSelecting) {
                val conflicts = overview?.conflicts ?: 0
                if (showsPlaces || conflicts > 0) {
                    whole("places") {
                        Group(inset = 60) {
                            if (showsPlaces) {
                                for ((place, number) in listOf(
                                    Place.Fixed.RECENT to null, Place.Fixed.FAVORITES to counts?.favorites, Place.Fixed.TRASH to counts?.trash,
                                )) {
                                    Line(stringResource(place.label), icon = place.icon, value = number?.takeIf { it > 0 }?.toString(), opens = true, onClick = { nav.open(place) })
                                }
                            }
                            if (conflicts > 0) {
                                Line(
                                    stringResource(R.string.conflicting), icon = R.drawable.i_warn, value = conflicts.toString(), opens = true,
                                    note = stringResource(R.string.conflicting_note), onClick = { nav.open(Place.Fixed.CONFLICTS) },
                                )
                            }
                        }
                    }
                }
            }
            if (listing != null) {
                whole("folders") { Heading(stringResource(R.string.folders)) { if (!nav.isSelecting) Link(stringResource(R.string.new_folder)) { nav.prompt = Prompt.NewFolder } } }
                lines(listing.folders, 0, listing.folders.size, touch, inFolder)
                if (listing.folders.isEmpty()) whole("none") { Group { Line(stringResource(R.string.no_folders), color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                if (listing.files.isNotEmpty()) {
                    whole("loose") { Heading(stringResource(R.string.loose_files)) }
                    lines(listing.files, 0, listing.files.size, touch, viewModel)
                }
            }
            if (!nav.isSelecting && showsPlaces && !tags.isNullOrEmpty()) {
                whole("tags") {
                    Column {
                        Heading(stringResource(R.string.tags))
                        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                            for (tag in tags.orEmpty()) Chip(tag.name, icon = R.drawable.i_tag) { nav.open(Place.Tagged(tag)) }
                        }
                    }
                }
            }
        }
    }
}

/** What is in a folder, or in one of the other places. */
@Composable
fun PlacePage(place: Place, state: ExplorerState, listing: Listing?, viewModel: ExplorerViewModel) {
    val nav = viewModel.navigator
    val isInTrash = place == Place.Fixed.TRASH
    val isFolder = place is Place.Inside
    val scroll = rememberLazyGridState()
    val inFolder = rememberCounts(viewModel)
    val folders by viewModel.allFolders.collectAsStateWithLifecycle()
    LoadMoreNearEnd(scroll, viewModel)
    val touch = Touch(viewModel, state, isInTrash)
    val isEmpty = listing != null && listing.folders.isEmpty() && listing.files.isEmpty()
    val title = when (place) {
        is Place.Fixed -> stringResource(place.label)
        // It may have been renamed since.
        is Place.Inside -> folders?.find { it.id == place.folder.id }?.name ?: place.folder.name
        is Place.Tagged -> "#${place.tag.name}"
    }
    Screen(
        if (nav.isSelecting) stringResource(R.string.selected_count, state.selection.size) else title,
        leading = { if (nav.isSelecting) SelectionLeading(listing, state, viewModel) else Pill { PillButton(R.drawable.i_back, R.string.back, onClick = nav::back) } },
        trailing = {
            if (nav.isSelecting) return@Screen SelectionTrailing(nav)
            if (isInTrash && !isEmpty) Pill { PillText(stringResource(R.string.empty_trash_short), color = MaterialTheme.colorScheme.error) { nav.prompt = Prompt.EmptyTrash } }
            Pill {
                if (isFolder) AddMenu(viewModel, canAddFolder = true)
                PillMenu(
                    groups = arrayOf(
                        listOf(Entry(R.string.select, R.drawable.i_check, enabled = !isEmpty) { nav.isSelecting = true }),
                        if (isInTrash) emptyList() else listOf(
                            if (state.grid) Entry(R.string.list_view, R.drawable.i_list) { viewModel.setGrid(false) }
                            else Entry(R.string.grid_view, R.drawable.i_photo) { viewModel.setGrid(true) },
                        ),
                        // Recents have an order of their own.
                        if (isInTrash || place == Place.Fixed.RECENT) emptyList() else {
                            listOf(FileSort.NAME to R.string.sort_name, FileSort.ADDED to R.string.sort_added, FileSort.SIZE to R.string.sort_size)
                                .map { (sort, label) -> Entry(label, R.drawable.i_check.takeIf { state.sort == sort }) { viewModel.setSort(sort) } }
                        },
                    ),
                )
            }
        },
    ) { room ->
        if (isEmpty) return@Screen EmptyPlace(place, Modifier.padding(room))
        val asGrid = state.grid && !isInTrash
        LazyVerticalGrid(
            if (asGrid) GridCells.Adaptive(104.dp) else GridCells.Fixed(1), Modifier.fillMaxSize(), scroll, room,
            verticalArrangement = Arrangement.spacedBy(if (asGrid) 18.dp else 0.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isInTrash) whole("about") { Footnote(stringResource(R.string.trash_explanation), Modifier.padding(bottom = 14.dp)) }
            if (listing != null) items(listing, touch, viewModel, if (isInTrash) { _ -> null } else inFolder, asGrid)
        }
    }
}

@Composable
private fun EmptyPlace(place: Place, modifier: Modifier) {
    val (title, text) = when (place) {
        Place.Fixed.RECENT -> R.string.empty_recents to R.string.empty_recents_text
        Place.Fixed.FAVORITES -> R.string.empty_favorites to R.string.empty_favorites_text
        Place.Fixed.TRASH -> R.string.empty_trash to R.string.empty_trash_text
        Place.Fixed.CONFLICTS -> R.string.empty_conflicts to R.string.empty_conflicts_text
        is Place.Tagged -> R.string.empty_tag to R.string.empty_tag_text
        is Place.Inside -> R.string.empty_folder to R.string.empty_folder_text
    }
    EmptyPage(stringResource(title), stringResource(text), modifier)
}

@Composable
fun SearchPage(state: ExplorerState, listing: Listing?, viewModel: ExplorerViewModel) {
    val nav = viewModel.navigator
    val tags by viewModel.tags.collectAsStateWithLifecycle()
    val inFolder = rememberCounts(viewModel)
    val scroll = rememberLazyGridState()
    if (nav.isSearching) LoadMoreNearEnd(scroll, viewModel)
    val touch = Touch(viewModel, state)
    val field = rememberTextFieldState(nav.searchText)
    LaunchedEffect(Unit) { snapshotFlow { field.text.toString() }.collect { if (it != nav.searchText) nav.search(it) } }
    // Cleared by going back.
    LaunchedEffect(nav.searchText) { if (nav.searchText != field.text.toString()) field.edit { replace(0, length, nav.searchText) } }
    Screen(
        if (nav.isSelecting) stringResource(R.string.selected_count, state.selection.size) else stringResource(R.string.search),
        nav.isSelecting || scroll.hasLeftTop(),
        { if (nav.isSelecting) SelectionLeading(listing, state, viewModel) },
        {
            if (nav.isSelecting) return@Screen SelectionTrailing(nav)
            Pill {
                if (nav.isSearching) PillMenu(groups = arrayOf(listOf(Entry(R.string.select, R.drawable.i_check) { nav.isSelecting = true })))
                AccountButtons(viewModel)
            }
        },
    ) { room ->
        LazyVerticalGrid(GridCells.Fixed(1), Modifier.fillMaxSize().imePadding(), scroll, room) {
            whole("title") { LargeTitle(stringResource(R.string.search)) }
            whole("field") {
                val label = stringResource(R.string.search_hint)
                val colors = MaterialTheme.colorScheme
                Row(Modifier.clip(CircleShape).background(colors.surface).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Symbol(R.drawable.i_search, tint = colors.onSurfaceVariant)
                    BasicTextField(
                        field, Modifier.weight(1f).field(label), textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                        lineLimits = TextFieldLineLimits.SingleLine, cursorBrush = SolidColor(colors.primary),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search), decorator = { FieldBox(label, field.text.isEmpty(), it) },
                    )
                    if (field.text.isNotEmpty()) PillButton(R.drawable.i_x, R.string.clear) { field.edit { replace(0, length, "") } }
                }
            }
            if (!nav.isSearching) {
                whole("kinds") {
                    Column {
                        Heading(stringResource(R.string.browse))
                        Group(inset = 60) {
                            for ((category, label) in CATEGORIES) Line(stringResource(label), icon = category.icon, opens = true, onClick = { nav.search(category = category) })
                        }
                        if (!tags.isNullOrEmpty()) {
                            Heading(stringResource(R.string.tags))
                            Group(inset = 60) {
                                for (tag in tags.orEmpty()) Line(tag.name, icon = R.drawable.i_tag, opens = true, onClick = { nav.open(Place.Tagged(tag)) })
                            }
                        }
                        Footnote(stringResource(R.string.search_note))
                    }
                }
                return@LazyVerticalGrid
            }
            whole("filters") {
                Row(Modifier.padding(top = 12.dp).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                    Chip(stringResource(R.string.all), nav.category == null) { nav.search(category = null) }
                    for ((category, label) in CATEGORIES) Chip(stringResource(label), nav.category == category) { nav.search(category = category) }
                }
            }
            if (listing == null) return@LazyVerticalGrid
            if (listing.folders.isEmpty() && listing.files.isEmpty()) {
                whole("nothing") {
                    Column(Modifier.fillMaxWidth().padding(top = 60.dp), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.no_results), style = MaterialTheme.typography.headlineSmall)
                        Note(stringResource(R.string.no_results_text))
                    }
                }
            }
            if (listing.folders.isNotEmpty()) {
                whole("folders") { Heading(stringResource(R.string.folders)) }
                lines(listing.folders, 0, listing.folders.size, touch, inFolder)
            }
            if (listing.files.isNotEmpty()) {
                whole("files") { Heading(stringResource(R.string.files)) }
                lines(listing.files, 0, listing.files.size, touch, viewModel)
            }
        }
    }
}

@Composable
fun LoadMoreNearEnd(scroll: LazyGridState, viewModel: ExplorerViewModel) = LaunchedEffect(scroll, viewModel) {
    snapshotFlow {
        val last = scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        scroll.layoutInfo.totalItemsCount to (last + 50 >= scroll.layoutInfo.totalItemsCount)
    }.collect { (_, nearEnd) -> if (nearEnd) viewModel.showMore() }
}

internal val CATEGORIES = listOf(
    FileCategory.IMAGE to R.string.images,
    FileCategory.VIDEO to R.string.videos,
    FileCategory.DOCUMENT to R.string.documents,
    FileCategory.AUDIO to R.string.audio,
    FileCategory.OTHER to R.string.other_files,
)

val FileCategory.icon: Int
    @DrawableRes get() = when (this) {
        FileCategory.IMAGE -> R.drawable.i_photo
        FileCategory.VIDEO -> R.drawable.i_film
        FileCategory.AUDIO -> R.drawable.i_play
        FileCategory.DOCUMENT -> R.drawable.i_doc
        FileCategory.OTHER -> R.drawable.i_zip
    }

@Composable
fun PlaceholderIcon(@DrawableRes icon: Int, size: Int = 24) = Box(
    Modifier.fillMaxSize().background(if (size > 24) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHigh), Alignment.Center,
) { Symbol(icon, Modifier.size(size.dp), tint = if (size > 24) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) }

/** Decoded previews, about 400 KB each. */
private val decoded = LruCache<String, ImageBitmap>(100)

@Composable
fun rememberPreview(version: FileVersion, viewModel: ExplorerViewModel): ImageBitmap? {
    val category = FileCategory.of(version.mimeType)
    val key = version.hash.hex
    val image by produceState(decoded[key], key) {
        if (value != null || (category != FileCategory.IMAGE && category != FileCategory.VIDEO)) return@produceState
        val path = viewModel.preview(version) ?: return@produceState
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(path.toString())?.asImageBitmap() }
            ?.also { decoded.put(key, it) }
    }
    return image
}

@Composable
fun Preview(version: FileVersion, viewModel: ExplorerViewModel, scale: ContentScale = ContentScale.Crop, iconSize: Int = 24) {
    val category = FileCategory.of(version.mimeType)
    val image = rememberPreview(version, viewModel) ?: return PlaceholderIcon(category.icon, iconSize)
    Box(contentAlignment = Alignment.Center) {
        Image(image, contentDescription = null, Modifier.fillMaxSize(), contentScale = scale)
        if (category == FileCategory.VIDEO) Symbol(R.drawable.i_play, tint = Color.White)
    }
}

@Composable
fun formatSize(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)
