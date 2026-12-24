package app.kuthuri.android

import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kuthuri.domain.TransferState
import app.kuthuri.shared.BackupActivity
import app.kuthuri.shared.ExplorerState
import app.kuthuri.shared.Listing
import app.kuthuri.vault.VaultStatus
import org.koin.compose.viewmodel.koinViewModel

/** The main screen: tabs on a phone, a sidebar on a tablet. */
@Composable
fun ExplorerScreen(viewModel: ExplorerViewModel = koinViewModel(), vault: VaultViewModel = koinViewModel()) {
    val nav = viewModel.navigator
    val state by viewModel.state.collectAsStateWithLifecycle()
    val listing by viewModel.listing.collectAsStateWithLifecycle()
    val vaultStatus by vault.status.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(listing) { listing?.let(nav::received) }
    LaunchedEffect(viewModel) { viewModel.messages.collect { snackbar.showSnackbar(it.text(context)) } }
    LaunchedEffect(vault) { vault.messages.collect { snackbar.showSnackbar(it.text(context)) } }
    // "Wrong password" would be confusing on an open vault.
    LaunchedEffect(vaultStatus) {
        snackbar.currentSnackbarData?.dismiss()
        if (vaultStatus !is VaultStatus.Unlocked) nav.vaultItem = null
    }
    ShareWhenReady(viewModel)

    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val isWide = maxWidth >= 840.dp && maxHeight >= 480.dp
        val isCovered = nav.sheet != null || state.detailsOf != null || nav.viewed != null || nav.moving != null || nav.vaultItem != null
        BackHandler(nav.canGoBack, nav::stepBack)
        // Screen readers must not wander behind a sheet.
        Box(if (isCovered) Modifier.clearAndSetSemantics {} else Modifier) {
            // The other side of the door.
            if (nav.area == Area.VAULT && vaultStatus is VaultStatus.Locked) {
                LightClock()
                KuthuriTheme(isDark = true) { Areas(nav, state, isWide, viewModel, vault, vaultStatus) }
            } else {
                Areas(nav, state, isWide, viewModel, vault, vaultStatus)
            }
        }
        nav.viewed?.let { PhotoViewer(it, viewModel) { nav.viewed = null } }
        when (nav.sheet) {
            SheetKind.ACTIVITY -> Sheet({ nav.sheet = null }) { ActivityPage(viewModel) }
            SheetKind.SETTINGS -> Sheet({ nav.sheet = null }) { SettingsPages(viewModel) }
            SheetKind.BACKUP -> Sheet({ nav.sheet = null }) { BackupPage(null) }
            null -> Unit
        }
        if (state.detailsOf != null) Sheet({ viewModel.showDetails(null) }) { DetailsPage(viewModel) }
        nav.vaultItem?.takeIf { vaultStatus is VaultStatus.Unlocked }?.let { Sheet({ nav.vaultItem = null }) { VaultItemPage(it, vault) } }
        nav.moving?.let { moving ->
            Sheet({ nav.moving = null }) {
                MovePage(moving, viewModel) {
                    nav.moving = null
                    nav.isSelecting = false
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding().padding(bottom = 84.dp)) {
            Snackbar(it, shape = RoundedCornerShape(22.dp), containerColor = MaterialTheme.colorScheme.onSurface, contentColor = MaterialTheme.colorScheme.surface)
        }
    }
    nav.prompt?.let { Prompts(it, state, viewModel) { nav.prompt = null } }
}

@Composable
private fun Areas(
    nav: Navigator, state: ExplorerState, isWide: Boolean, viewModel: ExplorerViewModel, vault: VaultViewModel, vaultStatus: VaultStatus?,
) = Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
    if (isWide) Sidebar(nav, viewModel)
    Box(Modifier.weight(1f)) {
        val pages = rememberSaveableStateHolder()
        val listing = nav.listing
        CompositionLocalProvider(LocalBottomRoom provides if (isWide && !nav.isSelecting) 0.dp else 74.dp) {
            // Each page keeps its own scroll position.
            pages.SaveableStateProvider("${nav.area} ${nav.place}") {
                when (nav.area) {
                    Area.PHOTOS -> PhotosPage(state, listing, viewModel)
                    Area.FILES -> nav.place?.let { PlacePage(it, state, listing, viewModel) } ?: FilesPage(state, listing, !isWide, viewModel)
                    Area.VAULT -> VaultPage(vaultStatus, vault) { nav.vaultItem = it }
                    Area.SEARCH -> nav.place?.let { PlacePage(it, state, listing, viewModel) } ?: SearchPage(state, listing, viewModel)
                }
            }
        }
        Box(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
            if (nav.isSelecting) SelectionActions(nav, state, listing, viewModel) else if (!isWide) Tabs(nav)
        }
    }
}

