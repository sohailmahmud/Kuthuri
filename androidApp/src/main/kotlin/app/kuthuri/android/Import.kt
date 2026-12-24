package app.kuthuri.android

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kuthuri.domain.BackupProfile
import app.kuthuri.shared.BackupView
import org.koin.compose.viewmodel.koinViewModel

/** Where imported files can come from, and what to do there first. */
private enum class ImportSource(val icon: Int, val title: Int, val note: Int, val guide: Int, val offersFolder: Boolean) {
    PHOTOS(R.drawable.i_photo, R.string.import_photos, R.string.import_photos_note, R.string.import_photos_explanation, false),
    TELEGRAM(R.drawable.i_share, R.string.import_telegram, R.string.import_telegram_note, R.string.import_telegram_explanation, true),
    OTHER(R.drawable.i_zip, R.string.import_other, R.string.import_other_note, R.string.import_explanation, true),
}

/** An import is a backup that runs once, so it shares the machinery and the view model. */
@Composable
fun ImportPage(onBack: () -> Unit, viewModel: BackupViewModel = koinViewModel()) {
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    var source by rememberSaveable { mutableStateOf<ImportSource?>(null) }
    val current = draft?.takeIf { it.isImport }
    val past = history
    val chosen = source
    when {
        current != null -> NewImport(current, viewModel) { source = null }
        past != null -> HistoryPage(past, viewModel)
        chosen != null -> Guide(chosen, viewModel) { source = null }
        else -> Page(stringResource(R.string.import_files), onBack) {
            Group(note = stringResource(R.string.import_place), inset = 60) {
                for ((one, color) in ImportSource.entries.zip(listOf(Orange, Blue, Gray))) {
                    Line(stringResource(one.title), icon = one.icon, square = color, note = stringResource(one.note), opens = true, onClick = { source = one })
                }
            }
            for (view in profiles.orEmpty()) if (view.status.profile.isImport) Card(view, viewModel)
        }
    }
}

/** Says where the files come from, and lets the user choose them. */
@Composable
private fun Guide(source: ImportSource, viewModel: BackupViewModel, onBack: () -> Unit) = Page(stringResource(source.title), onBack) {
    val zips = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files: List<Uri> ->
        if (files.isNotEmpty()) viewModel.createZipImport(files)
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) viewModel.createFolderImport(tree)
    }
    Group { Line(stringResource(source.guide)) }
    Group(inset = 60) {
        ActionLine(stringResource(R.string.import_zip), R.drawable.i_zip) {
            zips.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        }
        if (source.offersFolder) ActionLine(stringResource(R.string.import_folder), R.drawable.i_folder) { folder.launch(null) }
    }
}

@Composable
private fun Card(view: BackupView, viewModel: BackupViewModel) = Group {
    val (profile, _, stored, failed) = view.status
    Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(4.dp)) {
        Text(profile.name, style = MaterialTheme.typography.titleMedium)
        Text(view.inWords())
        view.progress?.let { Bar(it) }
        Note(pluralStringResource(R.plurals.imported, stored, stored))
        if (failed > 0) Note(pluralStringResource(R.plurals.not_imported, failed, failed), isProblem = true)
    }
    if (view.activity != null && profile.isEnabled) {
        ActionLine(stringResource(R.string.stop), isDangerous = true) { viewModel.setEnabled(profile, false) }
    } else {
        ActionLine(stringResource(R.string.import_continue)) { viewModel.setEnabled(profile, true) }
        ActionLine(stringResource(R.string.remove_from_list)) { viewModel.delete(profile) }
    }
    Line(stringResource(R.string.history), opens = true, onClick = { viewModel.showHistory(profile.id) })
}

@Composable
private fun NewImport(draft: BackupProfile, viewModel: BackupViewModel, onStarted: () -> Unit) = Page(stringResource(R.string.import_files), viewModel::closeEditor) {
    Group(note = stringResource(R.string.import_target, draft.name.trim())) { TextLine(draft.name, stringResource(R.string.name), onChange = viewModel::renameImport) }
    Group(note = stringResource(R.string.import_keep_source), inset = 60) {
        Toggle(stringResource(R.string.unmetered_only), draft.unmeteredOnly, R.drawable.i_wifi) { on -> viewModel.change { it.copy(unmeteredOnly = on) } }
    }
    BigButton(stringResource(R.string.import_start), enabled = draft.name.isNotBlank()) {
        viewModel.save()
        onStarted()
    }
}
