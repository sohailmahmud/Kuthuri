package app.kuthuri.android

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.BackupRun
import app.kuthuri.domain.SourceKind
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import org.koin.compose.viewmodel.koinViewModel

@Composable
fun BackupScreen(onClose: () -> Unit, viewModel: BackupViewModel = koinViewModel()) {
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val current = draft
    if (current != null) Editor(current, viewModel) else Profiles(onClose, viewModel)
    history?.let { HistorySheet(it, viewModel) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Page(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

@Composable
private fun Profiles(onClose: () -> Unit, viewModel: BackupViewModel) = Page(stringResource(R.string.backup), onClose) {
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val current = profiles ?: return@Page
    Text(stringResource(R.string.backup_explanation))
    if (current.any { view -> view.status.profile.sources.any { it.kind == SourceKind.PHOTOS } }) PhotoAccessNotice()
    current.forEach { ProfileCard(it, viewModel) }
    Button(viewModel::create) { Text(stringResource(R.string.add_backup)) }
    Text(
        stringResource(R.string.backup_limits), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Says so when Android keeps some photos, or part of them, from the app. */
@Composable
private fun PhotoAccessNotice() {
    val context = LocalContext.current
    // The user may change it in the system settings and return.
    var access by remember { mutableStateOf(context.photoAccess()) }
    var hasLocations by remember { mutableStateOf(context.hasPhotoLocations()) }
    val refresh = {
        access = context.photoAccess()
        hasLocations = context.hasPhotoLocations()
    }
    LifecycleResumeEffect(Unit) {
        refresh()
        onPauseOrDispose {}
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }
    val message = when {
        access == PhotoAccess.NONE -> R.string.photos_no_access
        access == PhotoAccess.SELECTED -> R.string.photos_selected_only
        !hasLocations -> R.string.photos_without_location
        else -> return
    }
    Column {
        Text(stringResource(message), color = MaterialTheme.colorScheme.error)
        TextButton({ request.launch(photoPermissions) }) { Text(stringResource(R.string.change_access)) }
    }
}

@Composable
private fun ProfileCard(view: BackupView, viewModel: BackupViewModel) {
    val (profile, lastRun, stored, failed) = view.status
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Toggle(profile.name, profile.isEnabled, MaterialTheme.typography.titleMedium) {
                viewModel.setEnabled(profile, it)
            }
            Text(profile.sources.joinToString { it.name }, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(statusText(view.activity, profile, lastRun))
            Text(pluralStringResource(R.plurals.backed_up, stored, stored))
            if (failed > 0) {
                Text(
                    pluralStringResource(R.plurals.not_backed_up, failed, failed), color = MaterialTheme.colorScheme.error,
                )
            }
            FlowRow {
                if (profile.isEnabled) {
                    TextButton({ viewModel.runNow(profile) }, enabled = view.activity != BackupActivity.RUNNING) {
                        Text(stringResource(R.string.back_up_now))
                    }
                }
                TextButton({ viewModel.edit(profile) }) { Text(stringResource(R.string.edit)) }
                TextButton({ viewModel.showHistory(profile.id) }) { Text(stringResource(R.string.history)) }
            }
        }
    }
}

@Composable
private fun statusText(activity: BackupActivity?, profile: BackupProfile, lastRun: BackupRun?): String = when {
    !profile.isEnabled -> stringResource(R.string.backup_off)
    activity == BackupActivity.RUNNING && lastRun != null && lastRun.finishedAt == null && lastRun.total > 0 ->
        stringResource(R.string.backup_progress, lastRun.done + lastRun.failed, lastRun.total)
    activity == BackupActivity.RUNNING -> stringResource(R.string.backup_checking)
    activity == BackupActivity.WAITING -> stringResource(
        if (profile.unmeteredOnly) R.string.backup_waiting_unmetered else R.string.backup_waiting_network,
    )
    lastRun == null -> stringResource(R.string.backup_not_run)
    lastRun.outcome == BackupRun.Outcome.COMPLETED ->
        stringResource(R.string.backup_last, relative(lastRun.finishedAt ?: lastRun.startedAt))
    else -> stringResource(R.string.backup_will_continue)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistorySheet(history: BackupHistory, viewModel: BackupViewModel) {
    ModalBottomSheet({ viewModel.showHistory(null) }) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            if (history.failed.isNotEmpty()) {
                Text(stringResource(R.string.failed_files), style = MaterialTheme.typography.titleLarge)
                history.failed.forEach { Entry(it.name, it.error, isError = true) }
                Button({ viewModel.retryFailed(history.profile) }) { Text(stringResource(R.string.try_again)) }
            }
            Text(stringResource(R.string.history), style = MaterialTheme.typography.titleLarge)
            if (history.runs.isEmpty()) Text(stringResource(R.string.backup_not_run))
            for (run in history.runs) {
                val result = when {
                    run.total == 0 && run.outcome == BackupRun.Outcome.COMPLETED -> stringResource(R.string.run_nothing_new)
                    run.failed == 0 -> stringResource(R.string.run_result, run.done, run.total, formatSize(run.bytes))
                    else -> stringResource(
                        R.string.run_result_failed, run.done, run.total, formatSize(run.bytes), run.failed,
                    )
                }
                val note = if (run.outcome == BackupRun.Outcome.STOPPED) stringResource(R.string.run_stopped) else null
                Entry(formatTime(run.startedAt), listOfNotNull(result, note, run.message).joinToString("\n"))
            }
        }
    }
}

@Composable
private fun Entry(title: String, detail: String, isError: Boolean = false) = Column {
    Text(title)
    Text(
        detail, style = MaterialTheme.typography.bodySmall,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Editor(draft: BackupProfile, viewModel: BackupViewModel) =
    Page(stringResource(R.string.backup), viewModel::closeEditor) {
        val profiles by viewModel.profiles.collectAsStateWithLifecycle()
        var deleting by rememberSaveable { mutableStateOf(false) }
        OutlinedTextField(
            draft.name, { name -> viewModel.change { it.copy(name = name) } }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.name)) }, singleLine = true,
        )
        Sources(draft, viewModel)

        Heading(R.string.backup_types)
        Text(stringResource(R.string.backup_types_explanation), style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((category, label) in CATEGORIES) {
                val chosen = category in draft.filter.categories
                FilterChip(chosen, {
                    viewModel.change {
                        val now = it.filter.categories
                        it.copy(filter = it.filter.copy(categories = if (chosen) now - category else now + category))
                    }
                }, { Text(stringResource(label)) })
            }
        }
        Patterns(R.string.include_patterns, draft.filter.include) { patterns ->
            viewModel.change { it.copy(filter = it.filter.copy(include = patterns)) }
        }
        Patterns(R.string.exclude_patterns, draft.filter.exclude) { patterns ->
            viewModel.change { it.copy(filter = it.filter.copy(exclude = patterns)) }
        }
        Text(stringResource(R.string.patterns_explanation), style = MaterialTheme.typography.bodySmall)

        Heading(R.string.backup_when)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((interval, label) in INTERVALS) {
                FilterChip(draft.interval == interval, { viewModel.change { it.copy(interval = interval) } }, {
                    Text(stringResource(label))
                })
            }
        }
        Toggle(stringResource(R.string.unmetered_only), draft.unmeteredOnly) { on ->
            viewModel.change { it.copy(unmeteredOnly = on) }
        }
        Toggle(stringResource(R.string.charging_only), draft.chargingOnly) { on ->
            viewModel.change { it.copy(chargingOnly = on) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(viewModel::save, enabled = draft.name.isNotBlank() && draft.sources.isNotEmpty()) {
                Text(stringResource(R.string.save_backup))
            }
            if (profiles.orEmpty().any { it.status.profile.id == draft.id }) {
                TextButton({ deleting = true }) { Text(stringResource(R.string.delete_backup)) }
            }
        }
        if (deleting) {
            ConfirmDialog(
                R.string.delete_backup_question, R.string.delete_backup_explanation, R.string.delete_backup,
                { deleting = false }, { viewModel.delete(draft) },
            )
        }
    }

private val INTERVALS = listOf(
    1.hours to R.string.every_hour, 6.hours to R.string.every_six_hours, 24.hours to R.string.every_day,
)

@Composable
private fun Sources(draft: BackupProfile, viewModel: BackupViewModel) {
    val context = LocalContext.current
    val albums by viewModel.albums.collectAsStateWithLifecycle()
    var refused by rememberSaveable { mutableStateOf(false) }
    val chooseAlbums = {
        refused = context.photoAccess() == PhotoAccess.NONE
        if (!refused) viewModel.chooseAlbums()
    }
    val request =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { chooseAlbums() }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) viewModel.addFolder(tree)
    }
    Heading(R.string.backup_sources)
    for (source in draft.sources) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(source.name, Modifier.weight(1f))
            IconButton({ viewModel.change { it.copy(sources = it.sources - source) } }) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.remove_source, source.name))
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({
            if (context.photoAccess() == PhotoAccess.ALL && context.hasPhotoLocations()) chooseAlbums()
            else request.launch(photoPermissions)
        }) { Text(stringResource(R.string.add_photos)) }
        OutlinedButton({ pickFolder.launch(null) }) { Text(stringResource(R.string.add_folder)) }
    }
    if (refused) Text(stringResource(R.string.photos_no_access), color = MaterialTheme.colorScheme.error)
    Text(stringResource(R.string.sources_explanation), style = MaterialTheme.typography.bodySmall)
    albums?.let { offered ->
        val chosen = draft.sources.filter { it.kind == SourceKind.PHOTOS }.map { it.locator }.toSet()
        AlbumDialog(offered, chosen, viewModel::setAlbums)
    }
}

