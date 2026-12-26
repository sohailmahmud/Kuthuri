package app.kuthuri.domain

import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow

/**
 * One setting of one file, folder or device, such as a file's name. For each setting the change with the highest
 * [stamp] wins, then the highest [deviceId], so devices agree whatever order changes arrive in.
 */
data class Change(
    val entityId: String,
    val property: String,
    val value: String,
    /** Milliseconds since the epoch, moved forward if needed to be later than every change its author had seen. */
    val stamp: Long,
    val deviceId: DeviceId,
)

/** Changes to publish together. Numbers are consecutive for each device and start at 1. */
data class JournalEntry(val sequence: Long, val changes: List<Change>)

/** How far this device has read another device's entries. */
data class DevicePosition(
    val sequence: Long,
    /** True if an entry up to [sequence] could not be read, so a snapshot that covers it is still wanted. */
    val hasGap: Boolean = false,
    val lastSeenAt: Instant? = null,
)

/** A snapshot in the remote store. [record] is what the entry says, for the storage format to read. */
data class StoredSnapshot(val ref: RemoteRef, val record: String, val storedAt: Instant)

data class SyncCursor(
    /** The newest remote entry already read. Null if the whole remote store has to be read. */
    val last: RemoteRef? = null,
    val devices: Map<DeviceId, DevicePosition> = emptyMap(),
    val entriesSinceSnapshot: Int = 0,
)

data class SyncDevice(val id: DeviceId, val name: String, val isThisDevice: Boolean, val lastSeenAt: Instant?)

data class SyncOverview(
    val lastSyncedAt: Instant?,
    val pendingChanges: Int,
    val conflicts: Int,
    val devices: List<SyncDevice>,
)

/** The user's organisation of their files as a set of [Change]s, and how much of it has been exchanged. */
interface SyncJournal {
    fun observeOverview(accountId: AccountId): Flow<SyncOverview>

    /** Emits the newest unpublished change's stamp whenever there is a new one, and null when all are published. */
    fun observePending(accountId: AccountId): Flow<Long?>

    /** Makes this device known to the others under [name]. */
    suspend fun registerDevice(accountId: AccountId, name: String, now: Instant)

    suspend fun cursor(accountId: AccountId): SyncCursor

    suspend fun saveCursor(accountId: AccountId, cursor: SyncCursor, now: Instant)

    /** Applies other devices' changes. Safe to repeat, and in any order. */
    suspend fun merge(accountId: AccountId, changes: List<Change>)

    /**
     * The next entry to publish, or null. Returns an entry with the same number until [confirmPublished] is called,
     * so that being cut off while publishing leaves no hole in the numbering.
     */
    suspend fun nextEntry(accountId: AccountId, maxChanges: Int): JournalEntry?

    suspend fun confirmPublished(accountId: AccountId, sequence: Long)

    /** Everything known, for a device that starts from nothing. */
    suspend fun snapshot(accountId: AccountId): List<Change>

    /** Which entries [snapshot] includes. Devices with gaps are left out. */
    suspend fun checkpoint(accountId: AccountId): Map<DeviceId, Long>

    /** Notes that [snapshots] are in the remote store. */
    suspend fun rememberSnapshots(accountId: AccountId, snapshots: List<StoredSnapshot>)

    /** Newest first. */
    suspend fun knownSnapshots(accountId: AccountId): List<StoredSnapshot>

    suspend fun forgetSnapshot(accountId: AccountId, ref: RemoteRef)
}
