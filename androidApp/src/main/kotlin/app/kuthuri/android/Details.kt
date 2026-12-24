package app.kuthuri.android

import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kuthuri.domain.FileCategory
import app.kuthuri.domain.FileDetails
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.Selection
import app.kuthuri.domain.StoredVersion
import app.kuthuri.shared.asTree
import kotlin.time.Instant

/** Everything about one file, inside a sheet. */
@Composable
fun DetailsPage(viewModel: ExplorerViewModel) {
    val details by viewModel.details.collectAsStateWithLifecycle()
    val current = details
    Page(current?.entry?.name.orEmpty(), onBack = null, gap = 18.dp) { if (current != null) DetailsContent(current, viewModel) }
}

@Composable
private fun DetailsContent(details: FileDetails, viewModel: ExplorerViewModel) {
    val file = details.entry
    val version = file.version
    val only = setOf(file.id)
    var renaming by rememberSaveable { mutableStateOf(false) }
    var tagging by rememberSaveable { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.addVersion(file, uri)
    }
    val category = FileCategory.of(version.mimeType)
    if (category == FileCategory.IMAGE || category == FileCategory.VIDEO) {
        Box(Modifier.fillMaxWidth().height(240.dp).clip(RoundedCornerShape(26.dp))) { Preview(version, viewModel, ContentScale.Fit) }
    }
    if (file.hasConflict) Note(stringResource(R.string.conflict_explanation), Modifier.padding(horizontal = 16.dp), isProblem = true)
    if (!file.isAvailable) Note(stringResource(R.string.unavailable), Modifier.padding(horizontal = 16.dp), isProblem = true)
    Actions(file, viewModel)

    Group {
        Line(stringResource(R.string.name), value = file.name, opens = true, onClick = { renaming = true })
        Line(stringResource(R.string.detail_location), value = (listOf(stringResource(R.string.files)) + details.path.map { it.name }).joinToString(" › "))
        version.media?.takenAt?.let { Line(stringResource(R.string.detail_taken), value = formatTime(it)) }
        Line(stringResource(R.string.detail_size), value = size(version))
        version.media?.duration?.let { Line(stringResource(R.string.detail_duration), value = DateUtils.formatElapsedTime(it.inWholeSeconds)) }
        Line(stringResource(R.string.detail_type), value = version.mimeType)
        Line(stringResource(R.string.detail_added), value = formatTime(version.createdAt))
        version.modifiedAt?.let { Line(stringResource(R.string.detail_modified), value = formatTime(it)) }
    }
    Tags(details, viewModel) { tagging = true }
    Group(title = stringResource(R.string.versions), note = stringResource(R.string.versions_note), inset = 16) {
        for (stored in details.versions) Version(stored, file, viewModel)
        ActionLine(stringResource(R.string.add_version), R.drawable.i_plus) { pick.launch(arrayOf("*/*")) }
    }
    Group { ActionLine(stringResource(R.string.move_to_trash), isDangerous = true) { viewModel.trash(Selection(only)) } }

    if (renaming) NameDialog(R.string.rename, file.name, { renaming = false }) { viewModel.renameFile(file.id, it) }
    if (tagging) NameDialog(R.string.add_tag, "", { tagging = false }) { viewModel.addTag(only, it) }
}

@Composable
private fun size(version: FileVersion): String {
    val (width, height) = (version.media?.width ?: return formatSize(version.sizeBytes)) to (version.media?.height ?: return formatSize(version.sizeBytes))
    return "${formatSize(version.sizeBytes)}, $width × $height"
}

@Composable
private fun Actions(file: FileEntry, viewModel: ExplorerViewModel) {
    val only = setOf(file.id)
    val nav = viewModel.navigator
    val scale = LocalDensity.current.fontScale
    BoxWithConstraints {
        // In two rows if the text is too large for one.
        val inOne = maxWidth / scale > 320.dp
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = if (inOne) 4 else 2) {
            val each = Modifier.weight(1f)
            Square(R.drawable.i_share, stringResource(R.string.share), each, file.isAvailable) { viewModel.share(only) }
            Square(R.drawable.i_down, stringResource(R.string.download), each, file.isAvailable) { viewModel.download(file.version) }
            Square(if (file.isFavorite) R.drawable.i_star_filled else R.drawable.i_star, stringResource(if (file.isFavorite) R.string.unfavorite else R.string.favorite), each) {
                viewModel.setFavorite(only, !file.isFavorite)
            }
            var isOpen by remember { mutableStateOf(false) }
            Box(each) {
                Square(R.drawable.i_folder, stringResource(R.string.move), Modifier.fillMaxWidth()) { isOpen = true }
                Menu(
                    isOpen, { isOpen = false },
                    listOf(
                        Entry(R.string.move_elsewhere, R.drawable.i_folder) { nav.moving = Moving(Selection(only), isCopy = false) },
                        Entry(R.string.copy_elsewhere, R.drawable.i_copy) { nav.moving = Moving(Selection(only), isCopy = true) },
                    ),
                )
            }
        }
    }
}

