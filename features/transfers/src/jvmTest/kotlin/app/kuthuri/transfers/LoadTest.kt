package app.kuthuri.transfers

import app.kuthuri.domain.BackupFilter
import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.BackupSource
import app.kuthuri.domain.Change
import app.kuthuri.domain.ContentHash
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.ProfileId
import app.kuthuri.domain.SourceId
import app.kuthuri.domain.SourceKind
import app.kuthuri.domain.VersionId
import app.kuthuri.storage.JournalPayload
import app.kuthuri.storage.JournalPayloadCodec
import app.kuthuri.storage.Manifest
import app.kuthuri.storage.ManifestKind
import app.kuthuri.storage.ObjectManifest
import app.kuthuri.storage.RemoteEntry
import app.kuthuri.storage.StorageContainer
import app.kuthuri.storage.StorageException
import app.kuthuri.storage.StorageProvider
import app.kuthuri.domain.RemoteRef
import java.io.File
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.measureTime
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.FileSystem
import okio.HashingSource
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Source
import okio.Timeout
import okio.blackholeSink
import okio.buffer
import org.junit.Assume.assumeTrue

/** Large libraries and large files, with the memory a phone allows. The time limits only catch slips by a factor. */
class LoadTest {
    private fun report(what: String, limit: Duration, block: () -> Unit) {
        val time = measureTime(block)
        println("$what: $time")
        assertTrue(time < limit, "$what took $time")
    }

    private suspend fun timed(what: String, limit: Duration, block: suspend () -> Unit) {
        val time = measureTime { block() }
        println("$what: $time")
        assertTrue(time < limit, "$what took $time")
    }

    @Test
    fun aNewDeviceReadsALargeLibrary() = runTest(timeout = 2.minutes) {
        val cloud = FakeCloud(TestClock(this))
        val device = Uuid.random().toString()
        repeat(FILES) { i ->
            val version = FileVersion(
                VersionId(Uuid.random().toString()), FileId(Uuid.random().toString()), "IMG_$i.jpg", "image/jpeg",
                ContentHash("%064x".format(i)), 1, null, Instant.fromEpochMilliseconds(i.toLong()), DeviceId(device),
            )
            cloud.put(ObjectManifest(ManifestKind.REFERENCE, version), null)
        }
        val a = Device(this, cloud)
        timed("first read of $FILES files", 60.seconds) { a.sync() }
        assertEquals(100, a.files().size)
        a.sync() // Its own entry about this device.
        a.provider.read = 0
        timed("sync without changes", 1.seconds) { a.sync() }
        assertEquals(0, a.provider.read)
    }

    @Test
    fun checksALargeFolderForChanges() = runTest(timeout = 2.minutes) {
        val a = Device(this, FakeCloud(TestClock(this)))
        val source = BackupSource(SourceId("s"), SourceKind.FOLDER, "Docs", "Docs")
        val profile = BackupProfile(ProfileId("p"), "p", listOf(source), BackupFilter())
        a.backups.save(a.account().id, profile, a.clock.now())
        a.sources["Docs"] = mutableMapOf("0/first.txt" to SourceText("first"))
        a.backUp(profile)
        val stored = a.files().single().version
        // As if each had been backed up. Sending them one by one would test the fake instead.
        a.sources["Docs"] = (0 until FILES).associateTo(mutableMapOf()) { "${it % 100}/$it.txt" to SourceText("first") }
        a.markBackedUp(source.id, a.sources["Docs"]!!.keys, stored)
        timed("checking $FILES files", 10.seconds) { assertEquals(DrainResult.Finished, a.backUp(profile)) }
        assertEquals(0, a.backups.observeRuns(profile.id).first().first().total)
        assertEquals(1, a.provider.uploads)
    }

    @Test
    fun aSnapshotOfALargeLibraryFitsInMemory() {
        val device = DeviceId(Uuid.random().toString())
        val changes = List(100_000) { i ->
            val id = Uuid.random().toString()
            listOf(Change(id, "f.name", "Holiday $i.jpg", i + 1L, device), Change(id, "f.folder", Uuid.random().toString(), i + 1L, device))
        }.flatten()
        lateinit var payload: okio.ByteString
        report("writing a snapshot of ${changes.size} settings", 20.seconds) { payload = JournalPayloadCodec.encode(JournalPayload(changes)) }
        println("snapshot: ${payload.size / 1_000_000} MB")
        report("reading it", 20.seconds) { assertEquals(changes, JournalPayloadCodec.decode(payload)!!.changes) }
    }

