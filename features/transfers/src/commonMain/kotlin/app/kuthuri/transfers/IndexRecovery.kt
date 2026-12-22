package app.kuthuri.transfers

import app.kuthuri.domain.Account
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileIndex
import app.kuthuri.domain.RemoteObject
import app.kuthuri.domain.RemoteRef
import app.kuthuri.storage.ManifestKind
import app.kuthuri.storage.ObjectManifest
import app.kuthuri.storage.RemoteEntry
import app.kuthuri.storage.StorageProvider
import app.kuthuri.storage.Tombstone
import kotlin.time.Clock

data class RecoveryReport(val entries: Int, val newlyMissing: Int)

/** Rebuilds the local index from remote manifests, and notices objects that have disappeared. */
class IndexRecovery(
    private val provider: StorageProvider,
    private val index: FileIndex,
    private val clock: Clock,
) {
    suspend fun run(account: Account): RecoveryReport {
        val startedAt = clock.now()
        val seen = mutableSetOf<RemoteRef>()
        val batch = mutableListOf<RemoteEntry>()
        // Entries arrive newest first and a file is deleted after it is stored, so a tombstone always comes earlier.
        val deleted = mutableSetOf<FileId>()

        suspend fun flush() {
            index.record(
                accountId = account.id,
                versions = batch.mapNotNull { (it.manifest as? ObjectManifest)?.version }.filter { it.fileId !in deleted },
                objects = batch.mapNotNull { it.toRemoteObject() },
                deleted = batch.mapNotNull { (it.manifest as? Tombstone)?.fileId }.toSet(),
                now = clock.now(),
            )
            batch.clear()
        }

        provider.enumerate(account.containerRef).collect { entry ->
            seen += entry.ref
            batch += entry
            (entry.manifest as? Tombstone)?.let { deleted += it.fileId }
            if (batch.size == BATCH_SIZE) flush()
        }
        flush()

        // Reached only if the whole container was read; a partial read proves nothing about what is missing.
        val missing = index.markUnseenAsMissing(account.id, seen, recordedBefore = startedAt)
        index.setLastFullScan(account.id, startedAt)
        return RecoveryReport(seen.size, missing)
    }

    private companion object {
        const val BATCH_SIZE = 200
    }
}

internal fun RemoteEntry.toRemoteObject(): RemoteObject? =
    (manifest as? ObjectManifest)?.takeIf { it.kind == ManifestKind.OBJECT }
        ?.let { RemoteObject(ref, it.version.hash, it.version.sizeBytes) }