/** A symbol above its name. */
@Composable
private fun Square(@DrawableRes icon: Int, label: String, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) = Column(
    modifier.alpha(if (enabled) 1f else 0.4f).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surface)
        .clickable(enabled, role = Role.Button, onClick = onClick).heightIn(min = 66.dp).padding(6.dp),
    Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
) {
    Symbol(icon, tint = MaterialTheme.colorScheme.primary)
    Text(label, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
}


@Composable
private fun Tags(details: FileDetails, viewModel: ExplorerViewModel, onAdd: () -> Unit) = Group(title = stringResource(R.string.tags)) {
    for (tag in details.tags) {
        Line(tag.name) { PillButton(R.drawable.i_x, R.string.remove_tag, tint = MaterialTheme.colorScheme.onSurfaceVariant) { viewModel.removeTag(details.entry.id, tag.id) } }
    }
    ActionLine(stringResource(R.string.add_tag), R.drawable.i_plus, onClick = onAdd)
}

@Composable
private fun Version(stored: StoredVersion, file: FileEntry, viewModel: ExplorerViewModel) {
    val version = stored.version
    val isCurrent = version.id == file.version.id && !stored.isCandidate
    val state = when {
        stored.isCandidate -> stringResource(R.string.version_candidate)
        version.id == file.version.id -> stringResource(R.string.version_current)
        else -> null
    }
    val about = listOfNotNull(formatSize(version.sizeBytes), stored.deviceName, state).joinToString(" · ")
    Column {
        Line(formatTime(version.createdAt), note = if (stored.isAvailable) about else "$about\n${stringResource(R.string.unavailable)}", isProblem = !stored.isAvailable) {
            if (isCurrent) Symbol(R.drawable.i_check, tint = MaterialTheme.colorScheme.primary)
        }
        // The current version's actions are at the top.
        if (!isCurrent && stored.isAvailable) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                Link(stringResource(R.string.use_version)) { viewModel.useVersion(file, version) }
                Link(stringResource(R.string.download)) { viewModel.download(version) }
            }
        }
    }
}

/** Every folder, to choose where something goes. */
@Composable
fun MovePage(moving: Moving, viewModel: ExplorerViewModel, onDone: () -> Unit) {
    val folders by viewModel.allFolders.collectAsStateWithLifecycle()
    var naming by rememberSaveable { mutableStateOf(false) }
    val count = moving.items.size
    Page(pluralStringResource(if (moving.isCopy) R.plurals.copy_items else R.plurals.move_items, count, count), onBack = null) {
        Group(inset = 60) {
            Line(stringResource(R.string.files), icon = R.drawable.i_files, onClick = {
                viewModel.put(moving.items, null, moving.isCopy)
                onDone()
            })
            // Not into itself.
            for ((folder, depth) in folders.orEmpty().asTree(except = moving.items.folders)) {
                // Deeper levels stop moving right, or their names would have no room.
                Line(folder.name, Modifier.padding(start = 20.dp * (depth + 1).coerceAtMost(6)), R.drawable.i_folder, onClick = {
                    viewModel.put(moving.items, folder.id, moving.isCopy)
                    onDone()
                })
            }
            ActionLine(stringResource(R.string.new_folder), R.drawable.i_plus) { naming = true }
        }
    }
    if (naming) NameDialog(R.string.new_folder, "", { naming = false }) { viewModel.createFolder(it, null) }
}

@Composable
internal fun formatTime(time: Instant): String = DateUtils.formatDateTime(
    LocalContext.current,
    time.toEpochMilliseconds(),
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME,
)
