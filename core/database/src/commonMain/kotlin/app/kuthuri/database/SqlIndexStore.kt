package app.kuthuri.database

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.kuthuri.domain.Account
import app.kuthuri.domain.AccountId
import app.kuthuri.domain.BackupItemId
import app.kuthuri.domain.BackupStore
import app.kuthuri.domain.ContentHash
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileIndex
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.FolderId
import app.kuthuri.domain.JobId
import app.kuthuri.domain.ProfileId
import app.kuthuri.domain.RemoteObject
import app.kuthuri.domain.RemoteObjectStatus
import app.kuthuri.domain.RemoteRef
import app.kuthuri.domain.SourceId
import app.kuthuri.domain.TransferDirection
import app.kuthuri.domain.TransferJob
import app.kuthuri.domain.TransferOutcome
import app.kuthuri.domain.TransferState
import app.kuthuri.domain.TransferStore
import app.kuthuri.domain.VersionId
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** SQLite-backed index and transfer queue. They share one class so finishing a job and indexing it are atomic. */
class SqlIndexStore(
    private val db: KuthuriDatabase,
    private val dispatcher: CoroutineDispatcher,
) : FileIndex, TransferStore {
    private val index = db.indexQueries
    private val state = SyncedState(db)
    private val writer = FileWriter(db, state)
    private val jobs = db.transfersQueries
    private val backup = db.backupQueries

    private suspend fun <T> write(block: () -> T): T =
        withContext(dispatcher) { db.transactionWithResult { block() } }

    private suspend fun <T> read(block: () -> T): T = withContext(dispatcher) { block() }

    // FileIndex

    override suspend fun localDevice(name: String, now: Instant): DeviceId = write { state.localDevice(name, now) }

    override suspend fun findAccount(provider: String, accountKey: String): Account? =
        read { account(provider, accountKey) }

    override suspend fun saveAccount(
        provider: String,
        accountKey: String,
        containerRef: String,
        now: Instant,
    ): Account = write {
        val existing = account(provider, accountKey)
        if (existing == null) {
            val id = Uuid.random().toString()
            index.insertAccount(id, provider, accountKey, containerRef, now.toEpochMilliseconds())
        } else if (existing.containerRef != containerRef) {
            index.updateContainer(containerRef, existing.id.value)
            // The journal stayed in the old container, so all of it has to be published again.
            db.syncQueries.unpublishAll(existing.id.value)
            db.syncQueries.deletePositions(existing.id.value)
            db.syncQueries.deleteSnapshots(existing.id.value)
        }
        checkNotNull(account(provider, accountKey))
    }

    private fun account(provider: String, accountKey: String): Account? =
        index.selectAccount(provider, accountKey).executeAsOneOrNull()?.let {
            Account(AccountId(it.id), it.container_ref, it.last_full_scan_at?.let(Instant::fromEpochMilliseconds))
        }

    override suspend fun setLastFullScan(accountId: AccountId, at: Instant) {
        write { index.setLastFullScan(at.toEpochMilliseconds(), accountId.value) }
    }

    override suspend fun findVersion(accountId: AccountId, id: VersionId): FileVersion? =
        read { index.selectVersion(accountId.value, id.value).executeAsOneOrNull()?.toDomain() }

    override suspend fun findVersion(
        accountId: AccountId,
        folderId: FolderId?,
        name: String,
        hash: ContentHash,
    ): FileVersion? = read {
        index.selectVersionByContent(accountId.value, hash.hex, name, folderId?.value).executeAsOneOrNull()?.toDomain()
    }

    override suspend fun findBackedUpPhoto(
        accountId: AccountId,
        item: BackupItemId,
        name: String,
        hash: ContentHash,
    ): FileVersion? = read {
        if (!backup.isPhotoSource(item.source.value).executeAsOne()) return@read null
        index.selectVersionAnywhere(accountId.value, hash.hex, name).executeAsOneOrNull()?.toDomain()
    }

    override suspend fun versions(accountId: AccountId, fileId: FileId): List<FileVersion> =
        read { writer.versions(accountId, fileId) }

    override suspend fun findAvailableObjects(
        accountId: AccountId,
        hash: ContentHash,
        sizeBytes: Long,
    ): List<RemoteRef> =
        read { index.selectAvailableObjects(accountId.value, hash.hex, sizeBytes).executeAsList().map(::RemoteRef) }

    override suspend fun setObjectStatus(accountId: AccountId, ref: RemoteRef, status: RemoteObjectStatus) {
        write { index.setObjectStatus(status.name, accountId.value, ref.value) }
    }

    override suspend fun record(
        accountId: AccountId,
        versions: List<FileVersion>,
        objects: List<RemoteObject>,
        deleted: Map<FileId, Set<VersionId>?>,
        now: Instant,
    ) {
        write {
            versions.forEach { writer.insert(accountId, it) }
            deleted.forEach { (file, versions) -> writer.deleteVersions(accountId, file, versions) }
            objects.forEach { insert(accountId, it, now) }
        }
    }

    override suspend fun markUnseenAsMissing(
        accountId: AccountId,
        seen: Set<RemoteRef>,
        recordedBefore: Instant,
    ): Int = write {
        val gone = index.selectAvailableRecordedBefore(accountId.value, recordedBefore.toEpochMilliseconds())
            .executeAsList()
            .filter { RemoteRef(it) !in seen }
        gone.forEach { index.setObjectStatus(RemoteObjectStatus.MISSING.name, accountId.value, it) }
        gone.size
    }

    override suspend fun filesToPurge(accountId: AccountId): List<FileId> =
        read { index.selectFilesToPurge(accountId.value).executeAsList().map(::FileId) }

    override suspend fun objectsOnlyUsedBy(accountId: AccountId, fileId: FileId): List<RemoteObject> = read {
        index.selectObjectsOnlyUsedBy(accountId.value, fileId.value).executeAsList()
            .map { RemoteObject(RemoteRef(it.ref), ContentHash(it.sha256), it.size_bytes) }
    }

    override suspend fun forgetObject(accountId: AccountId, ref: RemoteRef) {
        write { index.deleteObject(accountId.value, ref.value) }
    }

    override suspend fun forgetFile(accountId: AccountId, fileId: FileId) {
        write { writer.forget(accountId, fileId) }
    }

    private fun insert(accountId: AccountId, o: RemoteObject, now: Instant) {
        index.insertObject(accountId.value, o.ref.value, o.hash.hex, o.sizeBytes, now.toEpochMilliseconds())
        index.reviveObject(accountId.value, o.ref.value)
    }

    // TransferStore

    override fun observeJobs(accountId: AccountId): Flow<List<TransferJob>> =
        jobs.selectJobs(accountId.value).asFlow().mapToList(dispatcher).map { rows -> rows.map { it.toDomain() } }

    override suspend fun add(job: TransferJob) {
        write { jobs.insertJob(job.toRow()) }
    }

    override suspend fun find(id: JobId): TransferJob? =
        read { jobs.selectJob(id.value).executeAsOneOrNull()?.toDomain() }

    override suspend fun claimNext(accountId: AccountId, backup: ProfileId?, now: Instant): TransferJob? = write {
        jobs.selectNextQueued(accountId.value, backup?.value.orEmpty()).executeAsOneOrNull()?.toDomain()?.also {
            jobs.markRunning(now.toEpochMilliseconds(), it.id.value)
        }
    }

    override suspend fun requeueInterrupted() {
        write { jobs.requeueInterrupted() }
    }

    override suspend fun requeue(id: JobId, attempts: Int, error: String?) {
        write { jobs.requeueJob(attempts.toLong(), error, id.value) }
    }

    override suspend fun setProgress(id: JobId, bytesDone: Long) {
        write { jobs.setProgress(bytesDone, id.value) }
    }

    override suspend fun fail(id: JobId, error: String) {
        write {
            val job = jobs.selectJob(id.value).executeAsOneOrNull()
            if (job?.backup_source != null) {
                backup.setItemFailed(0, error, job.backup_source, job.backup_key!!)
                jobs.deleteJob(id.value)
            } else {
                jobs.failJob(error, id.value)
            }
        }
    }

    override suspend fun cancel(id: JobId): Boolean = write {
        val job = jobs.selectJob(id.value).executeAsOneOrNull()?.toDomain()
        val cancellable = job != null && job.state != TransferState.COMPLETED && job.state != TransferState.CANCELLED
        if (cancellable) {
            jobs.cancelJob(id.value)
            // Otherwise the next run would start it all over again.
            job.backup?.let {
                backup.setItemFailed(BackupStore.MAX_ATTEMPTS.toLong(), "Cancelled", it.source.value, it.key)
            }
        }
        cancellable
    }

    override suspend fun retry(id: JobId) {
        write { jobs.retryJob(id.value) }
    }

    override suspend fun complete(
        id: JobId,
        outcome: TransferOutcome,
        version: FileVersion?,
        remoteObject: RemoteObject?,
        now: Instant,
    ) {
        write {
            val job = jobs.selectJob(id.value).executeAsOne().toDomain()
            val accountId = job.accountId
            version?.let { writer.insertLocal(accountId, it, job.folderId, now) }
            remoteObject?.let { insert(accountId, it, now) }
            countTransfer(job, outcome, now)
            val item = job.backup
            if (item == null) {
                jobs.completeJob(outcome.name, id.value)
            } else {
                backup.setItemDone(version?.fileId?.value, version?.id?.value, now.toEpochMilliseconds(), item.source.value, item.key)
                jobs.deleteJob(id.value)
            }
        }
    }

    private fun countTransfer(job: TransferJob, outcome: TransferOutcome, now: Instant) {
        val (up, down) = when (outcome) {
            TransferOutcome.UPLOADED -> 1L to 0L
            TransferOutcome.RESTORED -> 0L to 1L
            TransferOutcome.REFERENCED, TransferOutcome.ALREADY_STORED -> return
        }
        val day = now.toEpochMilliseconds() / 86_400_000
        val bytes = job.version.sizeBytes
        db.statisticsQueries.insertDay(job.accountId.value, day)
        db.statisticsQueries.addToDay(up, up * bytes, down, down * bytes, job.accountId.value, day)
    }

    override suspend fun unfinishedLocalPaths(): Set<String> =
        read { jobs.selectUnfinishedPaths().executeAsList().toSet() }

    override suspend fun clearFinished(accountId: AccountId) {
        write { jobs.deleteFinished(accountId.value) }
    }

    override suspend fun clearFinished(id: JobId) {
        write { jobs.deleteFinishedJob(id.value) }
    }
}

