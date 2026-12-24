package app.kuthuri.android

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.lifecycle.viewModelScope
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.FileLibrary
import app.kuthuri.domain.FileSort
import app.kuthuri.domain.JobId
import app.kuthuri.domain.SyncJournal
import app.kuthuri.domain.TransferJob
import app.kuthuri.domain.TransferStore
import app.kuthuri.shared.ExplorerModel
import app.kuthuri.shared.Notice
import app.kuthuri.shared.SharedFile
import app.kuthuri.shared.ViewSettings
import app.kuthuri.transfers.PreviewStore
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.SyncEngine
import app.kuthuri.transfers.TransferEngine
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath

/** Adds what involves other Android apps: their documents, and links to files here. */
class ExplorerViewModel(
    private val app: Application,
    auth: AuthGateway,
    coordinator: StorageCoordinator,
    library: FileLibrary,
    private val transfers: TransferStore,
    engine: TransferEngine,
    previews: PreviewStore,
    sync: SyncEngine,
    journal: SyncJournal,
    private val documents: DocumentReader,
    appearance: Appearance,
) : ExplorerModel(
    auth, coordinator, library, transfers, engine, previews, sync, journal, SavedViewSettings(app),
    startWithPhotos = appearance.look.value.startWithPhotos,
    requestTransfers = { TransferWorker.enqueue(app) },
) {
    val navigator = Navigator(this, appearance.look.value.startWithPhotos)

    fun add(uris: List<Uri>) = add(uris.asFlow().map(documents::describe))

    fun addVersion(file: FileEntry, uri: Uri) = addVersion(file, flowOf(uri).map(documents::describe))

    /** A link that lets one chosen app read a file. */
    fun shareableUri(file: SharedFile): Uri =
        FileProvider.getUriForFile(app, "${app.packageName}.files", file.path.toFile(), file.name)

    fun shareableUri(job: TransferJob): Uri = shareableUri(SharedFile(job.localPath.toPath(), job.version.name))

    fun export(id: JobId, target: Uri) {
        viewModelScope.launch {
            val job = transfers.find(id) ?: return@launch
            val saved = withContext(Dispatchers.IO) {
                try {
                    // "wt" truncates, in case an existing longer file was chosen.
                    app.contentResolver.openOutputStream(target, "wt")?.use { out ->
                        File(job.localPath).inputStream().use { it.copyTo(out) }
                    } != null
                } catch (_: IOException) {
                    false
                } catch (_: SecurityException) {
                    false
                }
            }
            report(if (saved) Notice.SAVED else Notice.SAVE_FAILED)
        }
    }
}

private class SavedViewSettings(context: Context) : ViewSettings {
    private val preferences = context.getSharedPreferences("explorer", Context.MODE_PRIVATE)

    override var sort: FileSort
        get() = FileSort.entries.find { it.name == preferences.getString("sort", null) } ?: FileSort.NAME
        set(value) = preferences.edit { putString("sort", value.name) }

    override var grid: Boolean
        get() = preferences.getBoolean("grid", false)
        set(value) = preferences.edit { putBoolean("grid", value) }
}
