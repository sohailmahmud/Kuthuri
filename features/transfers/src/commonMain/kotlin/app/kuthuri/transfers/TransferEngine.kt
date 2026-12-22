package app.kuthuri.transfers

import app.kuthuri.domain.Account
import app.kuthuri.domain.AccountId
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileIndex
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.JobId
import app.kuthuri.domain.RemoteObject
import app.kuthuri.domain.RemoteObjectStatus
import app.kuthuri.domain.RemoteRef
import app.kuthuri.domain.TransferDirection
import app.kuthuri.domain.TransferJob
import app.kuthuri.domain.TransferOutcome
import app.kuthuri.domain.TransferState
import app.kuthuri.domain.TransferStore
import app.kuthuri.domain.VersionId
import app.kuthuri.storage.ManifestKind
import app.kuthuri.storage.ObjectManifest
import app.kuthuri.storage.RemoteEntry
import app.kuthuri.storage.StorageException
import app.kuthuri.storage.StorageProvider
import app.kuthuri.storage.copyHashing
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Source
import okio.buffer
import okio.use

class UploadSource(
    val name: String,
    val mimeType: String,
    val modifiedAt: Instant?,
    val open: () -> Source,
)

sealed interface DrainResult {
    data object Finished : DrainResult

    /** Work remains but the session has ended. Drain again after signing in. */
    data object SignedOut : DrainResult

    /** Work remains but the provider asked for a pause too long to sit through. */
    data class RetryLater(val after: Duration) : DrainResult
}

/**
 * Runs persistent uploads and restores one at a time.
 *
 * An upload is staged and hashed before it is queued, so what is sent is exactly what was hashed, and a queued job
 * survives process death. Running serially keeps duplicate detection free of races and stays gentle on provider
 * limits.
 */