private fun Transfer_jobs.toDomain() = TransferJob(
    id = JobId(id),
    accountId = AccountId(account_id),
    direction = TransferDirection.valueOf(direction),
    state = TransferState.valueOf(state),
    version = fileVersion(
        version_id, file_id, name, mime_type, sha256, size_bytes, modified_at, version_created_at, device_id,
        taken_at, width, height, duration_ms, parents, sealed_,
    ),
    localPath = local_path,
    bytesDone = bytes_done,
    attempts = attempts.toInt(),
    startedAt = started_at?.let(Instant::fromEpochMilliseconds),
    createdAt = Instant.fromEpochMilliseconds(created_at),
    outcome = outcome?.let(TransferOutcome::valueOf),
    lastError = last_error,
    folderId = folder_id?.let(::FolderId),
    backup = backup_source?.let { BackupItemId(SourceId(it), backup_key!!) },
)

private fun TransferJob.toRow() = Transfer_jobs(
    id = id.value,
    account_id = accountId.value,
    direction = direction.name,
    state = state.name,
    version_id = version.id.value,
    file_id = version.fileId.value,
    name = version.name,
    mime_type = version.mimeType,
    sha256 = version.hash.hex,
    size_bytes = version.sizeBytes,
    modified_at = version.modifiedAt?.toEpochMilliseconds(),
    version_created_at = version.createdAt.toEpochMilliseconds(),
    device_id = version.deviceId.value,
    local_path = localPath,
    bytes_done = bytesDone,
    attempts = attempts.toLong(),
    started_at = startedAt?.toEpochMilliseconds(),
    created_at = createdAt.toEpochMilliseconds(),
    outcome = outcome?.name,
    last_error = lastError,
    folder_id = folderId?.value,
    taken_at = version.media?.takenAt?.toEpochMilliseconds(),
    width = version.media?.width?.toLong(),
    height = version.media?.height?.toLong(),
    duration_ms = version.media?.duration?.inWholeMilliseconds,
    parents = version.parents.joinToString(",") { it.value },
    backup_source = backup?.source?.value,
    backup_key = backup?.key,
    sealed_ = version.sealed,
)