    /** Passes files on without looking at them, unlike [FakeProvider], which holds them in memory. */
    private class DiskProvider(private val directory: Path) : StorageProvider {
        override val id = "disk"
        override val maxObjectBytes = MAX_FILE
        private val file = directory / "stored"

        override suspend fun connect(knownContainer: suspend (String) -> String?) = StorageContainer("user", "box")

        override suspend fun upload(
            containerRef: String, file: Path, manifest: Manifest, preview: Path?, onProgress: suspend (Long) -> Unit,
        ): RemoteRef {
            // The staged copy is about to be deleted, and copying it would only take space and time.
            FileSystem.SYSTEM.atomicMove(file, this.file)
            return RemoteRef("1")
        }

        override suspend fun publish(containerRef: String, manifest: Manifest) = throw StorageException.Rejected("unexpected")
        override suspend fun download(ref: RemoteRef, onProgress: suspend (Long) -> Unit) = file
        override suspend fun releaseDownload(ref: RemoteRef) = Unit
        override suspend fun preview(ref: RemoteRef): Path? = null
        override suspend fun exists(ref: RemoteRef) = true
        override suspend fun delete(ref: RemoteRef) = Unit
        override fun enumerate(containerRef: String, after: RemoteRef?): Flow<RemoteEntry> = emptyFlow()
        override fun changes(containerRef: String): Flow<Unit> = emptyFlow()
    }

    /** [size] bytes that do not compress and are the same each time. */
    private class Noise(private var left: Long) : Source {
        private val block = ByteArray(8192).also { Random(1).nextBytes(it) }

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (left == 0L) return -1
            val count = minOf(left, byteCount, block.size.toLong())
            sink.write(block, 0, count.toInt()).also { left -= count }
            return count
        }

        override fun timeout() = Timeout.NONE
        override fun close() = Unit
    }

    @Test
    fun storesAndRestoresTheLargestFile() {
        assumeTrue(System.getProperty("kuthuri.largeFiles") == "true")
        val directory = kotlin.io.path.createTempDirectory("kuthuri-large").toFile()
        try {
            runTest(timeout = 5.minutes) { moveLargeFiles(this, directory) }
        } finally {
            directory.deleteRecursively()
        }
    }

    private suspend fun moveLargeFiles(scope: kotlinx.coroutines.test.TestScope, directory: File) {
        val a = Device(scope, FakeCloud(TestClock(scope)))
        val root = directory.toOkioPath()
        val engine = TransferEngine(
            DiskProvider(root), a.store, a.store, a.sync, a.previews, { _, _, _ -> null }, FileSystem.SYSTEM,
            root / "staging", root / "restored", "test", a.clock, Dispatchers.IO,
        )
        val account = a.account()
        fun source(size: Long) = UploadSource("film.mkv", "video/x-matroska", null) { Noise(size) }
        lateinit var file: app.kuthuri.domain.FileEntry
        timed("storing $MAX_FILE bytes", 2.minutes) {
            engine.enqueueUpload(account.id, source(MAX_FILE))
            assertEquals(DrainResult.Finished, engine.drain(account))
            file = a.files().single()
        }
        assertEquals(MAX_FILE, file.version.sizeBytes)
        timed("restoring it", 2.minutes) {
            val job = engine.enqueueRestore(account.id, file.version.id)
            engine.drain(account)
            val restored = File(a.job(job).localPath)
            assertEquals(MAX_FILE, restored.length())
            HashingSource.sha256(FileSystem.SYSTEM.source(restored.toOkioPath())).use {
                it.buffer().readAll(blackholeSink())
                assertEquals(file.version.hash.hex, it.hash.hex())
            }
        }
        val error = runCatching { engine.enqueueUpload(account.id, source(MAX_FILE + 1)) }.exceptionOrNull()
        assertTrue(error is StorageException.Rejected, "$error")
        assertEquals(emptyList(), (File(directory, "staging").list().orEmpty()).toList())
    }

    private companion object {
        const val FILES = 50_000

        /** See TelegramStorageProvider.maxObjectBytes. */
        const val MAX_FILE = 4000L * 512 * 1024
    }
}
