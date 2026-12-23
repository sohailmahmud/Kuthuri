package app.kuthuri.android

import app.kuthuri.domain.AuthException
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.AuthState
import app.kuthuri.domain.RemoteRef
import app.kuthuri.storage.Manifest
import app.kuthuri.storage.ManifestCodec
import app.kuthuri.storage.RemoteEntry
import app.kuthuri.storage.StorageContainer
import app.kuthuri.storage.StorageException
import app.kuthuri.storage.StorageProvider
import java.io.File
import kotlin.time.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import okio.Path
import okio.Path.Companion.toOkioPath

internal class FakeAuth : AuthGateway {
    override val state = MutableStateFlow<AuthState>(AuthState.Initializing)
    var phone = ""

    override suspend fun submitPhoneNumber(phoneNumber: String) {
        phone = phoneNumber
        throw AuthException("That phone number is not valid.")
    }

    override suspend fun submitCode(code: String) = Unit
    override suspend fun submitPassword(password: String) = Unit
    override suspend fun submitEmailAddress(address: String) = Unit
    override suspend fun submitEmailCode(code: String) = Unit
    override suspend fun requestQrSignIn() = Unit
    override suspend fun signOut() = Unit
}

/** Holds the remote store in memory. */
internal class MemoryProvider(private val cache: File) : StorageProvider {
    private val stored = linkedMapOf<RemoteRef, Pair<String, ByteArray?>>()
    private var nextId = 1
    override val id = "memory"
    override val maxObjectBytes = 1_000_000L
    var beforeUpload: suspend () -> Unit = {}
    var beforeRead: suspend () -> Unit = {}

    /** Objects with content. */
    val size get() = stored.values.count { it.second != null }

    override suspend fun connect(knownContainer: suspend (String) -> String?) = StorageContainer("me", "box")

    override suspend fun upload(
        containerRef: String,
        file: Path,
        manifest: Manifest,
        preview: Path?,
        onProgress: suspend (Long) -> Unit,
    ): RemoteRef {
        beforeUpload()
        return put(manifest, file.toFile().readBytes())
    }

    override suspend fun publish(containerRef: String, manifest: Manifest) = put(manifest, null)

    fun put(manifest: Manifest, content: ByteArray?) = RemoteRef("${nextId++}").also {
        stored[it] = ManifestCodec.encode(manifest) to content
    }

    override suspend fun download(ref: RemoteRef, onProgress: suspend (Long) -> Unit): Path =
        File(cache, ref.value).apply {
            writeBytes((stored[ref] ?: throw StorageException.NotFound("gone")).second!!)
        }.toOkioPath()

    override suspend fun releaseDownload(ref: RemoteRef) = Unit
    override suspend fun exists(ref: RemoteRef) = ref in stored
    override suspend fun preview(ref: RemoteRef): Path? = null
    override suspend fun delete(ref: RemoteRef) {
        stored.remove(ref)
    }
    override fun changes(containerRef: String) = emptyFlow<Unit>()

    override fun enumerate(containerRef: String, after: RemoteRef?) = flow {
        beforeRead()
        val newer = stored.toList().reversed().filter { (ref, _) -> after == null || ref.value.toInt() > after.value.toInt() }
        for ((ref, value) in newer) {
            emit(RemoteEntry(ref, ManifestCodec.decode(value.first)!!, Clock.System.now()))
        }
    }
}