@Composable
private fun Tabs(nav: Navigator) = Row(Modifier.widthIn(max = 440.dp).selectableGroup(), Arrangement.spacedBy(10.dp)) {
    Row(Modifier.weight(1f).floating().padding(4.dp)) { for (area in Area.entries.dropLast(1)) Tab(nav, area, Modifier.weight(1f)) }
    val isOn = nav.area == Area.SEARCH
    Box(
        Modifier.size(62.dp).floating(color = if (isOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
            .selectable(isOn, role = Role.Tab) { nav.go(Area.SEARCH) },
        Alignment.Center,
    ) { Symbol(Area.SEARCH.icon, label = stringResource(Area.SEARCH.label), tint = if (isOn) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface) }
}

@Composable
private fun Tab(nav: Navigator, area: Area, modifier: Modifier) {
    val isOn = nav.area == area
    val colors = MaterialTheme.colorScheme
    val color = if (isOn) colors.primary else colors.onSurface
    Column(
        modifier.clip(CircleShape).background(if (isOn) colors.surfaceContainerHigh else colors.surface).selectable(isOn, role = Role.Tab) { nav.go(area) }
            .heightIn(min = 54.dp),
        Arrangement.spacedBy(2.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Symbol(area.icon, tint = color)
        // Large text would otherwise break the words, or push the symbols out.
        Text(stringResource(area.label), Modifier.padding(horizontal = 6.dp), color, style = MaterialTheme.typography.labelSmall, maxLines = 1, autoSize = TextAutoSize.StepBased(6.sp, 13.sp))
    }
}

@Composable
private fun Sidebar(nav: Navigator, viewModel: ExplorerViewModel) {
    val folders by viewModel.allFolders.collectAsStateWithLifecycle()
    val tags by viewModel.tags.collectAsStateWithLifecycle()

    @Composable
    fun line(icon: Int, label: String, isOn: Boolean, onClick: () -> Unit) {
        val colors = MaterialTheme.colorScheme
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (isOn) colors.primary else colors.surface)
                .selectable(isOn, role = Role.Tab, onClick = onClick).heightIn(min = 46.dp).padding(horizontal = 12.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            Symbol(icon, tint = if (isOn) colors.onPrimary else colors.primary)
            Text(label, color = if (isOn) colors.onPrimary else colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }

    @Composable
    fun title(text: Int) = Text(
        stringResource(text), Modifier.padding(start = 12.dp, top = 18.dp, bottom = 6.dp), MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.titleSmall,
    )
    Column(
        Modifier.systemBarsPadding().padding(12.dp).width(286.dp).fillMaxHeight().floating(RoundedCornerShape(26.dp))
            .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 16.dp),
    ) {
        for (area in listOf(Area.PHOTOS, Area.VAULT, Area.SEARCH)) line(area.icon, stringResource(area.label), nav.area == area) { nav.go(area) }
        title(R.string.files)
        val place = nav.place.takeIf { nav.area == Area.FILES }
        line(R.drawable.i_files, stringResource(R.string.all_files), nav.area == Area.FILES && place == null) { nav.show(null) }
        for (one in Place.Fixed.entries.dropLast(1)) line(one.icon, stringResource(one.label), place == one) { nav.show(one) }
        val top = folders.orEmpty().filter { it.parentId == null }
        if (top.isNotEmpty()) title(R.string.folders)
        for (folder in top) line(R.drawable.i_folder, folder.name, (place as? Place.Inside)?.folder?.id == folder.id) { nav.show(Place.Inside(folder)) }
        if (!tags.isNullOrEmpty()) title(R.string.tags)
        for (tag in tags.orEmpty()) line(R.drawable.i_tag, tag.name, (place as? Place.Tagged)?.tag?.id == tag.id) { nav.show(Place.Tagged(tag)) }
    }
}

/** On every main page, because both concern the whole app. */
@Composable
fun AccountButtons(viewModel: ExplorerViewModel, backups: BackupViewModel = koinViewModel()) {
    val jobs by viewModel.jobs.collectAsStateWithLifecycle()
    val profiles by backups.profiles.collectAsStateWithLifecycle()
    val hasFailed = jobs.orEmpty().any { it.state == TransferState.FAILED }
    val isBusy = jobs.orEmpty().any { it.state == TransferState.QUEUED || it.state == TransferState.RUNNING } ||
        profiles.orEmpty().any { it.activity == BackupActivity.RUNNING }
    val status = stringResource(if (hasFailed) R.string.activity_failed else if (isBusy) R.string.activity_busy else R.string.synced)
    val colors = MaterialTheme.colorScheme
    Box(Modifier.semantics(mergeDescendants = true) { stateDescription = status }) {
        PillButton(R.drawable.i_cloud, R.string.activity, tint = if (hasFailed) colors.error else if (isBusy) colors.primary else colors.onSurface) {
            viewModel.navigator.sheet = SheetKind.ACTIVITY
        }
    }
    PillButton(R.drawable.i_person, R.string.settings) { viewModel.navigator.sheet = SheetKind.SETTINGS }
}

/** While selecting, the bar only ends it. */
@Composable
fun SelectionLeading(listing: Listing?, state: ExplorerState, viewModel: ExplorerViewModel) {
    val files = listing?.files.orEmpty()
    // Only once everything has been loaded, or it would silently leave some out.
    if (files.isEmpty() || files.size >= state.limit) return
    val ids = files.map { it.id }.toSet()
    val all = state.selection.files.containsAll(ids)
    Pill { PillText(stringResource(if (all) R.string.select_none else R.string.select_all)) { viewModel.select(ids, !all) } }
}

@Composable
fun SelectionTrailing(nav: Navigator) = Pill(isMain = true) {
    PillText(stringResource(R.string.done), color = MaterialTheme.colorScheme.onPrimary, onClick = nav::endSelecting)
}

@Composable
private fun SelectionActions(nav: Navigator, state: ExplorerState, listing: Listing?, viewModel: ExplorerViewModel) {
    val selection = state.selection
    val some = selection.size > 0
    if (nav.place == Place.Fixed.TRASH) {
        return Row(Modifier.widthIn(max = 640.dp).fillMaxWidth(), Arrangement.SpaceBetween) {
            Pill {
                PillText(stringResource(R.string.restore), some) {
                    viewModel.restoreFromTrash(selection)
                    nav.isSelecting = false
                }
            }
            Pill { PillText(stringResource(R.string.delete_forever), some, MaterialTheme.colorScheme.error) { nav.prompt = Prompt.DeleteSelected } }
        }
    }
    // Folders cannot be copied, shared, tagged or marked as favorites.
    val onlyFiles = some && selection.folders.isEmpty()
    val makesFavorite = listing?.files.orEmpty().filter { it.id in selection.files }.any { !it.isFavorite }
    Row(Modifier.widthIn(max = 640.dp).fillMaxWidth(), Arrangement.SpaceBetween) {
        Pill {
            PillButton(R.drawable.i_share, R.string.share, onlyFiles) {
                viewModel.share(selection.files)
                nav.isSelecting = false
            }
        }
        Pill {
            PillButton(R.drawable.i_folder, R.string.move, some) { nav.moving = Moving(selection, isCopy = false) }
            PillButton(R.drawable.i_tag, R.string.add_tag, onlyFiles) { nav.prompt = Prompt.Tag }
            PillButton(R.drawable.i_star, if (makesFavorite || !onlyFiles) R.string.favorite else R.string.unfavorite, onlyFiles) {
                viewModel.setFavorite(selection.files, makesFavorite)
                nav.isSelecting = false
            }
            PillButton(R.drawable.i_copy, R.string.copy, onlyFiles) { nav.moving = Moving(selection, isCopy = true) }
        }
        Pill {
            PillButton(R.drawable.i_trash, R.string.move_to_trash, some) {
                viewModel.trash(selection)
                nav.isSelecting = false
            }
        }
    }
}

/** Adds to the folder in sight. */
@Composable
fun AddMenu(viewModel: ExplorerViewModel, canAddFolder: Boolean) {
    val pick = rememberFilePicker(viewModel)
    PillMenu(
        R.drawable.i_plus, R.string.add,
        listOf(
            Entry(R.string.add_pictures, R.drawable.i_photo) { pick(MEDIA) },
            Entry(R.string.add_files, R.drawable.i_doc) { pick(arrayOf("*/*")) },
        ),
        if (canAddFolder) listOf(Entry(R.string.new_folder, R.drawable.i_folder) { viewModel.navigator.prompt = Prompt.NewFolder }) else emptyList(),
    )
}

/** Not Android's photo picker, which removes names and places from photos. */
val MEDIA = arrayOf("image/*", "video/*")

@Composable
fun rememberFilePicker(viewModel: ExplorerViewModel): (Array<String>) -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { viewModel.add(it) }
    return { launcher.launch(it) }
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

@Composable
private fun Prompts(prompt: Prompt, state: ExplorerState, viewModel: ExplorerViewModel, onDone: () -> Unit) {
    val nav = viewModel.navigator
    when (prompt) {
        Prompt.NewFolder -> NameDialog(R.string.new_folder, "", onDone, viewModel::createFolder)
        is Prompt.RenameFile -> NameDialog(R.string.rename, prompt.file.name, onDone) { viewModel.renameFile(prompt.file.id, it) }
        is Prompt.RenameFolder -> NameDialog(R.string.rename, prompt.folder.name, onDone) { viewModel.renameFolder(prompt.folder.id, it) }
        Prompt.Tag -> NameDialog(R.string.add_tag, "", onDone) {
            viewModel.addTag(state.selection.files, it)
            nav.isSelecting = false
        }
        Prompt.DeleteSelected -> DeleteDialog(R.string.delete_forever, onDone) {
            viewModel.deleteForever(state.selection)
            nav.isSelecting = false
        }
        Prompt.EmptyTrash -> DeleteDialog(R.string.empty_trash_action, onDone) { viewModel.deleteForever(null) }
    }
}

@Composable
private fun DeleteDialog(action: Int, onDone: () -> Unit, onConfirm: () -> Unit) =
    ConfirmDialog(R.string.delete_forever_question, R.string.delete_forever_explanation, action, onDone, isDangerous = true, onConfirm = onConfirm)
