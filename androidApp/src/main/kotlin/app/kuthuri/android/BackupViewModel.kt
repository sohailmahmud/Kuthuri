package app.kuthuri.android

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.viewModelScope
import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.BackupStore
import app.kuthuri.domain.ProfileId
import app.kuthuri.shared.BackupModel
import app.kuthuri.shared.BackupPlatform
import app.kuthuri.transfers.StorageCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Adds keeping access to what the user picks in Android's own dialogs. */
class BackupViewModel(
    private val app: Application,
    coordinator: StorageCoordinator,
    store: BackupStore,
    private val scanner: DeviceScanner,
) : BackupModel(coordinator, store, AndroidBackups(app, scanner)) {
    fun create() = create(app.getString(R.string.backup_default_name))

    fun addFolder(tree: Uri) {
        viewModelScope.launch {
            keepAccess(tree)
            addFolder(tree.toString(), scanner.folderName(tree))
        }
    }

    fun createZipImport(files: List<Uri>) {
        viewModelScope.launch {
            files.forEach(::keepAccess)
            createZipImport(files.map { it.toString() }, withContext(Dispatchers.IO) { scanner.zipName(files.first()) })
        }
    }

    fun createFolderImport(tree: Uri) {
        viewModelScope.launch {
            keepAccess(tree)
            createFolderImport(tree.toString(), scanner.folderName(tree))
        }
    }

    /** Without this, access ends when the app closes. */
    private fun keepAccess(uri: Uri) {
        try {
            app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // The app that has it does not allow this. It works for as long as this one runs.
        }
    }
}

private class AndroidBackups(private val app: Application, private val scanner: DeviceScanner) : BackupPlatform {
    override val activity get() = BackupWorker.observe(app)

    override suspend fun albums() = scanner.albums()

    override fun apply(profile: BackupProfile) = BackupWorker.schedule(app, profile, restart = true)

    override fun cancel(id: ProfileId) = BackupWorker.cancel(app, id)

    override fun runNow(profile: BackupProfile) = BackupWorker.runNow(app, profile)

    override fun release(locator: String) {
        try {
            app.contentResolver.releasePersistableUriPermission(Uri.parse(locator), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // Already withdrawn by the user or the system.
        }
    }
}