@Composable
private fun AlbumDialog(albums: List<Album>, initial: Set<String>, onDone: (Set<Album>?) -> Unit) {
    var chosen by remember { mutableStateOf(albums.filter { it.id in initial }.toSet()) }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text(stringResource(R.string.add_photos)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (albums.isEmpty()) Text(stringResource(R.string.no_photos))
                for (album in albums) {
                    val isChosen = album in chosen
                    Row(
                        Modifier.fillMaxWidth().toggleable(isChosen, role = Role.Checkbox) {
                            chosen = if (it) chosen + album else chosen - album
                        }.padding(vertical = 8.dp),
                        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                    ) {
                        Checkbox(isChosen, onCheckedChange = null)
                        Text("${album.name} (${album.count})")
                    }
                }
            }
        },
        confirmButton = { TextButton({ onDone(chosen) }) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton({ onDone(null) }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Heading(@StringRes text: Int) = Text(stringResource(text), style = MaterialTheme.typography.titleMedium)

@Composable
private fun Toggle(
    label: String,
    isOn: Boolean,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyLarge,
    onChange: (Boolean) -> Unit,
) = Row(
    Modifier.fillMaxWidth().toggleable(isOn, role = Role.Switch, onValueChange = onChange),
    Arrangement.SpaceBetween, Alignment.CenterVertically,
) {
    Text(label, Modifier.weight(1f), style = style)
    Switch(isOn, onCheckedChange = null)
}

@Composable
private fun Patterns(@StringRes label: Int, patterns: List<String>, onChange: (List<String>) -> Unit) {
    // Keeps line breaks that the list of patterns does not have yet.
    var text by rememberSaveable { mutableStateOf(patterns.joinToString("\n")) }
    OutlinedTextField(
        text,
        {
            text = it
            onChange(it.lines().map(String::trim).filter(String::isNotEmpty))
        },
        Modifier.fillMaxWidth(), label = { Text(stringResource(label)) },
    )
}

internal fun relative(time: Instant): String =
    DateUtils.getRelativeTimeSpanString(
        time.toEpochMilliseconds(), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
    ).toString()
