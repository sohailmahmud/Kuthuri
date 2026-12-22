package app.kuthuri.transfers

import app.kuthuri.domain.RemoteRef
import app.kuthuri.storage.ManifestCodec
import app.kuthuri.storage.ObjectManifest
import app.kuthuri.storage.RemoteEntry
import app.kuthuri.storage.StorageContainer
import app.kuthuri.storage.StorageException
import app.kuthuri.storage.StorageProvider
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import okio.ByteString
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

/** In-memory remote store shared by any number of simulated devices. */
class FakeCloud(private val clock: Clock) {
    class Stored(val ref: RemoteRef, val text: String, var content: ByteString?, val at: Instant)

    val messages = mutableListOf<Stored>()
    private var nextId = 1

    fun put(manifest: ObjectManifest, content: ByteString?): RemoteRef {
        val ref = RemoteRef("fake:${nextId++}")
        messages += Stored(ref, ManifestCodec.encode(manifest), content, clock.now())
        return ref
    }
}

class FakeProvider(private val cloud: FakeCloud, private val fs: FileSystem) : StorageProvider {
    override val id = "fake"
    override val maxObjectBytes = 1_000L

    var uploads = 0

    /** Runs before each upload takes effect; throw to fail it. */
    var beforeUpload: suspend (attempt: Int) -> Unit = {}

    /** Runs once the remote side holds the object, before the caller hears about it. */
    var afterUpload: suspend () -> Unit = {}
    var corruptDownloads = 0
    var enumerateFailsAfter = Int.MAX_VALUE

    override suspend fun connect(knownContainer: suspend (String) -> String?) =
        StorageContainer("user", knownContainer("user") ?: "box")

    override suspend fun upload(
        containerRef: String,
        file: Path,
        manifest: ObjectManifest,
        onProgress: suspend (Long) -> Unit,
    ): RemoteRef {
        uploads++
        beforeUpload(uploads)
        onProgress(1)
        val ref = cloud.put(manifest, fs.read(file) { readByteString() })
        afterUpload()
        return ref
    }

    override suspend fun publish(containerRef: String, manifest: ObjectManifest) = cloud.put(manifest, null)

    override suspend fun download(ref: RemoteRef, onProgress: suspend (Long) -> Unit): Path {
        val content = cloud.messages.find { it.ref == ref }?.content ?: throw StorageException.NotFound("gone")
        val path = "/cache/${ref.value.substringAfter(':')}".toPath()
        fs.createDirectories(path.parent!!)
        fs.write(path) {
            write(content)
            if (corruptDownloads > 0) {
                corruptDownloads--
                writeUtf8("!")
            }
        }
        return path
    }

    override suspend fun releaseDownload(ref: RemoteRef) =
        fs.delete("/cache/${ref.value.substringAfter(':')}".toPath())

    override suspend fun exists(ref: RemoteRef) = cloud.messages.any { it.ref == ref }

    override suspend fun delete(ref: RemoteRef) {
        cloud.messages.removeAll { it.ref == ref }
    }

    override fun enumerate(containerRef: String): Flow<RemoteEntry> = flow {
        cloud.messages.reversed().forEachIndexed { i, m ->
            if (i == enumerateFailsAfter) throw StorageException.Transient("connection lost")
            emit(RemoteEntry(m.ref, ManifestCodec.decode(m.text)!!, m.at))
        }
    }

    companion object {
        suspend fun hang(): Nothing = awaitCancellation()
    }
}
