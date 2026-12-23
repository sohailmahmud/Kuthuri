package app.kuthuri.transfers

import app.kuthuri.domain.Account
import app.kuthuri.domain.ContentHash
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.DevicePosition
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileIndex
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.RemoteObject
import app.kuthuri.domain.RemoteRef
import app.kuthuri.domain.SyncCursor
import app.kuthuri.domain.SyncJournal
import app.kuthuri.domain.VersionId
import app.kuthuri.storage.JournalPayload
import app.kuthuri.storage.JournalPayloadCodec
import app.kuthuri.storage.JournalRecord
import app.kuthuri.storage.JournalRecord.Body
import app.kuthuri.storage.ObjectManifest
import app.kuthuri.storage.RemoteEntry
import app.kuthuri.storage.StorageException
import app.kuthuri.storage.StorageProvider
import app.kuthuri.storage.Tombstone
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.ByteString
import okio.FileSystem
import okio.Path

data class SyncReport(
    /** File records read. */
    val entries: Int,
    /** Content found to have disappeared. Only a complete read can tell. */
    val newlyMissing: Int,
)

/**
 * Exchanges changes with the user's other devices through the remote store.
 *
 * Reading normally covers what was stored since the last time. The whole store is read on first use, on request, and
 * when another device's entries are found to be missing; then the newest snapshot stands in for the entries it covers.
 */
