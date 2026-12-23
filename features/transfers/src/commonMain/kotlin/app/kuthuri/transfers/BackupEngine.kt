package app.kuthuri.transfers

import app.kuthuri.domain.Account
import app.kuthuri.domain.BackupItem
import app.kuthuri.domain.BackupItemId
import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.BackupRun
import app.kuthuri.domain.BackupSource
import app.kuthuri.domain.BackupStore
import app.kuthuri.domain.FileIndex
import app.kuthuri.domain.FileLibrary
import app.kuthuri.domain.FolderId
import app.kuthuri.domain.ProfileId
import app.kuthuri.storage.StorageException
import app.kuthuri.storage.StorageProvider
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.IOException
import okio.Source

class SourceFile(
    /** Identifies the file within its source for as long as it stays where it is. */
    val key: String,
    /** Names of the folders between the source and the file. */
    val folders: List<String>,
    val name: String,
    val mimeType: String,
    /** Null if it cannot be known without reading the file. */
    val sizeBytes: Long?,
    val modifiedAt: Instant?,
    val open: () -> Source,
)

/** Lists what a source holds at the moment. */
fun interface SourceScanner {
    /** Throws [SourceUnavailableException] rather than returning part of a source. */
    suspend fun scan(source: BackupSource): List<SourceFile>

    /** The files of earlier scans are not needed any more. */
    fun release() {}
}

/** Access was withdrawn, or the storage is not there. The [message] is shown to the user. */
class SourceUnavailableException(message: String) : Exception(message)

/**
 * Copies new and changed files from a profile's sources into the library. Nothing is ever deleted there because it
 * disappeared from the device, and files the user deleted from the library stay deleted until they change here.
 *
 * One file at a time is staged and sent, so a large backup needs little free space and can stop at any moment.
 */
