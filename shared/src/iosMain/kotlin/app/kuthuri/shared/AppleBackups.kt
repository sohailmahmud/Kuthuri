package app.kuthuri.shared

import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.BackupSource
import app.kuthuri.domain.BackupStore
import app.kuthuri.domain.FileCategory
import app.kuthuri.domain.ProfileId
import app.kuthuri.transfers.StorageCoordinator
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import platform.Foundation.NSURL

/** Adds what the user picks in the system's own dialogs, and changes to a draft that Swift can make. */
class AppleBackups internal constructor(
    coordinator: StorageCoordinator,
    store: BackupStore,
    photos: PhotoLibrary,
    work: AutomaticWork,
) : BackupModel(coordinator, store, Platform(photos, work)) {
    /** An [AskedProgress] while there are backups or imports that the user asked for, or null. */
    val asked = work.askedProgress

    /** Returns false if the app that has the folder does not give lasting access to it. */
    fun addFolder(folder: NSURL): Boolean {
        addFolder(AppleSourceScanner.locator(folder) ?: return false, folder.lastPathComponent.orEmpty())
        return true
    }

    /** Returns false for the same reason. */
    fun importFolder(folder: NSURL): Boolean {
        createFolderImport(AppleSourceScanner.locator(folder) ?: return false, folder.lastPathComponent.orEmpty())
        return true
    }

    fun importZips(files: List<NSURL>): Boolean {
        val locators = files.map { AppleSourceScanner.locator(it) ?: return false }
        createZipImport(locators, files.first().lastPathComponent.orEmpty().substringBeforeLast('.'))
        return true
    }

    fun rename(name: String) = change { it.copy(name = name) }

    fun removeSource(source: BackupSource) = change { it.copy(sources = it.sources - source) }

    fun toggleCategory(category: FileCategory) = change {
        val now = it.filter.categories
        it.copy(filter = it.filter.copy(categories = if (category in now) now - category else now + category))
    }

    /** One pattern per line. */
    fun setIncluded(text: String) = change { it.copy(filter = it.filter.copy(include = patterns(text))) }

    fun setExcluded(text: String) = change { it.copy(filter = it.filter.copy(exclude = patterns(text))) }

    private fun patterns(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

    fun setHours(hours: Int) = change { it.copy(interval = hours.hours) }

    fun setUnmeteredOnly(only: Boolean) = change { it.copy(unmeteredOnly = only) }

    fun setChargingOnly(only: Boolean) = change { it.copy(chargingOnly = only) }

    fun showRuns(profile: BackupProfile?) = showHistory(profile?.id)

    fun retryAllFailed(history: BackupHistory) = retryFailed(history.profile)

    private class Platform(private val photos: PhotoLibrary, private val work: AutomaticWork) : BackupPlatform {
        override val activity = combine(work.runningBackup, work.waitingBackups) { running, waiting ->
            waiting.associateWith { BackupActivity.WAITING } + listOfNotNull(running).associateWith { BackupActivity.RUNNING }
        }

        override suspend fun albums() = withContext(Dispatchers.IO) { photos.albums() }

        override fun apply(profile: BackupProfile) {
            work.backupChanged(profile.id)
            // Other backups begin when they are due, which a new one is.
            if (profile.isImport && profile.isEnabled) work.requestBackup(profile.id)
        }

        override fun cancel(id: ProfileId) = work.backupChanged(id)

        override fun runNow(profile: BackupProfile) = work.requestBackup(profile.id)

        /** Bookmarks need no giving up. */
        override fun release(locator: String) = Unit
    }
}
