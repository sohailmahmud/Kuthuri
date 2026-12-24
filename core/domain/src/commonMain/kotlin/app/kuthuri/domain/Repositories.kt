package app.kuthuri.domain

import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow

/** Local, offline-readable index of everything stored remotely. */
interface FileIndex {
    /** This installation's identity, created on first use. */
    suspend fun localDevice(name: String, now: Instant): DeviceId

    suspend fun findAccount(provider: String, accountKey: String): Account?

    suspend fun saveAccount(provider: String, accountKey: String, containerRef: String, now: Instant): Account

    suspend fun setLastFullScan(accountId: AccountId, at: Instant)

    suspend fun findVersion(accountId: AccountId, id: VersionId): FileVersion?

    /** Every known version of a file, newest first. */
    suspend fun versions(accountId: AccountId, fileId: FileId): List<FileVersion>

    /** Finds a file in this folder whose newest version has this name and content. Files in the trash do not count. */
    suspend fun findVersion(
        accountId: AccountId,
        folderId: FolderId?,
        name: String,
        hash: ContentHash,
    ): FileVersion?

    /**
     * Finds a photo that is already stored under its original name, wherever the user has put it since, the trash
     * included. Returns null for a file that is not from a photo source, whose place in its folders matters.
     */
    suspend fun findBackedUpPhoto(accountId: AccountId, item: BackupItemId, name: String, hash: ContentHash): FileVersion?

    suspend fun findAvailableObjects(accountId: AccountId, hash: ContentHash, sizeBytes: Long): List<RemoteRef>

    suspend fun setObjectStatus(accountId: AccountId, ref: RemoteRef, status: RemoteObjectStatus)

    /**
     * Adds versions and objects, and drops versions [deleted] by another device: the listed ones, or all if null.
     * Safe to repeat with entries that are already indexed. A deletion this device has requested itself is called off
     * if the file turns out to have a version the user had not seen.
     */
    suspend fun record(
        accountId: AccountId,
        versions: List<FileVersion>,
        objects: List<RemoteObject>,
        deleted: Map<FileId, Set<VersionId>?>,
        now: Instant,
    )

    /** Marks objects indexed before [recordedBefore] and absent from [seen] as missing. Returns how many changed. */
    suspend fun markUnseenAsMissing(accountId: AccountId, seen: Set<RemoteRef>, recordedBefore: Instant): Int

    /** Files the user asked to delete for good whose remote content has not been dealt with yet. */
    suspend fun filesToPurge(accountId: AccountId): List<FileId>

    /** Objects whose content no other file uses. */
    suspend fun objectsOnlyUsedBy(accountId: AccountId, fileId: FileId): List<RemoteObject>

    suspend fun forgetObject(accountId: AccountId, ref: RemoteRef)

    suspend fun forgetFile(accountId: AccountId, fileId: FileId)
}

interface TransferStore {
    fun observeJobs(accountId: AccountId): Flow<List<TransferJob>>

    suspend fun add(job: TransferJob)

    suspend fun find(id: JobId): TransferJob?

    /**
     * Moves the oldest queued job to RUNNING, one the user asked for if there is any. The returned job shows its
     * state from before the claim. Each backup has conditions of its own, such as Wi-Fi, so only uploads of the
     * profile [backup] are taken, and none if it is null.
     */
    suspend fun claimNext(accountId: AccountId, backup: ProfileId?, now: Instant): TransferJob?

    /** Returns jobs left RUNNING by a dead process to the queue. */
    suspend fun requeueInterrupted()

    suspend fun requeue(id: JobId, attempts: Int, error: String?)

    suspend fun setProgress(id: JobId, bytesDone: Long)

    /** Marks a job failed. For a backup the source file is marked instead, and the job goes. */
    suspend fun fail(id: JobId, error: String)

    /** Returns false if the job had already finished. */
    suspend fun cancel(id: JobId): Boolean

    /** Puts a failed job back in the queue with a fresh attempt budget. */
    suspend fun retry(id: JobId)

    /**
     * Completes a job and indexes its result in one transaction. For a backup the source file is marked as stored,
     * and the job goes, so that thousands of them do not bury the user's own transfers.
     */
    suspend fun complete(
        id: JobId,
        outcome: TransferOutcome,
        version: FileVersion?,
        remoteObject: RemoteObject?,
        now: Instant,
    )

    suspend fun unfinishedLocalPaths(): Set<String>

    suspend fun clearFinished(accountId: AccountId)

    /** Forgets one job, if it has finished. */
    suspend fun clearFinished(id: JobId)
}
