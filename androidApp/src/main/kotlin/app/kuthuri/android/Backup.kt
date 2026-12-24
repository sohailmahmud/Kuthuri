package app.kuthuri.android

import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.BackupRun
import app.kuthuri.domain.SourceKind
import app.kuthuri.shared.Album
import app.kuthuri.shared.BackupActivity
import app.kuthuri.shared.BackupHistory
import app.kuthuri.shared.BackupView
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import org.koin.compose.viewmodel.koinViewModel

/** The state first: is everything safe? Then each backup, with its settings a level below. */
@Composable
fun BackupPage(onBack: (() -> Unit)?, viewModel: BackupViewModel = koinViewModel()) {
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    var openedId by rememberSaveable { mutableStateOf<String?>(null) }
    val shown = profiles?.filterNot { it.status.profile.isImport }
    val opened = shown?.find { it.status.profile.id.value == openedId }
    val editing = draft?.takeIf { !it.isImport }
    val past = history
    when {
        editing != null -> Editor(editing, viewModel)
        past != null -> HistoryPage(past, viewModel)
        opened != null -> Profile(opened, viewModel) { openedId = null }
        else -> Page(stringResource(R.string.backup), onBack) {
            if (shown == null) return@Page
            Summary(shown, viewModel)
            if (shown.any { view -> view.status.profile.sources.any { it.kind == SourceKind.PHOTOS } }) PhotoAccessNotice()
            Group(title = stringResource(R.string.backups).takeIf { shown.isNotEmpty() }, note = stringResource(R.string.backup_limits), inset = 60) {
                for (view in shown) {
                    val profile = view.status.profile
                    val isPhotos = profile.sources.any { it.kind == SourceKind.PHOTOS }
                    Line(
                        profile.name, icon = if (isPhotos) R.drawable.i_photo else R.drawable.i_folder, square = if (isPhotos) Orange else Blue, opens = true,
                        note = profile.sources.joinToString { it.name }, value = stringResource(if (profile.isEnabled) R.string.on else R.string.off),
                        onClick = { openedId = profile.id.value },
                    )
                }
                ActionLine(stringResource(R.string.add_backup), R.drawable.i_plus, onClick = viewModel::create)
            }
        }
    }
}

@Composable
private fun Summary(shown: List<BackupView>, viewModel: BackupViewModel) {
    val active = shown.filter { it.status.profile.isEnabled }
    val running = active.find { it.activity == BackupActivity.RUNNING }
    val failed = active.sumOf { it.status.failed }
    val stored = shown.sumOf { it.status.stored }
    Group {
        Column(Modifier.fillMaxWidth().padding(20.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
            val colors = MaterialTheme.colorScheme
            Symbol(
                if (failed > 0 && running == null) R.drawable.i_warn else R.drawable.i_cloud, Modifier.size(52.dp),
                tint = if (active.isEmpty()) colors.onSurfaceVariant else colors.primary,
            )
            Text(
                when {
                    running != null -> running.inWords()
                    active.isEmpty() -> stringResource(R.string.backup_is_off)
                    failed > 0 -> pluralStringResource(R.plurals.not_backed_up, failed, failed)
                    else -> active.first().inWords()
                },
                style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center,
            )
            running?.progress?.let { Bar(it) }
            Text(
                if (shown.isEmpty()) stringResource(R.string.backup_explanation) else pluralStringResource(R.plurals.backed_up, stored, stored),
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
            )
            if (active.isNotEmpty()) {
                BigButton(stringResource(R.string.back_up_now), Modifier.padding(top = 8.dp), enabled = running == null) {
                    active.forEach { viewModel.runNow(it.status.profile) }
                }
            }
        }
    }
}

/** One backup: whether it runs, how it went, and the way to its settings. */
@Composable
private fun Profile(view: BackupView, viewModel: BackupViewModel, onBack: () -> Unit) = Page(view.status.profile.name, onBack) {
    val (profile, _, stored, failed) = view.status
    Group {
        Toggle(stringResource(R.string.back_up), profile.isEnabled) { viewModel.setEnabled(profile, it) }
        Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(4.dp)) {
            Text(view.inWords())
            view.progress?.let { Bar(it) }
            Note(pluralStringResource(R.plurals.backed_up, stored, stored))
            if (failed > 0) Note(pluralStringResource(R.plurals.not_backed_up, failed, failed), isProblem = true)
        }
    }
    Group {
        if (profile.isEnabled) ActionLine(stringResource(R.string.back_up_now), enabled = view.activity != BackupActivity.RUNNING) { viewModel.runNow(profile) }
        Line(stringResource(R.string.edit), opens = true, onClick = { viewModel.edit(profile) })
        Line(stringResource(R.string.history), opens = true, onClick = { viewModel.showHistory(profile.id) })
    }
}

