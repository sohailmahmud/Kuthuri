package app.kuthuri.database

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.kuthuri.domain.AccountId
import app.kuthuri.domain.BackupFilter
import app.kuthuri.domain.BackupItem
import app.kuthuri.domain.BackupItemId
import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.BackupRun
import app.kuthuri.domain.BackupSource
import app.kuthuri.domain.BackupStatus
import app.kuthuri.domain.BackupStore
import app.kuthuri.domain.FailedItem
import app.kuthuri.domain.FileCategory
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FolderId
import app.kuthuri.domain.ProfileId
import app.kuthuri.domain.RunId
import app.kuthuri.domain.SourceId
import app.kuthuri.domain.SourceKind
import app.kuthuri.domain.VersionId
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class SqlBackupStore(private val db: KuthuriDatabase, private val dispatcher: CoroutineDispatcher) : BackupStore {
    private val backup = db.backupQueries

    private suspend fun <T> write(block: () -> T): T =
        withContext(dispatcher) { db.transactionWithResult { block() } }

    override fun observeStatus(accountId: AccountId): Flow<List<BackupStatus>> = combine(
        backup.selectProfiles(accountId.value).asFlow().mapToList(dispatcher)
            .map { rows -> withContext(dispatcher) { rows.map { it.toDomain() } } },
        backup.selectLastRuns(accountId.value).asFlow().mapToList(dispatcher),
        backup.countItems().asFlow().mapToList(dispatcher),
    ) { profiles, runs, counts ->
        val lastRuns = runs.groupBy { it.profile_id }.mapValues { it.value.first().toDomain() }
        profiles.map { profile ->
            fun count(state: BackupItem.State) =
                counts.find { it.profile_id == profile.id.value && it.state == state.name }?.amount?.toInt() ?: 0
            BackupStatus(profile, lastRuns[profile.id.value], count(BackupItem.State.DONE), count(BackupItem.State.FAILED))
        }
    }.distinctUntilChanged()

    override fun observeRuns(profileId: ProfileId): Flow<List<BackupRun>> =
        backup.selectRuns(profileId.value).asFlow().mapToList(dispatcher).map { rows -> rows.map { it.toDomain() } }

    override fun observeFailed(profileId: ProfileId): Flow<List<FailedItem>> =
        backup.selectFailed(profileId.value).asFlow().mapToList(dispatcher).map { rows ->
            rows.map { FailedItem(BackupItemId(SourceId(it.source_id), it.item_key), it.name, it.error.orEmpty()) }
        }

    override suspend fun profiles(accountId: AccountId): List<BackupProfile> =
        write { backup.selectProfiles(accountId.value).executeAsList().map { it.toDomain() } }

    override suspend fun save(accountId: AccountId, profile: BackupProfile, now: Instant) = write {
        val row = Backup_profiles(
            id = profile.id.value,
            account_id = accountId.value,
            name = profile.name,
            categories = profile.filter.categories.joinToString(",") { it.name },
            include_patterns = profile.filter.include.joinToString("\n"),
            exclude_patterns = profile.filter.exclude.joinToString("\n"),
            unmetered_only = if (profile.unmeteredOnly) 1 else 0,
            charging_only = if (profile.chargingOnly) 1 else 0,
            interval_hours = profile.interval.inWholeHours,
            enabled = if (profile.isEnabled) 1 else 0,
            created_at = now.toEpochMilliseconds(),
        )
        backup.insertProfile(row)
        backup.updateProfile(
            row.name, row.categories, row.include_patterns, row.exclude_patterns, row.unmetered_only, row.charging_only,
            row.interval_hours, row.enabled, row.id,
        )
        val kept = profile.sources.map { it.id.value }.toSet()
        for (source in backup.selectSources(profile.id.value).executeAsList()) {
            if (source.id !in kept || !profile.isEnabled) backup.withdrawJobs(source.id)
            if (source.id !in kept) backup.deleteSource(source.id)
        }
        for (source in profile.sources) {
            backup.insertSource(
                Backup_sources(source.id.value, profile.id.value, source.kind.name, source.locator, source.name),
            )
        }
    }

    override suspend fun delete(profileId: ProfileId) = write {
        backup.selectSources(profileId.value).executeAsList().forEach { backup.withdrawJobs(it.id) }
        backup.deleteProfile(profileId.value)
        Unit
    }

    override suspend fun items(sourceId: SourceId): Map<String, BackupItem> = withContext(dispatcher) {
        backup.selectItems(sourceId.value).executeAsList().associate {
            it.item_key to BackupItem(
                sizeBytes = it.size_bytes,
                modifiedAt = it.modified_at?.let(Instant::fromEpochMilliseconds),
                state = BackupItem.State.valueOf(it.state),
                fileId = it.file_id?.let(::FileId),
                versionId = it.version_id?.let(::VersionId),
                attempts = it.attempts.toInt(),
                isLost = it.is_lost,
            )
        }
    }

    override suspend fun state(id: BackupItemId): BackupItem.State? = withContext(dispatcher) {
        backup.selectItemState(id.source.value, id.key).executeAsOneOrNull()?.let(BackupItem.State::valueOf)
    }

    override suspend fun forgetFailed(sourceId: SourceId, keys: Collection<String>) =
        write { keys.forEach { backup.deleteFailed(sourceId.value, it) } }

    override suspend fun markPending(
        id: BackupItemId,
        name: String,
        sizeBytes: Long,
        modifiedAt: Instant?,
        now: Instant,
    ): Boolean = write {
        val modified = modifiedAt?.toEpochMilliseconds()
        backup.insertItem(id.source.value, id.key, name, sizeBytes, modified, now.toEpochMilliseconds())
        backup.setItemPending(sizeBytes, modified, now.toEpochMilliseconds(), id.source.value, id.key).value > 0
    }

    override suspend fun markFailed(id: BackupItemId, error: String, isPermanent: Boolean, now: Instant) = write {
        backup.setItemFailed(if (isPermanent) BackupStore.MAX_ATTEMPTS.toLong() else 0, error, id.source.value, id.key)
        Unit
    }

    override suspend fun retryFailed(profileId: ProfileId) {
        write { backup.retryItems(profileId.value) }
    }

    override suspend fun folder(sourceId: SourceId, path: String): FolderId? = withContext(dispatcher) {
        backup.selectFolder(sourceId.value, path).executeAsOneOrNull()?.let(::FolderId)
    }

    override suspend fun setFolder(sourceId: SourceId, path: String, folderId: FolderId) {
        write { backup.putFolder(sourceId.value, path, folderId.value) }
    }

    override suspend fun startRun(profileId: ProfileId, now: Instant): BackupRun = write {
        backup.closeInterruptedRuns(profileId.value)
        val run = BackupRun(RunId(Uuid.random().toString()), now, null, BackupRun.Outcome.RUNNING)
        backup.insertRun(run.id.value, profileId.value, now.toEpochMilliseconds())
        backup.deleteOldRuns(profileId.value)
        run
    }

    override suspend fun updateRun(run: BackupRun) {
        write {
            backup.updateRun(
                run.finishedAt?.toEpochMilliseconds(), run.outcome.name, run.total.toLong(), run.done.toLong(),
                run.failed.toLong(), run.bytes, run.message, run.id.value,
            )
        }
    }

    private fun Backup_profiles.toDomain() = BackupProfile(
        id = ProfileId(id),
        name = name,
        sources = backup.selectSources(id).executeAsList()
            .map { BackupSource(SourceId(it.id), SourceKind.valueOf(it.kind), it.locator, it.name) },
        filter = BackupFilter(
            categories.split(',').filter { it.isNotEmpty() }.map(FileCategory::valueOf).toSet(),
            include_patterns.split('\n').filter { it.isNotEmpty() },
            exclude_patterns.split('\n').filter { it.isNotEmpty() },
        ),
        unmeteredOnly = unmetered_only == 1L,
        chargingOnly = charging_only == 1L,
        interval = interval_hours.hours,
        isEnabled = enabled == 1L,
    )

    private fun Backup_runs.toDomain() = BackupRun(
        RunId(id), Instant.fromEpochMilliseconds(started_at), finished_at?.let(Instant::fromEpochMilliseconds),
        BackupRun.Outcome.valueOf(outcome), total.toInt(), done.toInt(), failed.toInt(), bytes, message,
    )
}
