package app.kuthuri.android

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.BackupRun
import app.kuthuri.shared.BackupActivity
import app.kuthuri.shared.BackupView
import org.koin.compose.viewmodel.koinViewModel

/** An import is a backup that runs once, so it shares the machinery and the view model. */
@Composable
fun ImportScreen(onClose: () -> Unit, viewModel: BackupViewModel = koinViewModel()) {
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val current = draft
    if (current == null) Imports(onClose, viewModel) else NewImport(current, viewModel)
    history?.let { HistorySheet(it, viewModel) }
}

@Composable
private fun Imports(onClose: () -> Unit, viewModel: BackupViewModel) = Page(stringResource(R.string.import_files), onClose) {
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val zips = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files: List<Uri> ->
        if (files.isNotEmpty()) viewModel.createZipImport(files)
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) viewModel.createFolderImport(tree)
    }
    Text(stringResource(R.string.import_explanation))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ zips.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }) {
            Text(stringResource(R.string.import_zip))
        }
        OutlinedButton({ folder.launch(null) }) { Text(stringResource(R.string.import_folder)) }
    }
    profiles.orEmpty().filter { it.status.profile.isImport }.forEach { ImportCard(it, viewModel) }
    for ((title, text) in listOf(
        R.string.import_photos to R.string.import_photos_explanation,
        R.string.import_telegram to R.string.import_telegram_explanation,
    )) {
        Column {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(text), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ImportCard(view: BackupView, viewModel: BackupViewModel) {
    val (profile, lastRun, stored, failed) = view.status
    val isActive = view.activity != null
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Text(profile.name, style = MaterialTheme.typography.titleMedium)
            Text(
                when {
                    !profile.isEnabled -> stringResource(R.string.import_stopped)
                    view.activity == BackupActivity.RUNNING && lastRun != null && lastRun.finishedAt == null && lastRun.total > 0 ->
                        stringResource(R.string.import_progress, lastRun.done + lastRun.failed, lastRun.total)
                    view.activity == BackupActivity.RUNNING -> stringResource(R.string.import_reading)
                    view.activity == BackupActivity.WAITING ->
                        stringResource(if (profile.unmeteredOnly) R.string.backup_waiting_unmetered else R.string.backup_waiting_network)
                    lastRun?.outcome == BackupRun.Outcome.COMPLETED && lastRun.message == null -> stringResource(R.string.import_finished)
                    else -> lastRun?.message ?: stringResource(R.string.import_stopped)
                },
            )
            Text(pluralStringResource(R.plurals.imported, stored, stored))
            if (failed > 0) {
                Text(pluralStringResource(R.plurals.not_imported, failed, failed), color = MaterialTheme.colorScheme.error)
            }
            FlowRow {
                if (isActive && profile.isEnabled) {
                    TextButton({ viewModel.setEnabled(profile, false) }) { Text(stringResource(R.string.stop)) }
                } else {
                    TextButton({ viewModel.setEnabled(profile, true) }) { Text(stringResource(R.string.import_continue)) }
                    TextButton({ viewModel.delete(profile) }) { Text(stringResource(R.string.remove_from_list)) }
                }
                TextButton({ viewModel.showHistory(profile.id) }) { Text(stringResource(R.string.history)) }
            }
        }
    }
}

@Composable
private fun NewImport(draft: BackupProfile, viewModel: BackupViewModel) =
    Page(stringResource(R.string.import_files), viewModel::closeEditor) {
        OutlinedTextField(
            draft.name, viewModel::renameImport, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.name)) }, singleLine = true,
        )
        Text(stringResource(R.string.import_target, draft.name.trim()))
        Toggle(stringResource(R.string.unmetered_only), draft.unmeteredOnly) { on ->
            viewModel.change { it.copy(unmeteredOnly = on) }
        }
        Text(stringResource(R.string.import_keep_source), style = MaterialTheme.typography.bodySmall)
        Button(viewModel::save, enabled = draft.name.isNotBlank()) { Text(stringResource(R.string.import_start)) }
    }
