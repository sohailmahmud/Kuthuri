package app.kuthuri.transfers

import app.kuthuri.domain.BackupFilter
import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.BackupSource
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.FileScope
import app.kuthuri.domain.ProfileId
import app.kuthuri.domain.SourceId
import app.kuthuri.domain.SourceKind
import app.kuthuri.storage.JournalRecord
import app.kuthuri.storage.ManifestCodec
import app.kuthuri.storage.ManifestKind
import app.kuthuri.storage.ObjectManifest
import app.kuthuri.storage.Tombstone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import okio.Buffer

/** Kills the app at every single file, database and network operation of an action, and then lets it carry on. */
class KillTest {
    /**
     * Repeats [act] on fresh devices, killed one operation later each time, until it gets through. After each kill
     * the app starts again, [resume] does what the user or a worker would, and [check] looks at the result.
     */
    private fun atEveryStep(
        entriesPerSnapshot: Int = SyncEngine.ENTRIES_PER_SNAPSHOT,
        prepare: suspend Device.() -> Unit = {},
        act: suspend Device.() -> Unit,
        resume: suspend Device.() -> Unit,
        check: suspend Device.(FakeCloud) -> Unit,
    ) {
        var steps = 0
        var survived = false
        while (!survived) {
            steps++
            test { cloud ->
                val device = Device(this, cloud, entriesPerSnapshot = entriesPerSnapshot)
                device.prepare()
                device.life.endAfter(steps)
                try {
                    device.act()
                    survived = !device.life.isOver
                } catch (_: Killed) {
                    // As intended.
                }
                device.restart()
                try {
                    device.resume()
                    device.check(cloud)
                    checkAnotherDevice(device, cloud)
                } catch (e: Throwable) {
                    throw AssertionError("Killed at operation $steps", e)
                }
            }
        }
        assertTrue(steps > 10, "Only $steps operations were tried")
        println("killed at ${steps - 1} operations")
    }

    private suspend fun TestScope.checkAnotherDevice(device: Device, cloud: FakeCloud) {
        assertEquals(0, device.stagedCount())
        device.sync()
        val other = Device(this, cloud, "other").apply { sync() }
        assertEquals(device.summary(), other.summary())
        for (file in other.files()) {
            assertFalse(file.hasConflict)
            other.restoredText(other.restore(file))
        }
        assertEquals(0, other.journal.cursor(other.account().id).devices.values.count { it.hasGap })
    }

    private suspend fun Device.summary() =
        (files() + files(FileScope.Trash)).map { Triple(it.name, it.folderId, it.version.hash) }.sortedBy { it.first }

    private fun FakeCloud.objects() =
        messages.count { (ManifestCodec.decode(it.text) as? ObjectManifest)?.kind == ManifestKind.OBJECT }

    private suspend fun Device.only(): FileEntry = files().single()

    private suspend fun Device.jobs() = store.observeJobs(account().id).first()

    @Test
    fun uploading() = atEveryStep(
        act = { upload("a.txt", "img a") },
        resume = {
            if (jobs().isEmpty()) add("a.txt", "img a")
            engine.drain(account())
        },
        check = { cloud ->
            assertEquals("a.txt", only().name)
            assertEquals(1, cloud.objects())
        },
    )

    @Test
    fun addingAVersion() = atEveryStep(
        prepare = { upload("a.txt", "one") },
        act = {
            engine.enqueueUpload(account().id, UploadSource("a.txt", "text/plain", null) { Buffer().writeUtf8("two") }, null, only())
            engine.drain(account())
        },
        resume = {
            if (jobs().size == 1) {
                engine.enqueueUpload(account().id, UploadSource("a.txt", "text/plain", null) { Buffer().writeUtf8("two") }, null, only())
            }
            engine.drain(account())
        },
        check = { cloud ->
            assertEquals("two", restoredText(restore(only())))
            assertEquals(2, details(only().id)!!.versions.size)
            assertEquals(2, cloud.objects())
        },
    )

    @Test
    fun restoring() = atEveryStep(
        prepare = { upload("a.txt", "content") },
        act = { restore(only()) },
        resume = {
            engine.drain(account())
            if (jobs().size == 1) restore(only())
        },
        check = {
            val job = jobs().first { it.outcome == app.kuthuri.domain.TransferOutcome.RESTORED }
            assertEquals("content", restoredText(job.id))
        },
    )

    @Test
    fun deletingForGood() = atEveryStep(
        prepare = {
            upload("a.txt", "a")
            upload("keep.txt", "keep")
        },
        act = {
            deleteForGood(files().single { it.name == "a.txt" })
            engine.drain(account())
        },
        resume = {
            val left = files() + files(FileScope.Trash)
            left.find { it.name == "a.txt" }?.let { deleteForGood(it) }
            engine.drain(account())
        },
        check = { cloud ->
            assertEquals("keep.txt", only().name)
            assertEquals(emptyList(), files(FileScope.Trash))
            assertEquals(1, cloud.objects())
            assertTrue(cloud.messages.any { ManifestCodec.decode(it.text) is Tombstone })
        },
    )

    @Test
    fun organisingAndSyncing() = atEveryStep(
        prepare = { upload("a.txt", "a") },
        act = {
            library.renameFile(account().id, only().id, "b.txt")
            sync()
        },
        resume = {
            if (only().name != "b.txt") library.renameFile(account().id, only().id, "b.txt")
            sync()
        },
        check = { assertEquals("b.txt", only().name) },
    )

    @Test
    fun removingOldSnapshots() = atEveryStep(
        entriesPerSnapshot = 1,
        prepare = {
            upload("a.txt", "a")
            for (name in listOf("1", "2", "3")) {
                library.renameFile(account().id, only().id, name)
                sync()
            }
        },
        // Stores a fourth one, reads it back and removes what it makes needless.
        act = {
            library.renameFile(account().id, only().id, "4")
            sync()
            sync()
        },
        resume = {
            if (only().name != "4") library.renameFile(account().id, only().id, "4")
            repeat(3) { sync() }
        },
        check = { cloud ->
            assertEquals("4", only().name)
            assertEquals(2, cloud.messages.count { (ManifestCodec.decode(it.text) as? JournalRecord)?.isSnapshot == true })
            assertTrue(cloud.deleted.all { (ManifestCodec.decode(it.text) as? JournalRecord)?.isSnapshot == true })
        },
    )

    @Test
    fun backingUp() {
        val profile = BackupProfile(
            ProfileId("profile"), "p", listOf(BackupSource(SourceId("source"), SourceKind.FOLDER, "docs", "Docs")),
            BackupFilter(), unmeteredOnly = false, chargingOnly = false, interval = 24.hours, isEnabled = true,
        )
        atEveryStep(
            prepare = {
                sources["docs"] = mutableMapOf("a.txt" to SourceText("a"), "sub/b.txt" to SourceText("b"), "sub/c.txt" to SourceText("c"))
                backups.save(account().id, profile, clock.now())
            },
            act = { backUp(profile) },
            resume = { assertEquals(DrainResult.Finished, backUp(profile)) },
            check = { cloud ->
                assertEquals(listOf("a.txt", "b.txt", "c.txt"), files().map { it.name }.sorted())
                assertEquals(2, files().map { it.folderId }.toSet().size)
                assertEquals(3, cloud.objects())
            },
        )
    }
}