class TransferEngine(
    private val provider: StorageProvider,
    private val index: FileIndex,
    private val transfers: TransferStore,
    private val fileSystem: FileSystem,
    private val stagingDir: Path,
    private val restoreDir: Path,
    private val deviceName: String,
    private val clock: Clock,
    private val io: CoroutineDispatcher,
) {
    private class Active(val id: JobId, val coroutine: Job)

    private val drainLock = Mutex()

    /** Held while staging, so clean-up cannot take a staged file that has no job yet. */
    private val stagingLock = Mutex()
    private val active = MutableStateFlow<Active?>(null)

    /** Copies [source] into staging and queues it. Works offline. */
    suspend fun enqueueUpload(accountId: AccountId, source: UploadSource): JobId = stagingLock.withLock {
        val jobId = Uuid.random().toString()
        val dir = stagingDir / jobId
        try {
            val staged = dir / stagedName(source.name)
            val copy = withContext(io) {
                fileSystem.createDirectories(dir)
                source.open().buffer().use { fileSystem.copyHashing(it, staged) }
            }
            if (copy.sizeBytes == 0L) throw StorageException.Rejected("Empty files cannot be stored")
            if (copy.sizeBytes > provider.maxObjectBytes) {
                throw StorageException.Rejected("File is larger than the storage provider allows")
            }
            val now = clock.now()
            val version = FileVersion(
                id = VersionId(Uuid.random().toString()),
                fileId = FileId(Uuid.random().toString()),
                name = source.name,
                mimeType = source.mimeType,
                hash = copy.hash,
                sizeBytes = copy.sizeBytes,
                modifiedAt = source.modifiedAt,
                createdAt = now,
                deviceId = localDevice(),
            )
            transfers.add(newJob(jobId, accountId, TransferDirection.UPLOAD, version, staged, now))
            JobId(jobId)
        } catch (e: Throwable) {
            withContext(NonCancellable + io) { deleteQuietly(dir) }
            throw e
        }
    }

    suspend fun enqueueRestore(accountId: AccountId, versionId: VersionId): JobId {
        val version = index.findVersion(accountId, versionId)
            ?: throw StorageException.NotFound("This file is not in the index")
        val id = Uuid.random().toString()
        transfers.add(
            newJob(id, accountId, TransferDirection.RESTORE, version, restoreDir / id / "content", clock.now()),
        )
        return JobId(id)
    }

    suspend fun cancel(id: JobId) {
        if (!transfers.cancel(id)) return
        val running = active.value?.takeIf { it.id == id }
        // A running job removes its own files once it has stopped using them.
        if (running != null) running.coroutine.cancel() else transfers.find(id)?.let { discardLocalFiles(it) }
    }

    suspend fun retry(id: JobId) = transfers.retry(id)

    /** Deletes a restored copy once it has been exported. */
    suspend fun discardRestored(job: TransferJob) {
        if (job.direction == TransferDirection.RESTORE) discardLocalFiles(job)
    }

    /** Works through the queue until it is empty or cannot make progress. */
    suspend fun drain(account: Account): DrainResult = drainLock.withLock {
        transfers.requeueInterrupted()
        removeOrphanedStaging()
        runQueue(account)
    }

    private suspend fun runQueue(account: Account): DrainResult {
        while (true) {
            val job = transfers.claimNext(account.id, clock.now()) ?: return DrainResult.Finished
            runClaimed(account, job)?.let { return it }
        }
    }

    /** Returns null to carry on with the next job. */
    private suspend fun runClaimed(account: Account, job: TransferJob): DrainResult? {
        try {
            supervisorScope {
                val work = async {
                    when (job.direction) {
                        TransferDirection.UPLOAD -> upload(account, job)
                        TransferDirection.RESTORE -> restore(account, job)
                    }
                }
                active.value = Active(job.id, work)
                // The user may have cancelled between the claim and the line above.
                if (transfers.find(job.id)?.state == TransferState.CANCELLED) work.cancel()
                work.await()
            }
        } catch (e: CancellationException) {
            if (!currentCoroutineContext()[Job]!!.isActive) {
                withContext(NonCancellable) { transfers.requeue(job.id, job.attempts, null) }
                throw e
            }
            discardLocalFiles(job)
        } catch (e: StorageException.Unauthorized) {
            transfers.requeue(job.id, job.attempts, e.message)
            return DrainResult.SignedOut
        } catch (e: StorageException.RateLimited) {
            transfers.requeue(job.id, job.attempts, e.message)
            if (e.retryAfter > MAX_INLINE_WAIT) return DrainResult.RetryLater(e.retryAfter)
            delay(e.retryAfter)
        } catch (e: StorageException.Transient) {
            val attempts = job.attempts + 1
            if (attempts >= MAX_ATTEMPTS) {
                transfers.fail(job.id, e.message.orEmpty())
            } else {
                transfers.requeue(job.id, attempts, e.message)
                delay(FIRST_BACKOFF * (1 shl (attempts - 1)))
            }
        } catch (e: StorageException) {
            transfers.fail(job.id, e.message.orEmpty())
        } catch (e: IOException) {
            transfers.fail(job.id, e.message ?: "Could not read or write a local file")
        } finally {
            active.value = null
        }
        return null
    }

    private suspend fun upload(account: Account, job: TransferJob) {
        val staged = job.localPath.toPath()
        // Re-sending a known file under its existing identity repairs it if its content went missing.
        val existing = index.findVersion(account.id, job.version.name, job.version.hash)
        val version = existing ?: job.version

        val previousAttempt = job.startedAt?.let { findPublished(account, version.id, since = it) }
        if (previousAttempt != null) {
            val remote = previousAttempt.toRemoteObject()
            val outcome = if (remote != null) TransferOutcome.UPLOADED else TransferOutcome.REFERENCED
            finish(job, outcome, previousAttempt.manifest.version, remote)
            return
        }

        if (hasUsableObject(account, version)) {
            if (existing != null) {
                finish(job, TransferOutcome.ALREADY_STORED, null, null)
            } else {
                provider.publish(account.containerRef, ObjectManifest(ManifestKind.REFERENCE, version))
                finish(job, TransferOutcome.REFERENCED, version, null)
            }
            return
        }

        if (!withContext(io) { fileSystem.exists(staged) }) {
            throw StorageException.Rejected("The staged copy was removed; add the file again")
        }
        val ref = provider.upload(
            containerRef = account.containerRef,
            file = staged,
            manifest = ObjectManifest(ManifestKind.OBJECT, version),
            onProgress = progressRecorder(job.id),
        )
        finish(job, TransferOutcome.UPLOADED, version, RemoteObject(ref, version.hash, version.sizeBytes))
    }

    /**
     * Looks for the result of an attempt that was cut off after reaching the provider but before being recorded here.
     */
    private suspend fun findPublished(account: Account, id: VersionId, since: Instant): RemoteEntry? =
        provider.enumerate(account.containerRef)
            .takeWhile { it.uploadedAt >= since - CLOCK_SKEW }
            .firstOrNull { it.manifest.version.id == id }

    private suspend fun hasUsableObject(account: Account, version: FileVersion): Boolean =
        index.findAvailableObjects(account.id, version.hash, version.sizeBytes).any { ref ->
            provider.exists(ref).also { exists ->
                if (!exists) index.setObjectStatus(account.id, ref, RemoteObjectStatus.MISSING)
            }
        }

    private suspend fun restore(account: Account, job: TransferJob) {
        val version = job.version
        for (ref in index.findAvailableObjects(account.id, version.hash, version.sizeBytes)) {
            // The second try rules out damage to the provider's local cache.
            repeat(2) {
                try {
                    if (fetchVerified(ref, job)) {
                        transfers.complete(job.id, TransferOutcome.RESTORED, null, null, clock.now())
                        return
                    }
                } catch (_: StorageException.NotFound) {
                    index.setObjectStatus(account.id, ref, RemoteObjectStatus.MISSING)
                    return@repeat
                }
            }
            if (ref in index.findAvailableObjects(account.id, version.hash, version.sizeBytes)) {
                index.setObjectStatus(account.id, ref, RemoteObjectStatus.CORRUPT)
            }
        }
        throw StorageException.Rejected("No intact remote copy of this file was found")
    }

    /** Leaves nothing at the destination unless the content matches its hash. */
    private suspend fun fetchVerified(ref: RemoteRef, job: TransferJob): Boolean {
        val cached = provider.download(ref, progressRecorder(job.id))
        val target = job.localPath.toPath()
        val partial = target.parent!! / "content.part"
        val intact = withContext(io) {
            fileSystem.createDirectories(target.parent!!)
            val copy = fileSystem.source(cached).buffer().use { fileSystem.copyHashing(it, partial) }
            val matches = copy.hash == job.version.hash
            if (matches) fileSystem.atomicMove(partial, target) else fileSystem.delete(partial)
            matches
        }
        provider.releaseDownload(ref)
        return intact
    }

    private suspend fun finish(
        job: TransferJob,
        outcome: TransferOutcome,
        version: FileVersion?,
        remote: RemoteObject?,
    ) = withContext(NonCancellable) {
        transfers.complete(job.id, outcome, version, remote, clock.now())
        discardLocalFiles(job)
    }

    /** Limits progress writes, which would otherwise wake every observer for each network packet. */
    private fun progressRecorder(id: JobId): suspend (Long) -> Unit {
        var last = Instant.DISTANT_PAST
        return { bytes ->
            val now = clock.now()
            if (now - last >= PROGRESS_INTERVAL) {
                last = now
                transfers.setProgress(id, bytes)
            }
        }
    }

    private suspend fun localDevice(): DeviceId = index.localDevice(deviceName, clock.now())

    private suspend fun discardLocalFiles(job: TransferJob) = withContext(io) {
        deleteQuietly(job.localPath.toPath().parent!!)
    }

    /** Staging directories without a job come from a process killed while copying. */
    private suspend fun removeOrphanedStaging() = stagingLock.withLock {
        val inUse = transfers.unfinishedLocalPaths().map { it.toPath().parent }.toSet()
        withContext(io) {
            fileSystem.listOrNull(stagingDir).orEmpty().filter { it !in inUse }.forEach { deleteQuietly(it) }
        }
    }

    private fun deleteQuietly(path: Path) {
        try {
            fileSystem.deleteRecursively(path)
        } catch (_: IOException) {
            // Left for removeOrphanedStaging.
        }
    }

    private fun newJob(
        id: String,
        accountId: AccountId,
        direction: TransferDirection,
        version: FileVersion,
        path: Path,
        now: Instant,
    ) = TransferJob(
        id = JobId(id),
        accountId = accountId,
        direction = direction,
        state = TransferState.QUEUED,
        version = version,
        localPath = path.toString(),
        bytesDone = 0,
        attempts = 0,
        startedAt = null,
        createdAt = now,
        outcome = null,
        lastError = null,
    )

    private companion object {
        const val MAX_ATTEMPTS = 5
        const val MAX_NAME_BYTES = 200
        val FIRST_BACKOFF = 2.seconds
        val MAX_INLINE_WAIT = 1.minutes
        val CLOCK_SKEW = 1.days
        val PROGRESS_INTERVAL = 500.milliseconds

        /** Providers may show the local file name remotely, so it is kept whenever it is a safe path segment. */
        fun stagedName(name: String): String {
            val safe = name.isNotBlank() && name != "." && name != ".." &&
                name.none { it == '/' || it == '\\' || it.code < 32 } &&
                name.encodeToByteArray().size <= MAX_NAME_BYTES
            return if (safe) name else "file"
        }
    }
}
