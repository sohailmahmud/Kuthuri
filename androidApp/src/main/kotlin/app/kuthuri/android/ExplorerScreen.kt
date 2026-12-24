package app.kuthuri.android

import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kuthuri.domain.FileCategory
import app.kuthuri.domain.FileSort
import app.kuthuri.domain.Folder
import app.kuthuri.domain.Tag
import app.kuthuri.shared.Carried
import app.kuthuri.shared.ExplorerState
import app.kuthuri.shared.LibraryTab
import app.kuthuri.shared.Listing
import org.koin.androidx.compose.koinViewModel

/** A question or form shown over the explorer. */
private enum class Prompt { NEW_FOLDER, RENAME, TAG, SYNC, BACKUP, IMPORT, VAULT, STORAGE, APPEARANCE, ABOUT, DELETE_SELECTED, EMPTY_TRASH, SIGN_OUT }

@Composable
fun ExplorerScreen(viewModel: ExplorerViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val listing by viewModel.listing.collectAsStateWithLifecycle()
    val path by viewModel.path.collectAsStateWithLifecycle()
    val tags by viewModel.tags.collectAsStateWithLifecycle()
    val overview by viewModel.overview.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    var prompt by rememberSaveable { mutableStateOf<Prompt?>(null) }
    when (prompt) {
        Prompt.BACKUP -> return BackupScreen({ prompt = null })
        Prompt.IMPORT -> return ImportScreen({ prompt = null })
        Prompt.VAULT -> return VaultScreen({ prompt = null })
        Prompt.APPEARANCE -> return AppearanceScreen({ prompt = null })
        Prompt.ABOUT -> return AboutScreen({ prompt = null })
        Prompt.STORAGE -> return StatisticsScreen({ prompt = null }, {
            prompt = null
            viewModel.checkStorage()
        })
        else -> Unit
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { viewModel.add(it) }

    LaunchedEffect(viewModel) { viewModel.messages.collect { snackbar.showSnackbar(it.text(context)) } }

    ShareWhenReady(viewModel)

    val folders = path.orEmpty()
    BackHandler(state != ExplorerState(sort = state.sort, grid = state.grid, limit = state.limit)) {
        when {
            state.selection.size > 0 -> viewModel.clearSelection()
            state.search != null -> viewModel.setSearch(null)
            state.isFiltered -> {
                viewModel.setCategory(null)
                viewModel.setTag(null)
                viewModel.setConflictsOnly(false)
            }
            state.tab != LibraryTab.FILES -> viewModel.open(LibraryTab.FILES)
            state.folderId != null -> viewModel.open(folders.lastOrNull()?.parentId)
            else -> viewModel.dropCarried()
        }
    }

    Scaffold(
        topBar = {
            when {
                state.selection.size > 0 -> SelectionBar(state, listing, viewModel) { prompt = it }
                state.search != null -> SearchBar(state.search.orEmpty(), viewModel)
                else -> MainBar(state, folders, viewModel) { prompt = it }
            }
        },
        bottomBar = {
            Column {
                state.carried?.let { CarryBar(it, viewModel) }
                NavigationBar {
                    for ((tab, icon, label) in TABS) {
                        NavigationBarItem(
                            selected = state.tab == tab,
                            onClick = { viewModel.open(tab) },
                            icon = { Icon(painterResource(icon), contentDescription = null) },
                            // Large text would otherwise break the words, or push the icons out.
                            label = { Text(stringResource(label), maxLines = 1, autoSize = TextAutoSize.StepBased(5.sp, 12.sp)) },
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            if (state.tab == LibraryTab.FILES && state.selection.size == 0 && state.carried == null && !state.isFiltered) {
                AddButton({ pick.launch(arrayOf("*/*")) }, { prompt = Prompt.NEW_FOLDER })
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (state.tab == LibraryTab.TRANSFERS) {
                TransferList(viewModel)
            } else {
                val hasFilters = state.tab == LibraryTab.FILES || state.tab == LibraryTab.PHOTOS
                if (hasFilters && state.selection.size == 0 && state.carried == null) {
                    Filters(state, tags.orEmpty(), overview?.conflicts ?: 0, viewModel)
                }
                Box(Modifier.weight(1f)) { FileList(state, listing, viewModel) }
            }
        }
    }

    state.detailsOf?.let { DetailsSheet(viewModel) }
    prompt?.let { Prompts(it, state, listing, viewModel) { prompt = null } }
}

/** Opens the system's share sheet, but only while this screen is showing. */
@Composable
private fun ShareWhenReady(viewModel: ExplorerViewModel) {
    val context = LocalContext.current
    val ready by viewModel.sharing.collectAsStateWithLifecycle()
    LaunchedEffect(ready) {
        val (files, type) = ready ?: return@LaunchedEffect
        val uris = files.map(viewModel::shareableUri)
        viewModel.shared()
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        // Access is granted for what is in the clip.
        intent.clipData = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        context.startActivity(Intent.createChooser(intent.setType(type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
    }
}

private val TABS: List<Triple<LibraryTab, Int, Int>> = listOf(
    Triple(LibraryTab.FILES, R.drawable.ic_folder, R.string.files),
    Triple(LibraryTab.PHOTOS, R.drawable.ic_photo, R.string.photos),
    Triple(LibraryTab.FAVORITES, R.drawable.ic_star, R.string.favorites),
    Triple(LibraryTab.TRASH, R.drawable.ic_delete, R.string.trash),
    Triple(LibraryTab.TRANSFERS, R.drawable.ic_transfers, R.string.transfers),
)

@Composable
private fun Prompts(
    prompt: Prompt,
    state: ExplorerState,
    listing: Listing?,
    viewModel: ExplorerViewModel,
    onDone: () -> Unit,
) {
    val files = state.selection.files
    when (prompt) {
        Prompt.NEW_FOLDER -> NameDialog(R.string.new_folder, "", onDone, viewModel::createFolder)
        Prompt.RENAME -> {
            val folder = listing?.folders?.find { it.id in state.selection.folders }
            val file = listing?.files?.find { it.id in files }
            NameDialog(R.string.rename, folder?.name ?: file?.name.orEmpty(), onDone) { name ->
                when {
                    folder != null -> viewModel.renameFolder(folder.id, name)
                    file != null -> {
                        viewModel.renameFile(file.id, name)
                        viewModel.clearSelection()
                    }
                }
            }
        }
        Prompt.TAG -> NameDialog(R.string.add_tag, "", onDone) { viewModel.addTag(files, it) }
        Prompt.SYNC -> SyncSheet(viewModel, onDone)
        Prompt.BACKUP, Prompt.IMPORT, Prompt.VAULT, Prompt.STORAGE, Prompt.APPEARANCE, Prompt.ABOUT -> Unit // Fills the screen instead.
        Prompt.DELETE_SELECTED -> DeleteDialog(onDone) { viewModel.deleteForever(state.selection) }
        Prompt.EMPTY_TRASH -> DeleteDialog(onDone) { viewModel.deleteForever(null) }
        Prompt.SIGN_OUT -> ConfirmDialog(
            R.string.sign_out_question, R.string.sign_out_explanation, R.string.sign_out, onDone, viewModel::signOut,
        )
    }
}

@Composable
private fun DeleteDialog(onDone: () -> Unit, onConfirm: () -> Unit) = ConfirmDialog(
    R.string.delete_forever_question, R.string.delete_forever_explanation, R.string.delete_forever, onDone, onConfirm,
)

@Composable
private fun BarButton(@DrawableRes icon: Int, @StringRes label: Int, onClick: () -> Unit) =
    IconButton(onClick) { Icon(painterResource(icon), stringResource(label)) }

/** A button that opens a menu. Choosing an entry closes it. */
@Composable
fun Menu(entries: List<Pair<Int, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        BarButton(R.drawable.ic_more, R.string.more) { open = true }
        DropdownMenu(open, { open = false }) {
            for ((label, action) in entries) {
                DropdownMenuItem({ Text(stringResource(label)) }, {
                    open = false
                    action()
                })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainBar(state: ExplorerState, path: List<Folder>, viewModel: ExplorerViewModel, ask: (Prompt) -> Unit) {
    val folder = path.lastOrNull().takeIf { state.tab == LibraryTab.FILES }
    val title = folder?.name ?: stringResource(
        if (state.tab == LibraryTab.FILES) R.string.app_name else TABS.first { it.first == state.tab }.third,
    )
    TopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
            if (folder != null) BarButton(R.drawable.ic_back, R.string.back) { viewModel.open(folder.parentId) }
        },
        actions = {
            when (state.tab) {
                LibraryTab.FILES, LibraryTab.PHOTOS, LibraryTab.RECENT, LibraryTab.FAVORITES -> {
                    BarButton(R.drawable.ic_search, R.string.search) { viewModel.setSearch("") }
                    Menu(
                        // The timeline has an order and a layout of its own.
                        (if (state.tab == LibraryTab.PHOTOS) emptyList() else listOf(
                            (if (state.grid) R.string.list_view else R.string.grid_view) to
                                { viewModel.setGrid(!state.grid) },
                            R.string.sort_name to { viewModel.setSort(FileSort.NAME) },
                            R.string.sort_added to { viewModel.setSort(FileSort.ADDED) },
                            R.string.sort_size to { viewModel.setSort(FileSort.SIZE) },
                        )) + listOf(
                            R.string.vault to { ask(Prompt.VAULT) },
                            R.string.backup to { ask(Prompt.BACKUP) },
                            R.string.import_files to { ask(Prompt.IMPORT) },
                            R.string.sync to { ask(Prompt.SYNC) },
                            R.string.storage to { ask(Prompt.STORAGE) },
                            R.string.appearance to { ask(Prompt.APPEARANCE) },
                            R.string.about to { ask(Prompt.ABOUT) },
                            R.string.sign_out to { ask(Prompt.SIGN_OUT) },
                        ),
                    )
                }
                LibraryTab.TRASH -> TextButton({ ask(Prompt.EMPTY_TRASH) }) { Text(stringResource(R.string.empty_trash_action)) }
                LibraryTab.TRANSFERS ->
                    TextButton(viewModel::clearFinished) { Text(stringResource(R.string.clear_finished)) }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchBar(initial: String, viewModel: ExplorerViewModel) {
    val field = rememberTextFieldState(initial)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        focus.requestFocus()
        snapshotFlow { field.text.toString() }.collect(viewModel::setSearch)
    }
    TopAppBar(
        title = {
            TextField(field, Modifier.fillMaxWidth().focusRequester(focus), placeholder = {
                Text(stringResource(R.string.search_hint))
            })
        },
        navigationIcon = { BarButton(R.drawable.ic_back, R.string.back) { viewModel.setSearch(null) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionBar(state: ExplorerState, listing: Listing?, viewModel: ExplorerViewModel, ask: (Prompt) -> Unit) {
    val selection = state.selection
    TopAppBar(
        title = { Text(stringResource(R.string.selected_count, selection.size)) },
        navigationIcon = { BarButton(R.drawable.ic_close, R.string.close, viewModel::clearSelection) },
        actions = {
            if (state.tab == LibraryTab.TRASH) {
                TextButton({ viewModel.restoreFromTrash(selection) }) { Text(stringResource(R.string.restore)) }
                BarButton(R.drawable.ic_delete, R.string.delete_forever) { ask(Prompt.DELETE_SELECTED) }
                return@TopAppBar
            }
            BarButton(R.drawable.ic_delete, R.string.move_to_trash) { viewModel.trash(selection) }
            Menu(
                buildList {
                    add(R.string.move to { viewModel.pickUp(selection, isCopy = false) })
                    if (selection.size == 1) add(R.string.rename to { ask(Prompt.RENAME) })
                    // Folders cannot be copied, tagged or marked as favorites.
                    if (selection.folders.isEmpty()) {
                        add(R.string.share to { viewModel.share(selection.files) })
                        add(R.string.copy to { viewModel.pickUp(selection, isCopy = true) })
                        add(R.string.add_tag to { ask(Prompt.TAG) })
                        val favorite = listing?.files.orEmpty().filter { it.id in selection.files }.any { !it.isFavorite }
                        add((if (favorite) R.string.favorite else R.string.unfavorite) to
                            { viewModel.setFavorite(selection.files, favorite) })
                    }
                },
            )
        },
    )
}

@Composable
private fun CarryBar(carried: Carried, viewModel: ExplorerViewModel) {
    Surface(tonalElevation = 6.dp) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), Arrangement.SpaceBetween) {
            TextButton(viewModel::dropCarried) { Text(stringResource(R.string.cancel)) }
            TextButton(viewModel::putDown) {
                Text(stringResource(if (carried.isCopy) R.string.copy_here else R.string.move_here))
            }
        }
    }
}

@Composable
private fun AddButton(onAddFiles: () -> Unit, onNewFolder: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        ExtendedFloatingActionButton(
            text = { Text(stringResource(R.string.add)) },
            // The button hides its text from screen readers and relies on this label.
            icon = { Icon(painterResource(R.drawable.ic_add), stringResource(R.string.add)) },
            onClick = { open = true },
        )
        DropdownMenu(open, { open = false }) {
            for ((label, action) in listOf(R.string.add_files to onAddFiles, R.string.new_folder to onNewFolder)) {
                DropdownMenuItem({ Text(stringResource(label)) }, {
                    open = false
                    action()
                })
            }
        }
    }
}

@Composable
private fun Filters(state: ExplorerState, tags: List<Tag>, conflicts: Int, viewModel: ExplorerViewModel) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        if (state.tab == LibraryTab.PHOTOS) {
            CategoryChips(state, CATEGORIES.take(2), viewModel)
            return@Row
        }
        // Kept while selected, so that the filter can be switched off after the last conflict is settled.
        if (conflicts > 0 || state.conflictsOnly) {
            FilterChip(
                state.conflictsOnly, { viewModel.setConflictsOnly(!state.conflictsOnly) },
                { Text(stringResource(R.string.conflicting)) },
            )
        }
        CategoryChips(state, CATEGORIES, viewModel)
        for (tag in tags) {
            val selected = state.tagId == tag.id
            FilterChip(selected, { viewModel.setTag(tag.id.takeIf { !selected }) }, { Text("#${tag.name}") })
        }
    }
}

@Composable
private fun CategoryChips(state: ExplorerState, categories: List<Pair<FileCategory, Int>>, viewModel: ExplorerViewModel) {
    for ((category, label) in categories) {
        val selected = state.category == category
        FilterChip(selected, { viewModel.setCategory(category.takeIf { !selected }) }, { Text(stringResource(label)) })
    }
}

internal val CATEGORIES = listOf(
    FileCategory.IMAGE to R.string.images,
    FileCategory.VIDEO to R.string.videos,
    FileCategory.DOCUMENT to R.string.documents,
    FileCategory.AUDIO to R.string.audio,
    FileCategory.OTHER to R.string.other_files,
)