/** From 0 to 1 while it is known. */
val BackupView.progress: Float?
    get() = status.lastRun?.takeIf { activity == BackupActivity.RUNNING && it.finishedAt == null && it.total > 0 }
        ?.let { (it.done + it.failed).toFloat() / it.total }

@Composable
fun BackupView.inWords(): String {
    val profile = status.profile
    val run = status.lastRun
    val isImport = profile.isImport
    return when {
        !profile.isEnabled -> stringResource(if (isImport) R.string.import_stopped else R.string.off)
        activity == BackupActivity.RUNNING && run != null && run.finishedAt == null && run.total > 0 ->
            stringResource(if (isImport) R.string.import_progress else R.string.backup_progress, run.done + run.failed, run.total)
        activity == BackupActivity.RUNNING -> stringResource(if (isImport) R.string.import_reading else R.string.backup_checking)
        activity == BackupActivity.WAITING ->
            stringResource(if (profile.unmeteredOnly) R.string.backup_waiting_unmetered else R.string.backup_waiting_network)
        isImport && run?.outcome == BackupRun.Outcome.COMPLETED && run.message == null -> stringResource(R.string.import_finished)
        isImport -> run?.message ?: stringResource(R.string.import_stopped)
        run == null -> stringResource(R.string.backup_not_run)
        run.outcome == BackupRun.Outcome.COMPLETED -> stringResource(R.string.backup_last, relative(run.finishedAt ?: run.startedAt))
        else -> stringResource(R.string.backup_will_continue)
    }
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
    val request = rememberPhotoRequest(refresh)
    val message = when {
        access == PhotoAccess.NONE -> R.string.photos_no_access
        access == PhotoAccess.SELECTED -> R.string.photos_selected_only
        !hasLocations -> R.string.photos_without_location
        else -> return
    }
    Group {
        Line(stringResource(message), color = MaterialTheme.colorScheme.error)
        ActionLine(stringResource(R.string.change_access), onClick = request)
    }
}

/** Asks for access to the photo library, after saying what happens to what is in it. */
@Composable
private fun rememberPhotoRequest(onAnswer: () -> Unit): () -> Unit {
    var explaining by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onAnswer() }
    if (explaining) {
        ConfirmDialog(R.string.photo_access, R.string.photo_access_explanation, R.string.next, { explaining = false }) {
            request.launch(photoPermissions)
        }
    }
    return { explaining = true }
}

@Composable
fun HistoryPage(history: BackupHistory, viewModel: BackupViewModel) = Page(stringResource(R.string.history), { viewModel.showHistory(null) }) {
    if (history.failed.isNotEmpty()) {
        Group(title = stringResource(R.string.failed_files)) {
            for (item in history.failed) Line(item.name, note = item.error, isProblem = true)
            ActionLine(stringResource(R.string.retry)) { viewModel.retryFailed(history.profile) }
        }
    }
    Group {
        if (history.runs.isEmpty()) Line(stringResource(R.string.backup_not_run))
        for (run in history.runs) {
            val result = when {
                run.total == 0 && run.outcome == BackupRun.Outcome.COMPLETED -> stringResource(R.string.run_nothing_new)
                run.failed == 0 -> stringResource(R.string.run_result, run.done, run.total, formatSize(run.bytes))
                else -> stringResource(R.string.run_result_failed, run.done, run.total, formatSize(run.bytes), run.failed)
            }
            val note = if (run.outcome == BackupRun.Outcome.STOPPED) stringResource(R.string.run_stopped) else null
            Line(formatTime(run.startedAt), note = listOfNotNull(result, note, run.message).joinToString("\n"))
        }
    }
}

