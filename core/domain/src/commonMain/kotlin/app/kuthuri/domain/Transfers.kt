package app.kuthuri.domain

import kotlin.time.Instant

enum class TransferDirection { UPLOAD, RESTORE }

enum class TransferState { QUEUED, RUNNING, COMPLETED, FAILED, CANCELLED }

enum class TransferOutcome {
    UPLOADED,

    /** The content was already stored under another name, so only a reference was published. */
    REFERENCED,

    /** The same name and content were already stored; nothing was sent. */
    ALREADY_STORED,
    RESTORED,
}

data class TransferJob(
    val id: JobId,
    val accountId: AccountId,
    val direction: TransferDirection,
    val state: TransferState,
    val version: FileVersion,
    /** Staged copy for an upload; destination for a restore; empty for a copy of content that is already stored. */
    val localPath: String,
    val bytesDone: Long,
    val attempts: Int,
    /** Set once an attempt has begun, meaning the remote side may already hold a result. */
    val startedAt: Instant?,
    val createdAt: Instant,
    val outcome: TransferOutcome?,
    val lastError: String?,
    /** Where a new file is placed, or null for the top level. */
    val folderId: FolderId? = null,
    /** The source file, if a backup queued this. */
    val backup: BackupItemId? = null,
)
