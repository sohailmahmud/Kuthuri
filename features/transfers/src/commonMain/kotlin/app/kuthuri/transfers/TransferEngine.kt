package app.kuthuri.transfers

import app.kuthuri.domain.Account
import app.kuthuri.domain.AccountId
import app.kuthuri.domain.BackupItemId
import app.kuthuri.domain.ContentHash
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileIndex
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.FolderId
import app.kuthuri.domain.JobId
import app.kuthuri.domain.MediaInfo
import app.kuthuri.domain.ProfileId
import app.kuthuri.domain.RemoteObject
import app.kuthuri.domain.RemoteObjectStatus
import app.kuthuri.domain.RemoteRef
import app.kuthuri.domain.TransferDirection
import app.kuthuri.domain.TransferJob
import app.kuthuri.domain.TransferOutcome
import app.kuthuri.domain.TransferState
import app.kuthuri.domain.TransferStore
import app.kuthuri.domain.VersionId
import app.kuthuri.domain.heads
import app.kuthuri.storage.ManifestCodec
import app.kuthuri.storage.ManifestKind
import app.kuthuri.storage.ObjectManifest
import app.kuthuri.storage.RemoteEntry
import app.kuthuri.storage.StorageException
import app.kuthuri.storage.StorageProvider
import app.kuthuri.storage.Tombstone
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.HashingSource
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Source
import okio.blackholeSink
import okio.buffer
import okio.use

class UploadSource(
    val name: String,
    val mimeType: String,
    val modifiedAt: Instant?,
    /** For a vault file. [open] then gives encrypted content, and the other values reveal nothing. */
    val sealed: String? = null,
    /** As far as is known beforehand. */
    val sizeBytes: Long = 0,
    val open: () -> Source,
)

/** This device has too little space left. Making room solves it, so the file itself is not at fault. */
class LowSpaceException : IOException("There is not enough free space on this device")

