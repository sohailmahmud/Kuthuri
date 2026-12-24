package app.kuthuri.telegram

import app.kuthuri.domain.AuthState
import app.kuthuri.domain.ContentHash
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.VersionId
import app.kuthuri.storage.ManifestKind
import app.kuthuri.storage.ObjectManifest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem

/** The pretend Telegram works on real threads, and keeps a file after its sender has deleted it. */
class SampleTelegramTest {
    @Test
    fun storesAFile() = runBlocking {
        val directory = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "sample-${Uuid.random()}").also(FileSystem.SYSTEM::createDirectories)
        val scope = CoroutineScope(Dispatchers.Default + Job())
        try {
            withTimeout(20.seconds) {
                val config = TelegramConfig(1, "hash", directory, "test", "1", "1", "en") { ByteArray(32) }
                val session = TelegramSession(config, SampleTelegram(), scope)
                session.start(scope)
                session.state.first { it is AuthState.WaitPhoneNumber }
                session.submitPhoneNumber("+1")
                session.submitCode("11111")
                session.submitPassword("any")
                session.state.first { it is AuthState.Ready }
                val provider = TelegramStorageProvider(session)
                val container = provider.connect { null }
                val file = directory / "a.txt"
                FileSystem.SYSTEM.write(file) { writeUtf8("content") }
                val version = FileVersion(
                    VersionId(Uuid.random().toString()), FileId(Uuid.random().toString()), "a.txt", "text/plain",
                    ContentHash("0".repeat(64)), 7, null, Instant.fromEpochMilliseconds(5), DeviceId(Uuid.random().toString()),
                )
                val ref = provider.upload(container.ref, file, ObjectManifest(ManifestKind.OBJECT, version), null) {}
                FileSystem.SYSTEM.delete(file)
                repeat(2) {
                    val download = provider.download(ref) {}
                    assertEquals("content", FileSystem.SYSTEM.read(download) { readUtf8() })
                    FileSystem.SYSTEM.delete(download) // The app moves it away.
                }
            }
        } finally {
            scope.cancel()
            FileSystem.SYSTEM.deleteRecursively(directory)
        }
    }
}
