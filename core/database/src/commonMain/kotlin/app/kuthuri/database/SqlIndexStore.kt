package app.kuthuri.database

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.kuthuri.domain.Account
import app.kuthuri.domain.AccountId
import app.kuthuri.domain.ContentHash
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileIndex
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.JobId
import app.kuthuri.domain.RemoteObject
import app.kuthuri.domain.RemoteObjectStatus
import app.kuthuri.domain.RemoteRef
import app.kuthuri.domain.StoredFile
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
    private val jobs = db.transfersQueries

    private suspend fun <T> write(block: () -> T): T =
        withContext(dispatcher) { db.transactionWithResult { block() } }

    private suspend fun <T> read(block: () -> T): T = withContext(dispatcher) { block() }

    // FileIndex

    override fun observeFiles(accountId: AccountId): Flow<List<StoredFile>> =
        index.selectFiles(accountId.value) { id, _, fileId, name, mime, sha, size, modified, created, device, available ->
            StoredFile(version(id, fileId, name, mime, sha, size, modified, created, device), available)
        }.asFlow().mapToList(dispatcher)

    override suspend fun localDevice(name: String, now: Instant): DeviceId = write {
        val existing = index.selectLocalDevice().executeAsOneOrNull()
        DeviceId(
            existing ?: Uuid.random().toString().also {
                index.insertDevice(it, name, 1, now.toEpochMilliseconds())
            },
        )
    }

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
        } else {
            index.updateContainer(containerRef, existing.id.value)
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

    override suspend fun findVersion(accountId: AccountId, name: String, hash: ContentHash): FileVersion? =
        read { index.selectVersionByContent(accountId.value, name, hash.hex).executeAsOneOrNull()?.toDomain() }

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
        now: Instant,
    ) {
        write {
            versions.forEach { insert(accountId, it) }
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

    private fun insert(accountId: AccountId, v: FileVersion) {
        index.insertFile(v.fileId.value, accountId.value)
        index.insertVersion(
            v.id.value, accountId.value, v.fileId.value, v.name, v.mimeType, v.hash.hex, v.sizeBytes,
            v.modifiedAt?.toEpochMilliseconds(), v.createdAt.toEpochMilliseconds(), v.deviceId.value,
        )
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

    override suspend fun claimNext(accountId: AccountId, now: Instant): TransferJob? = write {
        jobs.selectNextQueued(accountId.value).executeAsOneOrNull()?.toDomain()?.also {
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
        write { jobs.failJob(error, id.value) }
    }

    override suspend fun cancel(id: JobId): Boolean = write {
        val state = jobs.selectJob(id.value).executeAsOneOrNull()?.toDomain()?.state
        val cancellable = state != null && state != TransferState.COMPLETED && state != TransferState.CANCELLED
        if (cancellable) jobs.cancelJob(id.value)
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
            val accountId = AccountId(jobs.selectJob(id.value).executeAsOne().account_id)
            version?.let { insert(accountId, it) }
            remoteObject?.let { insert(accountId, it, now) }
            jobs.completeJob(outcome.name, id.value)
        }
    }

    override suspend fun unfinishedLocalPaths(): Set<String> =
        read { jobs.selectUnfinishedPaths().executeAsList().toSet() }

    override suspend fun clearFinished(accountId: AccountId) {
        write { jobs.deleteFinished(accountId.value) }
    }
}

private fun version(
    id: String, fileId: String, name: String, mime: String, sha: String, size: Long,
    modified: Long?, created: Long, device: String,
) = FileVersion(
    VersionId(id), FileId(fileId), name, mime, ContentHash(sha), size,
    modified?.let(Instant::fromEpochMilliseconds), Instant.fromEpochMilliseconds(created), DeviceId(device),
)

private fun File_versions.toDomain() =
    version(id, file_id, name, mime_type, sha256, size_bytes, modified_at, created_at, device_id)

private fun Transfer_jobs.toDomain() = TransferJob(
    id = JobId(id),
    accountId = AccountId(account_id),
    direction = TransferDirection.valueOf(direction),
    state = TransferState.valueOf(state),
    version = version(
        version_id, file_id, name, mime_type, sha256, size_bytes, modified_at, version_created_at, device_id,
    ),
    localPath = local_path,
    bytesDone = bytes_done,
    attempts = attempts.toInt(),
    startedAt = started_at?.let(Instant::fromEpochMilliseconds),
    createdAt = Instant.fromEpochMilliseconds(created_at),
    outcome = outcome?.let(TransferOutcome::valueOf),
    lastError = last_error,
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
)
