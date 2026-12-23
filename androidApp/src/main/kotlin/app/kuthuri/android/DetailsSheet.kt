package app.kuthuri.android

import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kuthuri.domain.FileCategory
import app.kuthuri.domain.FileDetails
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.Selection
import app.kuthuri.domain.StoredVersion
import kotlin.time.Instant

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailsSheet(viewModel: ExplorerViewModel) {
    val details by viewModel.details.collectAsStateWithLifecycle()
    ModalBottomSheet({ viewModel.showDetails(null) }, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))) {
        details?.let { FileDetailsContent(it, viewModel) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FileDetailsContent(details: FileDetails, viewModel: ExplorerViewModel) {
    val file = details.entry
    val version = file.version
    val only = setOf(file.id)
    var renaming by rememberSaveable { mutableStateOf(false) }
    var tagging by rememberSaveable { mutableStateOf(false) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.addVersion(file, uri)
    }

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
        Arrangement.spacedBy(12.dp),
    ) {
        Text(file.name, style = MaterialTheme.typography.titleLarge)
        if (file.hasConflict) {
            Text(stringResource(R.string.conflict_explanation), color = MaterialTheme.colorScheme.error)
        }
        val category = FileCategory.of(version.mimeType)
        if (category == FileCategory.IMAGE || category == FileCategory.VIDEO) {
            Box(Modifier.fillMaxWidth().height(220.dp)) { Preview(version, viewModel, ContentScale.Fit) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (file.isAvailable) {
                Button({ viewModel.download(version) }) { Text(stringResource(R.string.download)) }
                TextButton({ viewModel.share(only) }) { Text(stringResource(R.string.share)) }
            } else {
                Text(stringResource(R.string.unavailable), color = MaterialTheme.colorScheme.error)
            }
            TextButton({ viewModel.setFavorite(only, !file.isFavorite) }) {
                Text(stringResource(if (file.isFavorite) R.string.unfavorite else R.string.favorite))
            }
            TextButton({ renaming = true }) { Text(stringResource(R.string.rename)) }
            TextButton({ viewModel.pickUp(Selection(only), isCopy = false) }) { Text(stringResource(R.string.move)) }
            TextButton({ viewModel.pickUp(Selection(only), isCopy = true) }) { Text(stringResource(R.string.copy)) }
            TextButton({ viewModel.trash(Selection(only)) }) { Text(stringResource(R.string.move_to_trash)) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (tag in details.tags) {
                InputChip(
                    selected = false,
                    onClick = { viewModel.removeTag(file.id, tag.id) },
                    label = { Text("#${tag.name}") },
                    trailingIcon = {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.remove_tag, tag.name), Modifier.size(16.dp))
                    },
                )
            }
            AssistChip({ tagging = true }, { Text(stringResource(R.string.add_tag)) })
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val root = stringResource(R.string.files)
            Fact(R.string.detail_location, (listOf(root) + details.path.map { it.name }).joinToString(" / "))
            Fact(R.string.detail_size, formatSize(version.sizeBytes))
            Fact(R.string.detail_type, version.mimeType)
            Fact(R.string.detail_added, formatTime(version.createdAt))
            version.modifiedAt?.let { Fact(R.string.detail_modified, formatTime(it)) }
            version.media?.takenAt?.let { Fact(R.string.detail_taken, formatTime(it)) }
            version.media?.let { media ->
                val (width, height) = media.width to media.height
                if (width != null && height != null) Fact(R.string.detail_dimensions, "$width × $height")
                media.duration?.let { Fact(R.string.detail_duration, DateUtils.formatElapsedTime(it.inWholeSeconds)) }
            }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(stringResource(R.string.versions), style = MaterialTheme.typography.titleMedium)
            TextButton({ pick.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.add_version)) }
        }
        details.versions.forEach { Version(it, file, viewModel) }
    }
    if (renaming) NameDialog(R.string.rename, file.name, { renaming = false }) { viewModel.renameFile(file.id, it) }
    if (tagging) NameDialog(R.string.add_tag, "", { tagging = false }) { viewModel.addTag(only, it) }
}

@Composable
private fun Version(stored: StoredVersion, file: FileEntry, viewModel: ExplorerViewModel) {
    val version = stored.version
    Column {
        Text(formatTime(version.createdAt))
        val state = when {
            stored.isCandidate -> stringResource(R.string.version_candidate)
            version.id == file.version.id -> stringResource(R.string.version_current)
            else -> null
        }
        Text(
            listOfNotNull(formatSize(version.sizeBytes), stored.deviceName, state).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // The current version's actions are at the top of the sheet.
        if (version.id == file.version.id && !stored.isCandidate) return@Column
        if (!stored.isAvailable) {
            Text(stringResource(R.string.unavailable), color = MaterialTheme.colorScheme.error)
            return@Column
        }
        Row {
            TextButton({ viewModel.download(version) }) { Text(stringResource(R.string.download)) }
            TextButton({ viewModel.useVersion(file, version) }) { Text(stringResource(R.string.use_version)) }
        }
    }
}

@Composable
private fun Fact(@StringRes label: Int, value: String) {
    Row {
        Text(stringResource(label), Modifier.width(112.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value)
    }
}

@Composable
internal fun formatTime(time: Instant): String = DateUtils.formatDateTime(
    LocalContext.current,
    time.toEpochMilliseconds(),
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME,
)
