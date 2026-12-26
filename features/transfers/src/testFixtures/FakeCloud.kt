package app.kuthuri.transfers

import app.kuthuri.domain.RemoteRef
import app.kuthuri.storage.Manifest
import app.kuthuri.storage.ManifestCodec
import app.kuthuri.storage.RemoteEntry
import app.kuthuri.storage.StorageContainer
import app.kuthuri.storage.StorageException
import app.kuthuri.storage.StorageProvider
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import okio.ByteString
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

/** In-memory remote store shared by any number of simulated devices. */
class FakeCloud(private val clock: Clock) {
    class Stored(
        val ref: RemoteRef,
        val text: String,
        val content: ByteString?,
        val at: Instant,
        val preview: ByteString?,
    )

    val messages = mutableListOf<Stored>()

    /** What devices took away again. */
    val deleted = mutableListOf<Stored>()
    private var nextId = 1

    fun put(manifest: Manifest, content: ByteString?, preview: ByteString? = null): RemoteRef {
        val ref = RemoteRef("fake:${nextId++}")
        messages += Stored(ref, ManifestCodec.encode(manifest), content, clock.now(), preview)
        return ref
    }
}

internal class FakeProvider(private val cloud: FakeCloud, private val fs: FileSystem, private val life: Life = Life()) : StorageProvider {
    override val id = "fake"
    override var maxObjectBytes = 1_000L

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
        manifest: Manifest,
        preview: Path?,
        onProgress: suspend (Long) -> Unit,
    ): RemoteRef {
        life.step()
        uploads++
        beforeUpload(uploads)
        onProgress(1)
        val ref = cloud.put(
            manifest,
            fs.read(file) { readByteString() },
            preview?.let { path -> fs.read(path) { readByteString() } },
        )
        life.step()
        afterUpload()
        return ref
    }

    /** Runs before a record without content is stored; throw to fail it. */
    var beforePublish: suspend (Manifest) -> Unit = {}

    /** Runs once a record without content is stored, before the caller hears about it. */
    var afterPublish: suspend (Manifest) -> Unit = {}
    var downloads = 0

    override suspend fun publish(containerRef: String, manifest: Manifest): RemoteRef {
        life.step()
        beforePublish(manifest)
        return cloud.put(manifest, null).also {
            life.step()
            afterPublish(manifest)
        }
    }

    override suspend fun download(ref: RemoteRef, onProgress: suspend (Long) -> Unit): Path {
        downloads++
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

    override suspend fun preview(ref: RemoteRef): Path? {
        val content = cloud.messages.find { it.ref == ref }?.preview ?: return null
        val path = "/cache/preview-${ref.value.substringAfter(':')}".toPath()
        fs.createDirectories(path.parent!!)
        fs.write(path) { write(content) }
        return path
    }

    override suspend fun exists(ref: RemoteRef) = cloud.messages.any { it.ref == ref }

    /** Runs before each deletion; throw to fail it. */
    var beforeDelete: () -> Unit = {}

    override suspend fun delete(ref: RemoteRef) {
        life.step()
        beforeDelete()
        cloud.deleted += cloud.messages.filter { it.ref == ref }
        cloud.messages.removeAll { it.ref == ref }
        life.step()
    }

    var beforeEnumerate: () -> Unit = {}

    /** Entries read, to tell a partial read from a complete one. */
    var read = 0

    override fun enumerate(containerRef: String, after: RemoteRef?): Flow<RemoteEntry> = flow {
        beforeEnumerate()
        fun RemoteRef.number() = value.substringAfter(':').toInt()
        val newer = cloud.messages.filter { after == null || it.ref.number() > after.number() }
        newer.reversed().forEachIndexed { i, m ->
            if (i == enumerateFailsAfter) throw StorageException.Transient("connection lost")
            read++
            life.step()
            emit(RemoteEntry(m.ref, ManifestCodec.decode(m.text)!!, m.at))
        }
    }

    override fun changes(containerRef: String): Flow<Unit> = emptyFlow()

    companion object {
        suspend fun hang(): Nothing = awaitCancellation()
    }
}