class BackupEngine(
    private val store: BackupStore,
    private val library: FileLibrary,
    private val index: FileIndex,
    private val transfers: TransferEngine,
    private val sync: SyncEngine,
    private val provider: StorageProvider,
    private val scanner: SourceScanner,
    private val deviceName: String,
    private val clock: Clock,
) {
    private val lock = Mutex()

    private class Found(val source: BackupSource, val file: SourceFile, val item: BackupItem?) {
        val id get() = BackupItemId(source.id, file.key)
    }

    /** Backs up one profile. Runs wait for each other. */
    suspend fun run(
        account: Account,
        profileId: ProfileId,
        onProgress: suspend (BackupRun) -> Unit = {},
    ): DrainResult = lock.withLock {
        val profile = store.profiles(account.id).find { it.id == profileId && it.isEnabled } ?: return DrainResult.Finished
        try {
            Running(account, profile, store.startRun(profileId, clock.now()), onProgress).run()
        } finally {
            scanner.release()
        }
    }

    private inner class Running(
        val account: Account,
        val profile: BackupProfile,
        var run: BackupRun,
        val onProgress: suspend (BackupRun) -> Unit,
    ) {
        private val problems = mutableListOf<String>()
        private var lacksSpace = false
        private val folders = mutableMapOf<Pair<BackupSource, String>, FolderId>()

        suspend fun run(): DrainResult {
            var result: DrainResult? = null
            try {
                result = work()
            } catch (e: StorageException.Unauthorized) {
                problems += e.message.orEmpty()
                result = DrainResult.SignedOut
            } catch (e: StorageException) {
                problems += e.message.orEmpty()
                result = DrainResult.RetryLater((e as? StorageException.RateLimited)?.retryAfter ?: RETRY)
            } finally {
                // Also when cancelled, for example because Wi-Fi was lost.
                val outcome =
                    if (result == DrainResult.Finished) BackupRun.Outcome.COMPLETED else BackupRun.Outcome.STOPPED
                val message = problems.distinct().joinToString("\n").ifEmpty { null }
                withContext(NonCancellable) {
                    store.updateRun(run.copy(finishedAt = clock.now(), outcome = outcome, message = message))
                }
            }
            return result
        }

        private suspend fun work(): DrainResult {
            resume().let { if (it != DrainResult.Finished) return it }
            // Folders and files from other devices, or from before a reinstall, must not be created again.
            sync.refresh(account)
            val found = profile.sources.flatMap { find(it) }
            report(run.copy(total = run.total + found.size))
            var failuresInARow = 0
            for (next in found) {
                val size = enqueue(next) ?: continue
                val result = transfers.drain(account, profile.id)
                if (result != DrainResult.Finished) return result
                val state = store.state(next.id)
                count(state, size)
                failuresInARow = if (state == BackupItem.State.FAILED) failuresInARow + 1 else 0
                // More likely the connection than the files. Trying them all would use up their attempts.
                if (failuresInARow >= MAX_FAILURES_IN_A_ROW) return DrainResult.RetryLater(RETRY)
            }
            return if (lacksSpace) DrainResult.RetryLater(RETRY) else DrainResult.Finished
        }

        /** Sends what an interrupted run had staged. */
        private suspend fun resume(): DrainResult {
            val pending = profile.sources.flatMap { source ->
                store.items(source.id).filterValues { it.state == BackupItem.State.PENDING }
                    .map { (key, item) -> BackupItemId(source.id, key) to item.sizeBytes }
            }
            val result = transfers.drain(account, profile.id)
            for ((id, size) in pending) {
                val state = store.state(id)
                if (state != BackupItem.State.PENDING) {
                    run = run.copy(total = run.total + 1)
                    count(state, size)
                }
            }
            return result
        }

        private suspend fun find(source: BackupSource): List<Found> {
            val matches = profile.filter.matcher()
            val files = try {
                scanner.scan(source).filter { it.sizeBytes != 0L && matches(it.folders, it.name, it.mimeType) }
            } catch (e: SourceUnavailableException) {
                problems += "${source.name}: ${e.message}"
                return emptyList()
            }
            val items = store.items(source.id)
            val present = files.mapTo(mutableSetOf()) { it.key }
            store.forgetFailed(source.id, items.filter { it.value.state == BackupItem.State.FAILED && it.key !in present }.keys)
            return files.map { Found(source, it, items[it.key]) }.filter(::isDue)
                .sortedByDescending { it.file.modifiedAt ?: Instant.DISTANT_PAST }
        }

        private fun isDue(found: Found): Boolean {
            val item = found.item ?: return true
            if (item.sizeBytes != (found.file.sizeBytes ?: 0) || item.modifiedAt != found.file.modifiedAt) return true
            return when (item.state) {
                BackupItem.State.PENDING -> true
                BackupItem.State.DONE -> item.isLost
                BackupItem.State.FAILED -> item.attempts < BackupStore.MAX_ATTEMPTS
            }
        }

        /** Returns how many bytes there are to send, or null if there is nothing. */
        private suspend fun enqueue(found: Found): Long? {
            val file = found.file
            val expected = file.sizeBytes ?: 0
            if (!store.markPending(found.id, file.name, expected, file.modifiedAt, clock.now())) return null
            if (expected > provider.maxObjectBytes) {
                return fail(found, "File is larger than the storage provider allows", isPermanent = true)
            }
            val replaces = found.item?.fileId?.let { library.findFile(account.id, it) }
            val stored = found.item?.versionId?.let { index.findVersion(account.id, it) }
            val source = UploadSource(file.name, file.mimeType, file.modifiedAt, sizeBytes = expected, open = file.open)
            return try {
                val folder = if (replaces == null) folder(found.source, file.folders) else null
                val job = transfers.enqueueUpload(account.id, source, folder, replaces, BackupUpload(found.id, stored))
                file.sizeBytes ?: transfers.sizeOf(job)
            } catch (e: StorageException.Rejected) {
                fail(found, e.message.orEmpty(), isPermanent = true)
            } catch (e: LowSpaceException) {
                // Does not use up an attempt. A smaller file may still fit.
                problems += e.message.orEmpty()
                lacksSpace = true
                null
            } catch (e: IOException) {
                fail(found, e.message ?: "Could not read the file", isPermanent = false)
            }
        }

        private suspend fun fail(found: Found, error: String, isPermanent: Boolean): Long? {
            store.markFailed(found.id, error, isPermanent, clock.now())
            count(BackupItem.State.FAILED, 0)
            return null
        }

        private suspend fun folder(source: BackupSource, path: List<String>): FolderId {
            val key = path.joinToString("/")
            folders[source to key]?.let { return it }
            val known = store.folder(source.id, key)?.takeIf { library.isUsable(account.id, it) }
            val folder = known ?: if (path.isNotEmpty()) {
                library.ensureFolder(account.id, folder(source, path.dropLast(1)), path.last(), clock.now())
            } else {
                val place = if (source.kind.isImport) listOf(IMPORT_FOLDER) else listOf(ROOT_FOLDER, deviceName)
                (place + source.name).fold(null as FolderId?) { parent, name ->
                    library.ensureFolder(account.id, parent, name, clock.now())
                }!!
            }
            if (known == null) store.setFolder(source.id, key, folder)
            folders[source to key] = folder
            return folder
        }

        private suspend fun count(state: BackupItem.State?, sizeBytes: Long) = when (state) {
            BackupItem.State.DONE -> report(run.copy(done = run.done + 1, bytes = run.bytes + sizeBytes))
            BackupItem.State.FAILED -> report(run.copy(failed = run.failed + 1))
            BackupItem.State.PENDING, null -> Unit
        }

        private suspend fun report(updated: BackupRun) {
            run = updated
            store.updateRun(updated)
            onProgress(updated)
        }
    }

    private companion object {
        /** Not translated: a second device has to find the same folder. */
        const val ROOT_FOLDER = "Backups"
        const val IMPORT_FOLDER = "Imports"
        const val MAX_FAILURES_IN_A_ROW = 3
        val RETRY = 15.minutes
    }
}
