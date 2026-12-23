package app.kuthuri.android

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.kuthuri.domain.Account
import app.kuthuri.domain.BackupFilter
import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.BackupRun
import app.kuthuri.domain.BackupSource
import app.kuthuri.domain.BackupStatus
import app.kuthuri.domain.BackupStore
import app.kuthuri.domain.FailedItem
import app.kuthuri.domain.ProfileId
import app.kuthuri.domain.SourceId
import app.kuthuri.domain.SourceKind
import app.kuthuri.transfers.StorageCoordinator
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class BackupView(val status: BackupStatus, val activity: BackupActivity?)

data class BackupHistory(val profile: ProfileId, val runs: List<BackupRun>, val failed: List<FailedItem>)

@OptIn(ExperimentalCoroutinesApi::class)
class BackupViewModel(
    private val app: Application,
    private val coordinator: StorageCoordinator,
    private val store: BackupStore,
    private val scanner: DeviceScanner,
) : ViewModel() {
    private val account: Account? get() = coordinator.status.value.account

    val profiles: StateFlow<List<BackupView>?> = coordinator.status
        .flatMapLatest { status ->
            val account = status.account ?: return@flatMapLatest emptyFlow()
            combine(store.observeStatus(account.id), BackupWorker.observe(app)) { profiles, activity ->
                profiles.map { BackupView(it, activity[it.profile.id]) }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The profile being edited, not saved yet. */
    val draft: StateFlow<BackupProfile?> field = MutableStateFlow(null)

    /** Set while the user is choosing photo folders. */
    val albums: StateFlow<List<Album>?> field = MutableStateFlow(null)

    private val historyOf = MutableStateFlow<ProfileId?>(null)
    val history: StateFlow<BackupHistory?> = historyOf
        .flatMapLatest { id -> if (id == null) flowOf(null) else observeHistory(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private fun observeHistory(id: ProfileId): Flow<BackupHistory> =
        combine(store.observeRuns(id), store.observeFailed(id)) { runs, failed -> BackupHistory(id, runs, failed) }

    fun showHistory(id: ProfileId?) {
        historyOf.value = id
    }

    fun create() {
        val name = app.getString(R.string.backup_default_name)
        draft.value = BackupProfile(ProfileId(Uuid.random().toString()), name, emptyList())
    }

    fun edit(profile: BackupProfile) {
        draft.value = profile
    }

    fun change(change: (BackupProfile) -> BackupProfile) = draft.update { it?.let(change) }

    fun closeEditor() {
        val abandoned = draft.value ?: return
        draft.value = null
        act { releaseUnused(it, abandoned.sources) }
    }

    fun chooseAlbums() {
        viewModelScope.launch { albums.value = scanner.albums() }
    }

    /** Null leaves the selection as it was. */
    fun setAlbums(chosen: Set<Album>?) {
        val offered = albums.value.orEmpty().map { it.id }.toSet()
        albums.value = null
        if (chosen == null) return
        change { profile ->
            // An album that is empty at the moment is not offered, and stays.
            val (photos, others) = profile.sources.partition { it.kind == SourceKind.PHOTOS && it.locator in offered }
            val selected = chosen.map { album ->
                photos.find { it.locator == album.id } ?: newSource(SourceKind.PHOTOS, album.id, album.name)
            }
            profile.copy(sources = others + selected)
        }
    }

    fun addFolder(tree: Uri) {
        viewModelScope.launch {
            keepAccess(tree)
            val source = newSource(SourceKind.FOLDER, tree.toString(), scanner.folderName(tree))
            change { profile ->
                if (profile.sources.any { it.locator == source.locator }) return@change profile
                profile.copy(sources = profile.sources + source)
            }
        }
    }

    fun createZipImport(files: List<Uri>) {
        viewModelScope.launch {
            files.forEach(::keepAccess)
            // Takeout splits large exports, and what belongs together may be in different parts.
            createImport(SourceKind.IMPORT_ZIP, files.joinToString("\n"), withContext(Dispatchers.IO) { scanner.zipName(files.first()) })
        }
    }

    fun createFolderImport(tree: Uri) {
        viewModelScope.launch {
            keepAccess(tree)
            createImport(SourceKind.IMPORT_FOLDER, tree.toString(), scanner.folderName(tree))
        }
    }

    private fun createImport(kind: SourceKind, locator: String, name: String) {
        draft.value = BackupProfile(
            ProfileId(Uuid.random().toString()), name, listOf(newSource(kind, locator, name)),
            BackupFilter(exclude = listOf(BackupFilter.HIDDEN, "__MACOSX")),
        )
    }

    /** The source's name is the folder that the files go to. */
    fun renameImport(name: String) =
        change { it.copy(name = name, sources = it.sources.map { source -> source.copy(name = name) }) }

    /** Without this, access ends when the app closes. */
    private fun keepAccess(uri: Uri) {
        try {
            app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // The app that has it does not allow this. It works for as long as this one runs.
        }
    }

    private fun newSource(kind: SourceKind, locator: String, name: String) =
        BackupSource(SourceId(Uuid.random().toString()), kind, locator, name)

    fun save() {
        val profile = draft.value ?: return
        draft.value = null
        act { save(it, profile) }
    }

    fun setEnabled(profile: BackupProfile, enabled: Boolean) = act { save(it, profile.copy(isEnabled = enabled)) }

    private suspend fun save(account: Account, profile: BackupProfile) {
        val before = store.profiles(account.id).find { it.id == profile.id }
        BackupWorker.cancel(app, profile.id)
        store.save(account.id, profile, Clock.System.now())
        BackupWorker.schedule(app, profile, restart = true)
        releaseUnused(account, before?.sources.orEmpty())
    }

    fun delete(profile: BackupProfile) {
        draft.value = null
        act {
            BackupWorker.cancel(app, profile.id)
            store.delete(profile.id)
            releaseUnused(it, profile.sources)
        }
    }

    fun runNow(profile: BackupProfile) = BackupWorker.runNow(app, profile)

    fun retryFailed(id: ProfileId) = act { account ->
        store.retryFailed(id)
        store.profiles(account.id).find { it.id == id && it.isEnabled }?.let(::runNow)
    }

    /** Android limits how many folders an app may keep access to. */
    private suspend fun releaseUnused(account: Account, sources: List<BackupSource>) {
        val used = store.profiles(account.id).flatMap { it.sources }.flatMap { it.locator.lines() }.toSet()
        for (locator in sources.filter { it.kind != SourceKind.PHOTOS }.flatMap { it.locator.lines() }) {
            if (locator in used) continue
            try {
                app.contentResolver.releasePersistableUriPermission(
                    Uri.parse(locator), Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            } catch (_: SecurityException) {
                // Already withdrawn by the user or the system.
            }
        }
    }

    private fun act(block: suspend (Account) -> Unit) {
        val account = account ?: return
        viewModelScope.launch { block(account) }
    }
}
