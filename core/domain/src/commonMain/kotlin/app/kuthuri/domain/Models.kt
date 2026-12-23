package app.kuthuri.domain

import kotlin.jvm.JvmInline
import kotlin.time.Duration
import kotlin.time.Instant

@JvmInline value class AccountId(val value: String)

@JvmInline value class DeviceId(val value: String)

@JvmInline value class FileId(val value: String)

@JvmInline value class VersionId(val value: String)

@JvmInline value class JobId(val value: String)

/** Lower-case hex SHA-256 of a file's content. */
@JvmInline
value class ContentHash(val hex: String) {
    init {
        require(hex.length == 64 && hex.all { it in '0'..'9' || it in 'a'..'f' }) { "Not a SHA-256 hex digest" }
    }
}

/** Opaque handle to a remote object. Only the storage provider that issued it may interpret it. */
@JvmInline value class RemoteRef(val value: String)

data class Account(
    val id: AccountId,
    /** Opaque reference to the place this account's objects live, issued by the storage provider. */
    val containerRef: String,
    /** When the remote store was last read end to end, or null if this device has never done so. */
    val lastFullScanAt: Instant?,
)

/** One immutable version of a file. Content is found by [hash], so several versions can share one remote object. */
data class FileVersion(
    val id: VersionId,
    val fileId: FileId,
    val name: String,
    val mimeType: String,
    val hash: ContentHash,
    val sizeBytes: Long,
    val modifiedAt: Instant?,
    val createdAt: Instant,
    val deviceId: DeviceId,
    val media: MediaInfo? = null,
    /** The versions this one was made from, as known on the device that made it. Empty for a file's first version. */
    val parents: List<VersionId> = emptyList(),
    /** For a vault file, its real name and other details, encrypted. The content is encrypted too, and [name] is empty. */
    val sealed: String? = null,
) {
    /** When a photo was taken, or the best guess at that. */
    val shownAt: Instant get() = media?.takenAt ?: modifiedAt ?: createdAt
}

/** The versions nothing newer was made from. More than one means that devices changed the file independently. */
fun List<FileVersion>.heads(): List<FileVersion> {
    val replaced = flatMapTo(mutableSetOf()) { it.parents }
    return filter { it.id !in replaced }
}

/**
 * True if the user has to decide which version is right: the file was changed independently on two devices, or was
 * changed on one while being deleted for good on another.
 */
fun List<FileVersion>.isConflicted(): Boolean {
    val heads = heads()
    val known = mapTo(mutableSetOf()) { it.id }
    return heads.size > 1 || heads.any { head -> head.parents.isNotEmpty() && head.parents.none { it in known } }
}

/** Facts read from inside a photo or video. */
data class MediaInfo(
    val takenAt: Instant? = null,
    val width: Int? = null,
    val height: Int? = null,
    val duration: Duration? = null,
)

data class RemoteObject(val ref: RemoteRef, val hash: ContentHash, val sizeBytes: Long)

enum class RemoteObjectStatus { AVAILABLE, MISSING, CORRUPT }
