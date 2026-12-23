package app.kuthuri.domain

import kotlin.jvm.JvmInline
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow

@JvmInline value class ProfileId(val value: String)

@JvmInline value class SourceId(val value: String)

@JvmInline value class RunId(val value: String)

enum class SourceKind {
    /** A folder of the device's photo library. */
    PHOTOS,

    /** A folder the user chose, with everything below it. */
    FOLDER,

    /** The same, to be stored once. */
    IMPORT_FOLDER,

    /** ZIP files that belong together, to be stored once. The locator has one per line. */
    IMPORT_ZIP,
    ;

    val isImport get() = this == IMPORT_FOLDER || this == IMPORT_ZIP
}

/** A place on this device to back up. [locator] means nothing on any other device. */
data class BackupSource(val id: SourceId, val kind: SourceKind, val locator: String, val name: String)

/** Patterns use `*` for any characters and `?` for one, and ignore case. */
data class BackupFilter(
    /** Empty for all. */
    val categories: Set<FileCategory> = emptySet(),
    /** If any are given, a file's name has to match one. */
    val include: List<String> = emptyList(),
    /** Leaves out files whose name, or any folder on the way to them, matches one. */
    val exclude: List<String> = listOf(HIDDEN),
) {
    fun matcher(): (folders: List<String>, name: String, mimeType: String) -> Boolean {
        val included = include.map(::glob)
        val excluded = exclude.map(::glob)
        return { folders, name, mimeType ->
            (categories.isEmpty() || FileCategory.of(mimeType) in categories) &&
                (included.isEmpty() || included.any { it.matches(name) }) &&
                excluded.none { pattern -> pattern.matches(name) || folders.any(pattern::matches) }
        }
    }

    private fun glob(pattern: String) = Regex(
        // Runs of stars mean the same as one, and would make matching slow.
        pattern.replace(Regex("\\*+"), "*").map {
            when (it) {
                '*' -> ".*"
                '?' -> "."
                else -> Regex.escape(it.toString())
            }
        }.joinToString(""),
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    companion object {
        /** Files and folders that systems and apps hide, such as thumbnail caches. */
        const val HIDDEN = ".*"
    }
}

data class BackupProfile(
    val id: ProfileId,
    val name: String,
    val sources: List<BackupSource>,
    val filter: BackupFilter = BackupFilter(),
    val unmeteredOnly: Boolean = true,
    val chargingOnly: Boolean = false,
    val interval: Duration = 6.hours,
    val isEnabled: Boolean = true,
) {
    /** Runs when the user asks, and not on a schedule. */
    val isImport get() = sources.any { it.kind.isImport }
}

data class BackupItemId(val source: SourceId, val key: String)

/** What this device remembers about a source file it has dealt with. */
data class BackupItem(
    val sizeBytes: Long,
    val modifiedAt: Instant?,
    val state: State,
    /** The last version stored for it, if any. */
    val fileId: FileId?,
    val versionId: VersionId?,
    val attempts: Int,
    /** True if it was stored, and still is in the library, but its content has disappeared. */
    val isLost: Boolean,
) {
    enum class State { PENDING, DONE, FAILED }
}

data class FailedItem(val id: BackupItemId, val name: String, val error: String)

data class BackupRun(
    val id: RunId,
    val startedAt: Instant,
    /** Null while running. */
    val finishedAt: Instant?,
    val outcome: Outcome,
    /** New and changed files found. */
    val total: Int = 0,
    val done: Int = 0,
    val failed: Int = 0,
    val bytes: Long = 0,
    val message: String? = null,
) {
    enum class Outcome {
        RUNNING, COMPLETED,

        /** Cut short, for example because Wi-Fi was lost. The next run carries on from there. */
        STOPPED,
    }
}

data class BackupStatus(
    val profile: BackupProfile,
    val lastRun: BackupRun?,
    val stored: Int,
    val failed: Int,
)

/** Backup settings and progress. All of it belongs to this device and is not synchronised. */
interface BackupStore {
    fun observeStatus(accountId: AccountId): Flow<List<BackupStatus>>

    fun observeRuns(profileId: ProfileId): Flow<List<BackupRun>>

    fun observeFailed(profileId: ProfileId): Flow<List<FailedItem>>

    suspend fun profiles(accountId: AccountId): List<BackupProfile>

    /** Adds or replaces a profile. Uploads it has queued are withdrawn if it is off or no longer has their source. */
    suspend fun save(accountId: AccountId, profile: BackupProfile, now: Instant)

    /** Forgets the profile. What it stored stays in the library. */
    suspend fun delete(profileId: ProfileId)

    suspend fun items(sourceId: SourceId): Map<String, BackupItem>

    /** Null if the source has been removed. */
    suspend fun state(id: BackupItemId): BackupItem.State?

    /**
     * Notes that a file is about to be queued. The transfer store marks it done or failed. Returns false if the
     * source has been removed.
     */
    suspend fun markPending(id: BackupItemId, name: String, sizeBytes: Long, modifiedAt: Instant?, now: Instant): Boolean

    suspend fun markFailed(id: BackupItemId, error: String, isPermanent: Boolean, now: Instant)

    /** Drops failed files that are no longer there to back up. */
    suspend fun forgetFailed(sourceId: SourceId, keys: Collection<String>)

    /** Gives every failed file of a profile a fresh set of attempts. */
    suspend fun retryFailed(profileId: ProfileId)

    /** The library folder used before for a folder of a source, so that renaming or moving it is respected. */
    suspend fun folder(sourceId: SourceId, path: String): FolderId?

    suspend fun setFolder(sourceId: SourceId, path: String, folderId: FolderId)

    /** Starts a run and closes any that a dead process left open. */
    suspend fun startRun(profileId: ProfileId, now: Instant): BackupRun

    suspend fun updateRun(run: BackupRun)

    companion object {
        /** A file that failed this often waits until it changes or the user asks. */
        const val MAX_ATTEMPTS = 3
    }
}
