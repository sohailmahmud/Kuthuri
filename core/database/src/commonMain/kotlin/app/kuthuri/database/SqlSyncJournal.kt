package app.kuthuri.database

import app.cash.sqldelight.Query
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOne
import app.kuthuri.domain.AccountId
import app.kuthuri.domain.Change
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.DevicePosition
import app.kuthuri.domain.JournalEntry
import app.kuthuri.domain.RemoteRef
import app.kuthuri.domain.StoredSnapshot
import app.kuthuri.domain.SyncCursor
import app.kuthuri.domain.SyncDevice
import app.kuthuri.domain.SyncJournal
import app.kuthuri.domain.SyncOverview
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class SqlSyncJournal(private val db: KuthuriDatabase, private val dispatcher: CoroutineDispatcher) : SyncJournal {
    private val sync = db.syncQueries
    private val index = db.indexQueries
    private val state = SyncedState(db)

    private suspend fun <T> write(block: () -> T): T =
        withContext(dispatcher) { db.transactionWithResult { block() } }

    override fun observeOverview(accountId: AccountId): Flow<SyncOverview> {
        val account = accountId.value
        fun Query<Long>.count() = asFlow().mapToOne(dispatcher).map { it.toInt() }
        val devices = combine(
            sync.selectDeviceNames(account).asFlow().mapToList(dispatcher),
            sync.selectPositions(account).asFlow().mapToList(dispatcher),
        ) { names, positions ->
            val local = withContext(dispatcher) { index.selectLocalDevice().executeAsOneOrNull() }
            val seen = positions.associate { it.device_id to it.last_seen_at }
            names.map { (id, name) ->
                SyncDevice(DeviceId(id), name, id == local, seen[id]?.let(Instant::fromEpochMilliseconds))
            }.sortedByDescending { it.isThisDevice }
        }
        return combine(
            sync.selectBookkeeping(account).asFlow().mapToOne(dispatcher).map { it.last_synced_at },
            sync.countUnpublished(account).count(),
            index.countConflicts(account).count(),
            devices,
        ) { at, pending, conflicts, list ->
            SyncOverview(at?.let(Instant::fromEpochMilliseconds), pending, conflicts, list)
        }.distinctUntilChanged()
    }

    override fun observePending(accountId: AccountId): Flow<Long?> =
        sync.newestUnpublished(accountId.value).asFlow().mapToOne(dispatcher).map { it.max }.distinctUntilChanged()

    override suspend fun registerDevice(accountId: AccountId, name: String, now: Instant) = write {
        state.set(accountId, state.localDevice(name, now).value, Property.DEVICE_NAME, name, now)
    }

    override suspend fun cursor(accountId: AccountId): SyncCursor = write {
        val row = sync.selectBookkeeping(accountId.value).executeAsOne()
        SyncCursor(
            last = row.sync_cursor?.let(::RemoteRef),
            devices = sync.selectPositions(accountId.value).executeAsList().associate {
                DeviceId(it.device_id) to
                    DevicePosition(it.seq, it.has_gap == 1L, it.last_seen_at?.let(Instant::fromEpochMilliseconds))
            },
            entriesSinceSnapshot = row.entries_since_snapshot.toInt(),
        )
    }

    override suspend fun saveCursor(accountId: AccountId, cursor: SyncCursor, now: Instant) = write {
        sync.setCursor(
            cursor.last?.value, cursor.entriesSinceSnapshot.toLong(), now.toEpochMilliseconds(), accountId.value,
        )
        for ((device, position) in cursor.devices) {
            sync.putPosition(
                Sync_devices(
                    accountId.value, device.value, position.sequence, if (position.hasGap) 1 else 0,
                    position.lastSeenAt?.toEpochMilliseconds(),
                ),
            )
        }
    }

    override suspend fun merge(accountId: AccountId, changes: List<Change>) {
        // Batches keep the database available to the screens while a large snapshot is applied.
        changes.chunked(MERGE_BATCH).forEach { batch -> write { state.merge(accountId, batch) } }
    }

    override suspend fun nextEntry(accountId: AccountId, maxChanges: Int): JournalEntry? = write {
        val row = sync.selectBookkeeping(accountId.value).executeAsOne()
        if (row.assigned_seq > row.published_seq) {
            // Changes replaced since then are missing from the entry, but their replacements follow in later ones.
            val changes = sync.selectEntry(accountId.value, row.assigned_seq).executeAsList()
            return@write JournalEntry(row.assigned_seq, changes.map { it.toDomain() })
        }
        val changes = sync.selectUnpublished(accountId.value, maxChanges.toLong()).executeAsList()
        if (changes.isEmpty()) return@write null
        val sequence = row.assigned_seq + 1
        sync.setAssigned(sequence, accountId.value)
        changes.forEach { sync.assignToEntry(sequence, accountId.value, it.entity_id, it.property_) }
        JournalEntry(sequence, changes.map { it.toDomain() })
    }

    override suspend fun confirmPublished(accountId: AccountId, sequence: Long) {
        write { sync.setPublished(sequence, accountId.value) }
    }

    override suspend fun snapshot(accountId: AccountId): List<Change> = withContext(dispatcher) {
        sync.selectSnapshot(accountId.value).executeAsList().map { it.toDomain() }
    }

    override suspend fun checkpoint(accountId: AccountId): Map<DeviceId, Long> = write {
        val local = index.selectLocalDevice().executeAsOneOrNull()
        val others = sync.selectPositions(accountId.value).executeAsList()
            .filter { it.has_gap == 0L && it.device_id != local }
            .associate { DeviceId(it.device_id) to it.seq }
        val own = sync.selectBookkeeping(accountId.value).executeAsOne().published_seq
        if (local == null || own == 0L) others else others + (DeviceId(local) to own)
    }

    override suspend fun rememberSnapshots(accountId: AccountId, snapshots: List<StoredSnapshot>) = write {
        for (it in snapshots) {
            sync.insertSnapshot(Sync_snapshots(accountId.value, it.ref.value, it.record, it.storedAt.toEpochMilliseconds()))
        }
    }

    override suspend fun knownSnapshots(accountId: AccountId): List<StoredSnapshot> = withContext(dispatcher) {
        sync.selectSnapshots(accountId.value).executeAsList()
            .map { StoredSnapshot(RemoteRef(it.ref), it.record, Instant.fromEpochMilliseconds(it.stored_at)) }
    }

    override suspend fun forgetSnapshot(accountId: AccountId, ref: RemoteRef) {
        write { sync.deleteSnapshot(accountId.value, ref.value) }
    }

    private fun Sync_state.toDomain() = Change(entity_id, property_, value_, stamp, DeviceId(device_id))

    private companion object {
        const val MERGE_BATCH = 1_000
    }
}