class SyncEngine(
    private val provider: StorageProvider,
    private val index: FileIndex,
    private val journal: SyncJournal,
    private val fileSystem: FileSystem,
    /** For payloads on their way out. */
    private val directory: Path,
    private val deviceName: String,
    private val clock: Clock,
    private val io: CoroutineDispatcher,
) {
    private val lock = Mutex()

    /** Reads other devices' changes and then publishes this device's. [complete] also looks for lost content. */
    suspend fun sync(account: Account, complete: Boolean = false): SyncReport = lock.withLock {
        val report = pull(account, complete)
        push(account)
        report
    }

    /** Only reads. */
    suspend fun refresh(account: Account, complete: Boolean = false): SyncReport =
        lock.withLock { pull(account, complete) }

    /** Runs [block] with everything other devices have stored taken into account, and no other reading going on. */
    suspend fun <T> withFreshIndex(account: Account, block: suspend () -> T): T = lock.withLock {
        pull(account, complete = false)
        block()
    }

    private suspend fun pull(account: Account, complete: Boolean): SyncReport {
        val cursor = journal.cursor(account.id)
        val reading = Reading(account, cursor, complete || cursor.last == null)
        reading.run()
        // Something between the entries is missing. A snapshot further back may cover it.
        if (reading.foundNewGap && !reading.complete) return pull(account, complete = true)
        return reading.finish()
    }

    private inner class Reading(val account: Account, val cursor: SyncCursor, val complete: Boolean) {
        private val startedAt = clock.now()
        private val local: suspend () -> DeviceId = { index.localDevice(deviceName, clock.now()) }
        private val seen = mutableSetOf<RemoteRef>()
        private var newest: RemoteRef? = null
        private var fileRecords = 0
        private val versions = mutableListOf<FileVersion>()
        private val objects = mutableListOf<RemoteObject>()
        private val deleted = mutableMapOf<FileId, Set<VersionId>?>()

        /** Versions listed by any tombstone so far. Those arrive before the versions, because newer entries do. */
        private val dead = mutableSetOf<VersionId>()
        private val sequences = mutableMapOf<DeviceId, MutableSet<Long>>()
        private val lastSeen = mutableMapOf<DeviceId, Instant>()
        private var checkpoint = emptyMap<DeviceId, Long>()
        private var reachedSnapshot = false
        private var newerThanSnapshot = 0
        private val wantsSnapshot = complete || cursor.devices.values.any { it.hasGap }
        private lateinit var positions: Map<DeviceId, DevicePosition>
        var foundNewGap = false
            private set

        suspend fun run() {
            val self = local()
            provider.enumerate(account.containerRef, after = cursor.last.takeUnless { complete }).collect { entry ->
                if (newest == null) newest = entry.ref
                when (val manifest = entry.manifest) {
                    is ObjectManifest -> {
                        fileRecords++
                        if (complete) seen += entry.ref
                        if (manifest.version.id !in dead) versions += manifest.version
                        entry.toRemoteObject()?.let { objects += it }
                    }
                    is Tombstone -> {
                        dead += manifest.versions
                        deleted[manifest.fileId] = deleted[manifest.fileId].orEmpty() + manifest.versions
                    }
                    is JournalRecord -> if (manifest.isSnapshot) snapshot(manifest, entry) else entry(manifest, entry, self)
                }
                if (versions.size + deleted.size >= BATCH_SIZE) flush()
            }
            flush()
            positions = positions(self)
        }

        private suspend fun flush() {
            index.record(account.id, versions.toList(), objects.toList(), deleted.toMap(), clock.now())
            versions.clear()
            objects.clear()
            deleted.clear()
        }

        private suspend fun snapshot(record: JournalRecord, entry: RemoteEntry) {
            if (reachedSnapshot) return
            if (wantsSnapshot) {
                // If this one is unreadable, an older one and the entries since then do as well.
                val payload = load(record, entry.ref) ?: return
                journal.merge(account.id, payload.changes)
                checkpoint = payload.checkpoint
            }
            reachedSnapshot = true
        }

        private suspend fun entry(record: JournalRecord, entry: RemoteEntry, self: DeviceId) {
            val device = record.deviceId
            if (!reachedSnapshot) newerThanSnapshot++
            if (device !in lastSeen) lastSeen[device] = entry.uploadedAt
            if (record.sequence <= (checkpoint[device] ?: 0)) return
            // This device's own changes are already here.
            if (device != self) journal.merge(account.id, (load(record, entry.ref) ?: return).changes)
            sequences.getOrPut(device) { mutableSetOf() } += record.sequence
        }

        private fun positions(self: DeviceId): Map<DeviceId, DevicePosition> {
            val devices = cursor.devices.keys + sequences.keys + checkpoint.keys + lastSeen.keys - self
            return devices.associateWith { device ->
                val old = cursor.devices[device] ?: DevicePosition(0)
                val covered = checkpoint[device] ?: 0
                val start = if (complete) covered else maxOf(old.sequence, covered)
                val found = sequences[device].orEmpty().filter { it > start }.sorted()
                val isUnbroken = found.lastOrNull().let { it == null || it - start == found.size.toLong() }
                if (!isUnbroken) foundNewGap = true
                val stillOpen = !complete && old.hasGap && covered < old.sequence
                DevicePosition(
                    sequence = maxOf(old.sequence, found.lastOrNull() ?: start),
                    hasGap = !isUnbroken || stillOpen,
                    lastSeenAt = lastSeen[device] ?: old.lastSeenAt,
                )
            } + listOfNotNull(lastSeen[self]?.let { self to DevicePosition(0, lastSeenAt = it) })
        }

        /** Reached only once everything was read; a partial read must be repeated and proves nothing is missing. */
        suspend fun finish(): SyncReport {
            val missing = if (complete) index.markUnseenAsMissing(account.id, seen, recordedBefore = startedAt) else 0
            val since = newerThanSnapshot + if (complete || reachedSnapshot) 0 else cursor.entriesSinceSnapshot
            journal.saveCursor(account.id, SyncCursor(newest ?: cursor.last, positions, since), clock.now())
            if (complete) index.setLastFullScan(account.id, startedAt)
            return SyncReport(fileRecords, missing)
        }
    }

    /** Returns null if the payload is gone or damaged, which leaves a gap. */
    private suspend fun load(record: JournalRecord, ref: RemoteRef): JournalPayload? = when (val body = record.body) {
        is Body.Inline -> JournalPayloadCodec.decode(body.bytes)
        is Body.Attached -> try {
            val bytes = download(ref, body.hash) ?: download(ref, body.hash)
            bytes?.let { JournalPayloadCodec.decode(it) }
        } catch (_: StorageException.NotFound) {
            null
        }
    }

    private suspend fun download(ref: RemoteRef, hash: ContentHash): ByteString? {
        val path = provider.download(ref) {}
        val bytes = withContext(io) { fileSystem.read(path) { readByteString() } }
        provider.releaseDownload(ref)
        return bytes.takeIf { it.sha256().hex() == hash.hex }
    }

    private suspend fun push(account: Account) {
        val device = index.localDevice(deviceName, clock.now())
        journal.registerDevice(account.id, deviceName, clock.now())
        while (true) {
            val entry = journal.nextEntry(account.id, MAX_CHANGES_PER_ENTRY) ?: break
            publish(account, device, entry.sequence, JournalPayload(entry.changes))
            journal.confirmPublished(account.id, entry.sequence)
        }
        val cursor = journal.cursor(account.id)
        if (cursor.entriesSinceSnapshot >= ENTRIES_PER_SNAPSHOT) {
            // Taken first: a change made meanwhile may be in the snapshot without being covered, but not the reverse.
            val checkpoint = journal.checkpoint(account.id)
            publish(account, device, sequence = 0, JournalPayload(journal.snapshot(account.id), checkpoint))
            journal.saveCursor(account.id, cursor.copy(entriesSinceSnapshot = 0), clock.now())
        }
    }

    /** One message is either stored whole or not at all, so nobody can see part of an entry. */
    private suspend fun publish(account: Account, device: DeviceId, sequence: Long, payload: JournalPayload) {
        val bytes = JournalPayloadCodec.encode(payload)
        if (bytes.size <= JournalRecord.MAX_INLINE_BYTES) {
            provider.publish(account.containerRef, JournalRecord(device, sequence, Body.Inline(bytes)))
            return
        }
        val file = directory / "changes.json.gz"
        try {
            withContext(io) {
                fileSystem.createDirectories(directory)
                fileSystem.write(file) { write(bytes) }
            }
            val body = Body.Attached(ContentHash(bytes.sha256().hex()), bytes.size.toLong())
            provider.upload(account.containerRef, file, JournalRecord(device, sequence, body), preview = null) {}
        } finally {
            withContext(NonCancellable + io) { fileSystem.delete(file) }
        }
    }

    internal companion object {
        const val BATCH_SIZE = 200
        const val MAX_CHANGES_PER_ENTRY = 2_000
        const val ENTRIES_PER_SNAPSHOT = 100
    }
}
