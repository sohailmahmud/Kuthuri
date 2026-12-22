package app.kuthuri.transfers

import app.kuthuri.domain.AccountId
import app.kuthuri.domain.ContentHash
import app.kuthuri.domain.FileIndex
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.MediaInfo
import app.kuthuri.storage.StorageException
import app.kuthuri.storage.StorageProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.IOException
import okio.Path

/** Reads photos and videos. Must not throw for damaged or unsupported files. */
fun interface MediaInspector {
    /** Returns what is known about [file], and writes a small JPEG to [preview] if it can be pictured. */
    fun inspect(file: Path, mimeType: String, preview: Path): MediaInfo?
}

/** Small preview images, kept on the device and fetched from storage for files added elsewhere. */
class PreviewStore(
    private val provider: StorageProvider,
    private val index: FileIndex,
    private val fileSystem: FileSystem,
    private val directory: Path,
    private val io: CoroutineDispatcher,
) {
    /** Scrolling quickly through a large folder must not flood the provider. */
    private val downloads = Semaphore(3)

    fun pathFor(hash: ContentHash): Path = directory / hash.hex.take(2) / "${hash.hex}.jpg"

    /** Returns a local preview, or null if there is none or it cannot be fetched now. */
    suspend fun load(accountId: AccountId, version: FileVersion): Path? {
        val local = pathFor(version.hash)
        if (withContext(io) { fileSystem.exists(local) }) return local
        return downloads.withPermit {
            try {
                index.findAvailableObjects(accountId, version.hash, version.sizeBytes)
                    .firstNotNullOfOrNull { provider.preview(it) }
                    ?.let { keep(it, local) }
            } catch (_: StorageException) {
                null
            } catch (_: IOException) {
                null
            }
        }
    }

    private suspend fun keep(cached: Path, local: Path): Path = withContext(io) {
        fileSystem.createDirectories(local.parent!!)
        val partial = local.parent!! / "${local.name}.part"
        fileSystem.copy(cached, partial)
        fileSystem.atomicMove(partial, local)
        local
    }
}