/** The source file an upload is for, and the version last [stored] from it, if that is still known. */
class BackupUpload(val item: BackupItemId, val stored: FileVersion?)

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
    private val sync: SyncEngine,
    private val previews: PreviewStore,
    private val inspector: MediaInspector,
    private val fileSystem: FileSystem,
    private val stagingDir: Path,
    private val restoreDir: Path,
    private val deviceName: String,
    private val clock: Clock,
    private val io: CoroutineDispatcher,
    /** Space left where [stagingDir] and [restoreDir] are. */
    private val freeBytes: () -> Long = { Long.MAX_VALUE },
) {
    private class Active(val id: JobId, val coroutine: Job)

    private val drainLock = Mutex()

    /** Held while staging, so clean-up cannot take a staged file that has no job yet. */
    private val stagingLock = Mutex()
    private val active = MutableStateFlow<Active?>(null)

    /** How much of the file on its way is done, from 0 to 1. */
    val currentShare: StateFlow<Double> field = MutableStateFlow(0.0)

    /**
     * Copies [source] into staging and queues it, as a new file in [folderId] or as a new version of [replaces].
     * Works offline. Uploads made by a [backup] wait for [drain] to be called for its profile.
     */
    suspend fun enqueueUpload(
        accountId: AccountId,
        source: UploadSource,
        folderId: FolderId? = null,
        replaces: FileEntry? = null,
        backup: BackupUpload? = null,
    ): JobId = stagingLock.withLock {
        val jobId = Uuid.random().toString()
        val dir = stagingDir / jobId
        requireAllowedSize(source.sizeBytes)
        try {
            val staged = dir / stagedName(source.name)
            val copy = withContext(io) {
                requireSpace(source.sizeBytes)
                fileSystem.createDirectories(dir)
                source.open().buffer().use { fileSystem.copyHashing(it, staged, provider.maxObjectBytes) }
            }
            if (copy.sizeBytes == 0L) throw StorageException.Rejected("Empty files cannot be stored")
            requireAllowedSize(copy.sizeBytes)
            val media = withContext(io) { inspect(staged, source.mimeType, copy.hash) }
            val now = clock.now()
            val stored = backup?.stored
            // The content is as it was when last stored: only check that it is still there.
            val version = if (stored?.hash == copy.hash) stored else FileVersion(
                id = VersionId(Uuid.random().toString()),
                fileId = replaces?.id ?: FileId(Uuid.random().toString()),
                // A new version keeps the file's name, whatever the document it came from is called.
                name = replaces?.name ?: source.name,
                mimeType = source.mimeType,
                hash = copy.hash,
                sizeBytes = copy.sizeBytes,
                modifiedAt = source.modifiedAt,
                createdAt = now,
                deviceId = localDevice(),
                media = media,
                parents = when {
                    replaces == null -> emptyList()
                    // Not the newest: if another device has changed the file since, the user has to choose.
                    stored != null -> listOf(stored.id)
                    else -> heads(accountId, replaces.id)
                },
                sealed = source.sealed,
            )
            // Found out now, while the user is still there to choose another name.
            ManifestCodec.encode(ObjectManifest(ManifestKind.OBJECT, version))
            val job = newJob(jobId, accountId, TransferDirection.UPLOAD, version, staged.toString(), now, folderId)
            transfers.add(job.copy(backup = backup?.item))
            JobId(jobId)
        } catch (e: Throwable) {
            withContext(NonCancellable + io) { deleteQuietly(dir) }
            throw e
        }
    }

    private suspend fun heads(accountId: AccountId, fileId: FileId): List<VersionId> =
        // The limit keeps the record short enough to store. Any others stay flagged for another round.
        index.versions(accountId, fileId).heads().take(MAX_PARENTS).map { it.id }

    /** Media details are optional extras, so a file nothing can read is still stored. */
    private fun inspect(file: Path, mimeType: String, hash: ContentHash): MediaInfo? {
        val preview = previews.pathFor(hash)
        fileSystem.createDirectories(preview.parent!!)
        return inspector.inspect(file, mimeType, preview)
    }

    /**
     * Queues a copy of a stored file, named [name], in [folderId]. The content is shared, so only a reference is sent.
     */
    suspend fun enqueueCopy(accountId: AccountId, source: FileVersion, name: String, folderId: FolderId?): JobId {
        val id = Uuid.random().toString()
        val now = clock.now()
        val version = source.copy(
            id = VersionId(Uuid.random().toString()),
            fileId = FileId(Uuid.random().toString()),
            name = name,
            createdAt = now,
            deviceId = localDevice(),
            parents = emptyList(),
        )
        transfers.add(newJob(id, accountId, TransferDirection.UPLOAD, version, localPath = "", now, folderId))
        return JobId(id)
    }

    /**
     * Queues making an earlier version, or one of several conflicting ones, the current version of [file]. It becomes
     * a new version with the same content, so nothing in the history is lost.
     */
    suspend fun enqueueRevert(accountId: AccountId, file: FileEntry, source: FileVersion): JobId {
        val id = Uuid.random().toString()
        val now = clock.now()
        val version = source.copy(
            id = VersionId(Uuid.random().toString()),
            name = file.name,
            createdAt = now,
            deviceId = localDevice(),
            parents = heads(accountId, file.id),
        )
        transfers.add(newJob(id, accountId, TransferDirection.UPLOAD, version, localPath = "", now))
        return JobId(id)
    }

    suspend fun enqueueRestore(accountId: AccountId, versionId: VersionId): JobId {
        val version = index.findVersion(accountId, versionId)
            ?: throw StorageException.NotFound("This file is not in the index")
        val id = Uuid.random().toString()
        transfers.add(
            newJob(id, accountId, TransferDirection.RESTORE, version, (restoreDir / id / "content").toString(), clock.now()),
        )
        return JobId(id)
    }

    /**
     * Waits until a version is in the local restore directory, and returns where. One that is there already is not
     * downloaded again. [onQueued] has to see to it that [drain] is called. Whoever stops waiting ends the download.
     */
    suspend fun fetch(accountId: AccountId, version: FileVersion, onQueued: () -> Unit): TransferJob {
        transfers.observeJobs(accountId).first().find {
            it.direction == TransferDirection.RESTORE && it.state == TransferState.COMPLETED && it.version.id == version.id
        }?.takeIf { withContext(io) { fileSystem.exists(it.localPath.toPath()) } }?.let { return it }
        val id = enqueueRestore(accountId, version.id)
        onQueued()
        val job = try {
            transfers.observeJobs(accountId).map { jobs -> jobs.find { it.id == id } }.first { job ->
                job == null || (job.state != TransferState.QUEUED && job.state != TransferState.RUNNING)
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                cancel(id)
                transfers.clearFinished(id)
            }
            throw e
        }
        if (job?.state != TransferState.COMPLETED) {
            throw StorageException.NotFound(job?.lastError ?: "The download was cancelled")
        }
        return job
    }

    suspend fun cancel(id: JobId) {
        if (!transfers.cancel(id)) return
        val running = active.value?.takeIf { it.id == id }
        // A running job removes its own files once it has stopped using them.
        if (running != null) running.coroutine.cancel() else transfers.find(id)?.let { discardLocalFiles(it) }
    }

    suspend fun retry(id: JobId) = transfers.retry(id)

    internal suspend fun sizeOf(id: JobId): Long = transfers.find(id)?.version?.sizeBytes ?: 0

    /** Deletes a restored copy once it has been exported. */
    suspend fun discardRestored(job: TransferJob) {
        if (job.direction == TransferDirection.RESTORE) discardLocalFiles(job)
    }

    /** Deletes a restored copy and forgets that there was one. */
    suspend fun forgetRestored(job: TransferJob) {
        discardRestored(job)
        transfers.clearFinished(job.id)
    }

    /**
     * Works through the queue until it is empty or cannot make progress. Uploads made by backups are left alone,
     * except those of the profile [backup].
     */
    suspend fun drain(account: Account, backup: ProfileId? = null): DrainResult = drainLock.withLock {
        transfers.requeueInterrupted()
        removeOrphanedStaging()
        val result = runQueue(account, backup)
        if (result == DrainResult.Finished && backup == null) purge(account) else result
    }

    /**
     * Deletes the remote side of files the user removed for good. Holding [drainLock] keeps uploads from starting to
     * reuse an object while it is being deleted.
     */
    private suspend fun purge(account: Account): DrainResult {
        if (index.filesToPurge(account.id).isEmpty()) return DrainResult.Finished
        return try {
            // Another device may have begun sharing this content, or changed a file, which calls off its deletion.
            sync.withFreshIndex(account) {
                index.filesToPurge(account.id).forEach { purge(account, it) }
            }
            DrainResult.Finished
        } catch (_: StorageException.Unauthorized) {
            DrainResult.SignedOut
        } catch (e: StorageException.RateLimited) {
            DrainResult.RetryLater(e.retryAfter)
        } catch (_: StorageException) {
            DrainResult.RetryLater(PURGE_RETRY)
        }
    }

    private suspend fun purge(account: Account, fileId: FileId) {
        // Tombstones go first: if this is cut short, the file must stay deleted everywhere.
        for (versions in index.versions(account.id, fileId).chunked(Tombstone.MAX_VERSIONS)) {
            val ids = versions.map { it.id }.toSet()
            provider.publish(account.containerRef, Tombstone(fileId, ids, clock.now(), localDevice()))
        }
        for (remote in index.objectsOnlyUsedBy(account.id, fileId)) {
            provider.delete(remote.ref)
            index.forgetObject(account.id, remote.ref)
            withContext(io) { deleteQuietly(previews.pathFor(remote.hash)) }
        }
        index.forgetFile(account.id, fileId)
    }

    private suspend fun runQueue(account: Account, backup: ProfileId?): DrainResult {
        while (true) {
            val job = transfers.claimNext(account.id, backup, clock.now()) ?: return DrainResult.Finished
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
                if ((transfers.find(job.id)?.state ?: TransferState.CANCELLED) == TransferState.CANCELLED) work.cancel()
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
            currentShare.value = 0.0
        }
        return null
    }

    private suspend fun upload(account: Account, job: TransferJob) {
        val isCopy = job.localPath.isEmpty()
        // Re-sending a known file under its existing identity repairs it if its content went missing.
        val known = index.findVersion(account.id, job.version.id)
        val isRevision = known == null && job.version.parents.isNotEmpty()
        val existing = known ?: if (isCopy || isRevision) null else findStored(account, job)
        val version = existing ?: if (isRevision) rebase(account, job.version) else job.version

        val previousAttempt = job.startedAt?.let { findPublished(account, version.id, since = it) }
        if (previousAttempt != null) {
            val remote = previousAttempt.toRemoteObject()
            val outcome = if (remote != null) TransferOutcome.UPLOADED else TransferOutcome.REFERENCED
            // What was published, which an earlier attempt may have based on other versions than this one would.
            finish(job, outcome, (previousAttempt.manifest as ObjectManifest).version, remote)
            return
        }

        val current = if (isRevision) index.versions(account.id, version.fileId).heads().singleOrNull() else null
        if (current?.hash == version.hash && hasUsableObject(account, version)) {
            finish(job, TransferOutcome.ALREADY_STORED, current, null)
            return
        }

        if (hasUsableObject(account, version)) {
            if (existing != null) {
                finish(job, TransferOutcome.ALREADY_STORED, existing, null)
            } else {
                provider.publish(account.containerRef, ObjectManifest(ManifestKind.REFERENCE, version))
                finish(job, TransferOutcome.REFERENCED, version, null)
            }
            return
        }

        if (isCopy) throw StorageException.NotFound("The content of this file is no longer stored")
        val staged = job.localPath.toPath()
        if (!withContext(io) { fileSystem.exists(staged) }) {
            throw StorageException.Rejected("The staged copy was removed; add the file again")
        }
        val ref = provider.upload(
            containerRef = account.containerRef,
            file = staged,
            manifest = ObjectManifest(ManifestKind.OBJECT, version),
            preview = previews.pathFor(version.hash).takeIf { withContext(io) { fileSystem.exists(it) } },
            onProgress = progressRecorder(job),
        )
        finish(job, TransferOutcome.UPLOADED, version, RemoteObject(ref, version.hash, version.sizeBytes))
    }

    private suspend fun findStored(account: Account, job: TransferJob): FileVersion? {
        val (name, hash) = job.version.name to job.version.hash
        return job.backup?.let { index.findBackedUpPhoto(account.id, it, name, hash) }
            ?: index.findVersion(account.id, job.folderId, name, hash)
    }

    /**
     * Versions queued on this device follow one another, though the first was not stored yet when the next was
     * queued. Versions from other devices that arrived in the meantime are not among the parents: this one was made
     * without knowing them, and the user has to choose.
     */
    private suspend fun rebase(account: Account, version: FileVersion): FileVersion {
        val known = index.versions(account.id, version.fileId)
        val heads = known.heads()
        val parents = heads.filter { it.id in version.parents || it.deviceId == version.deviceId }
            .take(MAX_PARENTS).map { it.id }.ifEmpty { version.parents }
        // Clocks differ, and the newest version is the current one.
        val latestParent = known.filter { it.id in parents }.maxOfOrNull { it.createdAt } ?: version.createdAt
        return version.copy(parents = parents, createdAt = maxOf(version.createdAt, latestParent + 1.milliseconds))
    }

    /**
     * Looks for the result of an attempt that was cut off after reaching the provider but before being recorded here.
     */
    private suspend fun findPublished(account: Account, id: VersionId, since: Instant): RemoteEntry? =
        provider.enumerate(account.containerRef)
            .takeWhile { it.uploadedAt >= since - CLOCK_SKEW }
            .firstOrNull { (it.manifest as? ObjectManifest)?.version?.id == id }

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
        withContext(io) { requireSpace(job.version.sizeBytes) }
        val cached = provider.download(ref, progressRecorder(job))
        val target = job.localPath.toPath()
        val intact = withContext(io) {
            fileSystem.createDirectories(target.parent!!)
            val hash = HashingSource.sha256(fileSystem.source(cached)).use { source ->
                source.buffer().readAll(blackholeSink())
                source.hash.hex()
            }
            // Moved, not copied: a large file would need twice its size otherwise.
            (hash == job.version.hash.hex).also { if (it) fileSystem.atomicMove(cached, target) }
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
    private fun progressRecorder(job: TransferJob): suspend (Long) -> Unit {
        var last = Instant.DISTANT_PAST
        return { bytes ->
            val now = clock.now()
            if (now - last >= PROGRESS_INTERVAL) {
                last = now
                transfers.setProgress(job.id, bytes)
                currentShare.value = (bytes.toDouble() / job.version.sizeBytes).coerceIn(0.0, 1.0)
            }
        }
    }

    private suspend fun localDevice(): DeviceId = index.localDevice(deviceName, clock.now())

    private suspend fun discardLocalFiles(job: TransferJob) = withContext(io) {
        if (job.localPath.isNotEmpty()) deleteQuietly(job.localPath.toPath().parent!!)
    }

    /** Staging directories without a job come from a process killed while copying. */
    private suspend fun removeOrphanedStaging() = stagingLock.withLock {
        val inUse = transfers.unfinishedLocalPaths().filter { it.isNotEmpty() }.map { it.toPath().parent }.toSet()
        withContext(io) {
            fileSystem.listOrNull(stagingDir).orEmpty().filter { it !in inUse }.forEach { deleteQuietly(it) }
        }
    }

    private fun requireAllowedSize(bytes: Long) {
        if (bytes > provider.maxObjectBytes) throw StorageException.Rejected("File is larger than the storage provider allows")
    }

    private fun requireSpace(bytes: Long) {
        if (freeBytes() - SPACE_TO_LEAVE < bytes) throw LowSpaceException()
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
        localPath: String,
        now: Instant,
        folderId: FolderId? = null,
    ) = TransferJob(
        id = JobId(id),
        accountId = accountId,
        direction = direction,
        state = TransferState.QUEUED,
        version = version,
        localPath = localPath,
        bytesDone = 0,
        attempts = 0,
        startedAt = null,
        createdAt = now,
        outcome = null,
        lastError = null,
        folderId = folderId,
    )

    private companion object {
        const val MAX_ATTEMPTS = 5
        const val MAX_NAME_BYTES = 200
        const val MAX_PARENTS = 4

        /** Android and the local index need some to go on working. */
        const val SPACE_TO_LEAVE = 100L shl 20
        val FIRST_BACKOFF = 2.seconds
        val MAX_INLINE_WAIT = 1.minutes
        val CLOCK_SKEW = 1.days
        val PURGE_RETRY = 15.minutes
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
