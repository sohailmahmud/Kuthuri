package app.kuthuri.storage

import app.kuthuri.domain.RemoteObject
import app.kuthuri.domain.RemoteRef
import kotlin.time.Duration
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import okio.Path

data class StorageContainer(val accountKey: String, val ref: String)

data class RemoteEntry(val ref: RemoteRef, val manifest: Manifest, val uploadedAt: Instant) {
    /** The content this entry holds, if it is a file's. */
    fun toRemoteObject(): RemoteObject? = (manifest as? ObjectManifest)?.takeIf { it.kind == ManifestKind.OBJECT }
        ?.let { RemoteObject(ref, it.version.hash, it.version.sizeBytes) }
}

/**
 * Remote storage. Every operation throws [StorageException] on failure.
 */
interface StorageProvider {
    /** Stable name persisted with accounts. */
    val id: String

    val maxObjectBytes: Long

    /**
     * Finds or creates the signed-in account's container. [knownContainer] returns the container this device used
     * before for an account key, if any.
     */
    suspend fun connect(knownContainer: suspend (accountKey: String) -> String?): StorageContainer

    /** [preview] is a small JPEG shown in place of the content, if there is one. */
    suspend fun upload(
        containerRef: String,
        file: Path,
        manifest: Manifest,
        preview: Path?,
        onProgress: suspend (Long) -> Unit,
    ): RemoteRef

    /** Stores a manifest with no content of its own. */
    suspend fun publish(containerRef: String, manifest: Manifest): RemoteRef

    /** Fetches content into the provider's cache, resuming a partial download when possible. */
    suspend fun download(ref: RemoteRef, onProgress: suspend (Long) -> Unit): Path

    /** Drops the cached copy made by [download]. The caller may have moved it away. */
    suspend fun releaseDownload(ref: RemoteRef)

    /** Fetches the object's preview image into the provider's cache, or returns null if it has none. */
    suspend fun preview(ref: RemoteRef): Path?

    suspend fun exists(ref: RemoteRef): Boolean

    suspend fun delete(ref: RemoteRef)

    /** Everything this app stored in the container after [after], or ever if null, newest first. */
    fun enumerate(containerRef: String, after: RemoteRef? = null): Flow<RemoteEntry>

    /** Emits when something may have been added to the container, by any device. Fails when the session ends. */
    fun changes(containerRef: String): Flow<Unit>
}

sealed class StorageException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Unauthorized(message: String = "Signed out") : StorageException(message)

    class RateLimited(val retryAfter: Duration) : StorageException("Rate limited for $retryAfter")

    class NotFound(message: String) : StorageException(message)

    /** Worth trying again unchanged. */
    class Transient(message: String, cause: Throwable? = null) : StorageException(message, cause)

    /** Will fail the same way if repeated. */
    class Rejected(message: String) : StorageException(message)
}