@Composable
private fun Editor(draft: BackupProfile, viewModel: BackupViewModel) = Page(
    stringResource(R.string.backup), viewModel::closeEditor,
    trailing = {
        val canSave = draft.name.isNotBlank() && draft.sources.isNotEmpty()
        Pill(isMain = true) { PillText(stringResource(R.string.save_backup), canSave, MaterialTheme.colorScheme.onPrimary, viewModel::save) }
    },
) {
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    var deleting by rememberSaveable { mutableStateOf(false) }
    Group { TextLine(draft.name, stringResource(R.string.name)) { name -> viewModel.change { it.copy(name = name) } } }
    Sources(draft, viewModel)
    Group(title = stringResource(R.string.backup_types), note = stringResource(R.string.backup_types_explanation), inset = 60) {
        for ((category, label) in CATEGORIES) {
            Toggle(stringResource(label), category in draft.filter.categories, category.icon) { on ->
                viewModel.change {
                    val now = it.filter.categories
                    it.copy(filter = it.filter.copy(categories = if (on) now + category else now - category))
                }
            }
        }
    }
    Group(title = stringResource(R.string.backup_when)) {
        for ((interval, label) in INTERVALS) Choice(stringResource(label), draft.interval == interval) { viewModel.change { it.copy(interval = interval) } }
    }
    Group(inset = 60) {
        Toggle(stringResource(R.string.unmetered_only), draft.unmeteredOnly, R.drawable.i_wifi) { on -> viewModel.change { it.copy(unmeteredOnly = on) } }
        Toggle(stringResource(R.string.charging_only), draft.chargingOnly, R.drawable.i_bolt) { on -> viewModel.change { it.copy(chargingOnly = on) } }
    }
    Group(title = stringResource(R.string.names), note = stringResource(R.string.patterns_explanation)) {
        Patterns(R.string.include_patterns, draft.filter.include) { patterns ->
            viewModel.change { it.copy(filter = it.filter.copy(include = patterns)) }
        }
        Patterns(R.string.exclude_patterns, draft.filter.exclude) { patterns ->
            viewModel.change { it.copy(filter = it.filter.copy(exclude = patterns)) }
        }
    }
    if (profiles.orEmpty().any { it.status.profile.id == draft.id }) {
        Group(note = stringResource(R.string.delete_backup_note)) { ActionLine(stringResource(R.string.delete_backup), isDangerous = true) { deleting = true } }
    }
    if (deleting) {
        ConfirmDialog(
            R.string.delete_backup_question, R.string.delete_backup_explanation, R.string.delete_backup, { deleting = false }, isDangerous = true,
        ) { viewModel.delete(draft) }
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
    val request = rememberPhotoRequest(chooseAlbums)
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) viewModel.addFolder(tree)
    }
    Group(title = stringResource(R.string.backup_sources), note = stringResource(R.string.sources_explanation), inset = 60) {
        for (source in draft.sources) {
            Line(source.name, icon = if (source.kind == SourceKind.PHOTOS) R.drawable.i_photo else R.drawable.i_folder) {
                PillButton(R.drawable.i_x, R.string.remove_source, tint = MaterialTheme.colorScheme.onSurfaceVariant) { viewModel.change { it.copy(sources = it.sources - source) } }
            }
        }
        ActionLine(stringResource(R.string.add_photos), R.drawable.i_plus) {
            if (context.photoAccess() == PhotoAccess.ALL && context.hasPhotoLocations()) chooseAlbums() else request()
        }
        ActionLine(stringResource(R.string.add_folder), R.drawable.i_plus) { pickFolder.launch(null) }
    }
    if (refused) Note(stringResource(R.string.photos_no_access), Modifier.padding(horizontal = 16.dp), isProblem = true)
    albums?.let { offered ->
        val chosen = draft.sources.filter { it.kind == SourceKind.PHOTOS }.map { it.locator }.toSet()
        AlbumDialog(offered, chosen, viewModel::setAlbums)
    }
}

@Composable
private fun AlbumDialog(albums: List<Album>, initial: Set<String>, onDone: (Set<Album>?) -> Unit) {
    var chosen by remember { mutableStateOf(albums.filter { it.id in initial }.toSet()) }
    Alert(stringResource(R.string.add_photos), stringResource(R.string.ok), { onDone(chosen) }, { onDone(null) }) {
        if (albums.isEmpty()) Note(stringResource(R.string.no_photos), Modifier.padding(horizontal = 6.dp))
        for (album in albums) {
            val isChosen = album in chosen
            Row(
                Modifier.fillMaxWidth().toggleable(isChosen, role = Role.Checkbox) { chosen = if (it) chosen + album else chosen - album }
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                Mark(isChosen)
                Text("${album.name} (${album.count})")
            }
        }
    }
}

@Composable
private fun Patterns(@StringRes label: Int, patterns: List<String>, onChange: (List<String>) -> Unit) {
    // Keeps line breaks that the list of patterns does not have yet.
    var text by rememberSaveable { mutableStateOf(patterns.joinToString("\n")) }
    if (text.isNotEmpty()) Note(stringResource(label), Modifier.padding(start = 16.dp, top = 10.dp))
    TextLine(text, stringResource(label), isSingle = false) {
        text = it
        onChange(it.lines().map(String::trim).filter(String::isNotEmpty))
    }
}

internal fun relative(time: Instant): String =
    DateUtils.getRelativeTimeSpanString(
        time.toEpochMilliseconds(), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
    ).toString()
