package app.kuthuri.transfers

import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.FileScope
import app.kuthuri.domain.FolderId
import app.kuthuri.domain.RemoteRef
import app.kuthuri.domain.Selection
import app.kuthuri.domain.TransferOutcome
import app.kuthuri.storage.JournalRecord
import app.kuthuri.storage.ManifestCodec
import app.kuthuri.storage.StorageException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8

class SyncEngineTest {
    private suspend fun Device.folder(name: String, parent: FolderId? = null) =
        library.createFolder(account().id, parent, name, clock.now())

    private suspend fun Device.folders(parent: FolderId? = null) =
        library.observeFolders(account().id, parent).first().map { it.name }

    private suspend fun Device.file(name: String) = files().single { it.name == name }

    private suspend fun Device.rename(file: FileEntry, name: String) = library.renameFile(account().id, file.id, name)

    private suspend fun Device.newVersion(file: FileEntry, content: String) = engine.enqueueUpload(
        account().id, UploadSource("whatever.txt", "text/plain", null) { Buffer().writeUtf8(content) }, replaces = file,
    ).also { engine.drain(account()) }

    private suspend fun Device.text(file: FileEntry) = restoredText(restore(file))

    private suspend fun Device.overview() = journal.observeOverview(account().id).first()

    private fun FakeCloud.records() = messages.mapNotNull { m -> (ManifestCodec.decode(m.text) as? JournalRecord)?.let { m to it } }

    @Test
    fun organisationReachesAnotherDeviceAndSurvivesReinstalling() = test { cloud ->
        val a = Device(this, cloud, "Phone")
        val trips = a.folder("Trips")
        val rome = a.folder("Rome", trips)
        a.upload("beach.jpg", "beach", rome)
        val file = a.file("beach.jpg")
        a.rename(file, "sunset.jpg")
        a.library.addTag(a.account().id, setOf(file.id), "Best")
        a.library.setFavorite(a.account().id, setOf(file.id), true)
        a.upload("old.txt", "old")
        a.library.trash(a.account().id, Selection(setOf(a.file("old.txt").id)))
        a.sync()

        val b = Device(this, cloud, "Tablet")
        b.sync()
        assertEquals(listOf("Trips"), b.folders())
        val copy = b.files(FileScope.In(rome)).single()
        assertEquals("sunset.jpg" to true, copy.name to copy.isFavorite)
        assertEquals(listOf("Best"), b.details(copy.id)!!.tags.map { it.name })
        assertEquals("beach", b.text(copy))
        assertEquals(listOf("old.txt"), b.files(FileScope.Trash).map { it.name })
        assertEquals(0, b.overview().pendingChanges)

        a.sync()
        assertEquals(listOf("Phone" to true, "Tablet" to false), a.overview().devices.map { it.name to it.isThisDevice })
        assertNotNull(a.overview().devices[1].lastSeenAt)
    }

    @Test
    fun onlyNewEntriesAreReadAndNothingIsSentWithoutChanges() = test { cloud ->
        val a = Device(this, cloud)
        val b = Device(this, cloud)
        repeat(5) { a.upload("$it", "$it") }
        a.sync()
        b.sync()
        a.sync()
        val stored = cloud.messages.size
        listOf(a, b, a).forEach { it.sync() }
        assertEquals(stored, cloud.messages.size)
        b.provider.read = 0
        a.rename(a.file("1"), "one")
        a.sync()
        b.sync()
        assertEquals(1, b.provider.read)
        assertTrue(b.files().any { it.name == "one" })
    }

    @Test
    fun offlineEditsOnBothSidesMergeAndTheLaterRenameWins() = test { cloud ->
        val a = Device(this, cloud, clockError = 2.hours) // Its clock is wrong, which must not matter for what follows.
        val b = Device(this, cloud)
        a.upload("f", "f")
        a.sync()
        b.sync()
        a.rename(a.file("f"), "from a")
        a.sync()
        b.sync()
        b.rename(b.file("from a"), "from b") // Made knowing of the other, so it is later whatever the clocks say.
        val docs = b.folder("Docs")
        a.library.setFavorite(a.account().id, setOf(a.file("from a").id), true)
        b.sync()
        a.sync()
        b.sync()
        for (device in listOf(a, b)) {
            assertEquals("from b" to true, device.files().single().let { it.name to it.isFavorite })
            assertEquals(listOf("Docs"), device.folders())
        }
        assertEquals(emptyList(), a.files(FileScope.In(docs)))
    }

    @Test
    fun versionsMadeIndependentlyAreBothKeptUntilTheUserChooses() = test { cloud ->
        val a = Device(this, cloud)
        val b = Device(this, cloud)
        a.upload("plan.txt", "v1")
        b.sync()
        a.newVersion(a.file("plan.txt"), "from a")
        delay(1_000)
        b.newVersion(b.file("plan.txt"), "from b")
        a.sync()
        b.sync()
        for (device in listOf(a, b)) {
            val details = device.details(device.file("plan.txt").id)!!
            assertTrue(details.entry.hasConflict)
            assertEquals(1, device.overview().conflicts)
            assertEquals(2, details.versions.count { it.isCandidate })
            assertEquals(3, details.versions.size)
        }

        val file = a.file("plan.txt")
        val mine = a.details(file.id)!!.versions[1].version
        a.engine.enqueueRevert(a.account().id, file, mine)
        a.engine.drain(a.account())
        a.sync()
        b.sync()
        for (device in listOf(a, b)) {
            val now = device.file("plan.txt")
            assertFalse(now.hasConflict)
            assertEquals("from a", device.text(now))
            assertEquals(4, device.details(now.id)!!.versions.size)
        }
        assertEquals(3, cloud.messages.count { it.content != null }) // Choosing sent no content.
    }

    @Test
    fun successiveVersionsFromOneDeviceAreNotAConflict() = test { cloud ->
        val a = Device(this, cloud)
        a.upload("f", "v1")
        val file = a.file("f")
        // Queued together, before any was stored.
        val queued = listOf("v2", "v3").map { text ->
            delay(1)
            a.engine.enqueueUpload(a.account().id, UploadSource("x", "text/plain", null) { Buffer().writeUtf8(text) }, replaces = file)
        }
        a.engine.drain(a.account())
        assertFalse(a.file("f").hasConflict)
        assertEquals("v3", a.text(a.file("f")))
        assertEquals(TransferOutcome.UPLOADED, a.job(queued[1]).outcome)
        assertEquals(TransferOutcome.ALREADY_STORED, a.job(a.newVersion(a.file("f"), "v3")).outcome)

        val first = a.details(file.id)!!.versions.last().version
        a.engine.enqueueRevert(a.account().id, a.file("f"), first)
        a.engine.drain(a.account())
        assertEquals("v1", a.text(a.file("f")))
        val b = Device(this, cloud, clockError = -(5.hours))
        b.sync()
        b.newVersion(b.file("f"), "v5") // A slow clock must not make the new version look older.
        assertEquals("v5", b.text(b.file("f")))
        assertFalse(b.file("f").hasConflict)
        assertEquals(5, b.details(file.id)!!.versions.size)
    }

    @Test
    fun aVersionMadeWhileTheFileWasDeletedElsewhereSurvives() = test { cloud ->
        val a = Device(this, cloud)
        val b = Device(this, cloud)
        a.upload("f", "v1")
        a.sync()
        b.sync()
        a.deleteForGood(a.file("f"))
        a.engine.drain(a.account())
        assertEquals(emptyList(), a.files())
        b.newVersion(b.file("f"), "v2")
        a.sync()
        b.sync()
        val c = Device(this, cloud).also { it.sync() }
        for (device in listOf(a, b, c)) {
            val file = device.files().single()
            assertTrue(file.hasConflict)
            assertEquals("v2", device.text(file))
        }
    }

    @Test
    fun deletingForGoodStopsIfAnotherDeviceHasSinceChangedTheFile() = test { cloud ->
        val a = Device(this, cloud)
        val b = Device(this, cloud)
        a.upload("f", "v1")
        a.sync()
        b.sync()
        a.deleteForGood(a.file("f")) // Requested offline.
        delay(1_000)
        b.newVersion(b.file("f"), "v2")
        a.engine.drain(a.account())
        assertEquals("v2", a.text(a.files(FileScope.Trash).single()))
        assertEquals(2, cloud.messages.count { it.content != null })
    }

    @Test
    fun beingCutOffWhilePublishingLosesAndSkipsNothing() = test { cloud ->
        val a = Device(this, cloud)
        a.upload("f", "f")
        a.rename(a.file("f"), "g")
        a.provider.afterPublish = { throw StorageException.Transient("reply lost") }
        assertFailsWith<StorageException.Transient> { a.sync() }
        a.provider.afterPublish = {}
        a.sync()
        a.rename(a.file("g"), "h")
        a.sync()
        assertEquals(listOf(1L, 1L, 2L), cloud.records().map { it.second.sequence })
        val b = Device(this, cloud).also { it.sync() }
        assertEquals("h", b.files().single().name)
        b.provider.read = 0
        b.sync()
        assertEquals(1, b.provider.read) // Its own introduction, so it saw no gap.
    }

    @Test
    fun aMissingEntryIsNoticedAndASnapshotRepairsIt() = test { cloud ->
        val a = Device(this, cloud)
        val b = Device(this, cloud)
        a.upload("f", "f")
        a.sync()
        b.sync()
        a.rename(a.file("f"), "lost")
        a.sync()
        cloud.messages.removeLast() // The user deletes the message.
        a.library.setFavorite(a.account().id, setOf(a.file("lost").id), true)
        a.sync()
        b.sync()
        assertEquals("f" to true, b.files().single().let { it.name to it.isFavorite })
        // It does not start over each time just because the gap is still there.
        b.provider.read = 0
        b.sync()
        assertTrue(b.provider.read <= 1)

        repeat(SyncEngine.ENTRIES_PER_SNAPSHOT) {
            a.library.setFavorite(a.account().id, setOf(a.file("lost").id), it % 2 == 0)
            a.sync()
        }
        assertEquals(1, cloud.records().count { it.second.isSnapshot })
        b.sync()
        assertEquals("lost", b.files().single().name)
        assertFalse(b.journal.cursor(b.account().id).devices.values.any { it.hasGap })
    }

    @Test
    fun aNewDeviceStartsFromTheNewestReadableSnapshot() = test { cloud ->
        val a = Device(this, cloud)
        a.upload("f", "f")
        val folders = List(300) { a.folder("folder $it") }
        a.sync()
        repeat(SyncEngine.ENTRIES_PER_SNAPSHOT * 2 + 5) {
            a.library.move(a.account().id, Selection(setOf(a.files().single().id)), folders[it % 60])
            a.sync()
        }
        val snapshots = cloud.records().filter { it.second.isSnapshot }
        assertEquals(2, snapshots.size)
        assertTrue(snapshots.all { it.second.body is JournalRecord.Body.Attached })

        val b = Device(this, cloud).also { it.sync() }
        assertEquals(1, b.provider.downloads)
        assertEquals(300, b.folders().size)
        assertEquals(a.files(), b.files())

        // Damage the newest one. The one before it and the entries since then lead to the same result.
        val newest = snapshots.last().first
        val at = cloud.messages.indexOf(newest)
        cloud.messages[at] = FakeCloud.Stored(newest.ref, newest.text, "damaged".encodeUtf8(), newest.at, null)
        val c = Device(this, cloud).also { it.sync() }
        assertEquals(a.files(), c.files())
        assertFalse(c.journal.cursor(c.account().id).devices.values.any { it.hasGap })
    }

    @Test
    fun aReadCutOffHalfwayIsRepeated() = test { cloud ->
        val a = Device(this, cloud)
        val b = Device(this, cloud)
        b.sync()
        repeat(3) { a.upload("$it", "$it") }
        a.sync()
        b.provider.enumerateFailsAfter = 2
        assertFailsWith<StorageException.Transient> { b.sync() }
        b.provider.enumerateFailsAfter = Int.MAX_VALUE
        b.sync()
        assertEquals(3, b.files().size)
        assertNull(b.journal.observePending(b.account().id).first())
    }

    private fun FakeCloud.snapshots() = records().filter { it.second.isSnapshot }.map { it.first.ref }

    /** Without what devices removed since, or with it. */
    private fun FakeCloud.copy(scope: TestScope, withDeleted: Boolean) = FakeCloud(TestClock(scope)).also { copy ->
        copy.messages += if (withDeleted) (messages + deleted).sortedBy { it.ref.value.substringAfter(':').toInt() } else messages
    }

    private suspend fun Device.library() = files().map { listOf(it.id, it.name, it.folderId, it.isFavorite, it.hasConflict) }
        .sortedBy { it.toString() } to folders().sorted()

    @Test
    fun oldSnapshotsAreRemovedAndTheTwoNewestStay() = test { cloud ->
        val a = Device(this, cloud, "a", clockError = -(3.hours), entriesPerSnapshot = 2) // A wrong clock must not make its own look old.
        val b = Device(this, cloud, "b", entriesPerSnapshot = 1_000)
        a.upload("f", "f")
        val stored = mutableListOf<RemoteRef>()
        repeat(20) {
            delay(1_000)
            a.rename(a.files().single(), "name $it")
            a.sync()
            b.sync()
            stored += cloud.snapshots()
        }
        a.sync()
        assertTrue(stored.distinct().size >= 5)
        assertEquals(stored.distinct().takeLast(2), cloud.snapshots())
        assertEquals(stored.distinct().dropLast(2), cloud.deleted.map { it.ref })
        assertEquals(0, b.overview().conflicts)
        assertEquals(a.library(), b.library())
        // Both what is left and what each of the two leads to is complete.
        assertEquals(a.library(), Device(this, cloud).also { it.sync() }.library())
        cloud.messages.removeAll { it.ref == cloud.snapshots().last() }
        assertEquals(a.library(), Device(this, cloud).also { it.sync() }.library())
        // An entry is never removed.
        assertEquals((1L..20L).toList(), cloud.records().map { it.second.sequence }.filter { it > 0 }.distinct().sorted().take(20))
    }

    @Test
    fun aSnapshotWithTheOnlyCopyOfAChangeStays() = test { cloud ->
        val a = Device(this, cloud, "a", entriesPerSnapshot = 1)
        val b = Device(this, cloud, "b", entriesPerSnapshot = 3)
        a.upload("f", "f")
        a.sync()
        b.sync()
        a.rename(a.files().single(), "only in a's snapshot")
        a.sync()
        val theirs = cloud.snapshots().single()
        // The user deletes the entry before b has read it.
        cloud.messages.remove(cloud.records().last { it.second.sequence > 0 }.first)
        repeat(20) {
            delay(1_000)
            b.library.setFavorite(b.account().id, setOf(b.files().single().id), it % 2 == 0)
            b.sync()
        }
        repeat(2) { b.sync() } // Reads back its latest one.
        assertEquals("f", b.files().single().name)
        assertEquals(3, cloud.snapshots().size)
        assertTrue(cloud.deleted.isNotEmpty() && theirs in cloud.snapshots())
    }

    @Test
    fun failingToRemoveASnapshotIsNoFailureToSync() = test { cloud ->
        val a = Device(this, cloud, "a", entriesPerSnapshot = 1)
        a.upload("f", "f")
        a.provider.beforeDelete = { throw StorageException.Transient("no connection") }
        repeat(10) {
            a.rename(a.files().single(), "name $it")
            a.sync()
        }
        assertTrue(cloud.snapshots().size > 3)
        a.provider.beforeDelete = {}
        a.sync()
        assertEquals(2, cloud.snapshots().size)
    }

    /** Whatever devices did, and whichever entries or snapshots got lost, a new device learns as much as if nothing had been removed. */
    @Test
    fun removingSnapshotsNeverChangesWhatANewDeviceLearns() {
        for (seed in 0 until 25) test { cloud ->
            val random = Random(seed)
            val devices = List(3) {
                Device(this, cloud, "d$it", random.nextInt(-90, 90).minutes, entriesPerSnapshot = random.nextInt(1, 4))
            }
            devices[0].upload("one", "one")
            devices[0].upload("two", "two")
            devices.forEach { it.sync() }
            repeat(40) {
                delay(random.nextLong(3_000))
                val device = devices.random(random)
                val file = device.files().random(random)
                when (random.nextInt(8)) {
                    0 -> device.folder("folder $it")
                    1, 2 -> device.rename(file, "name $it")
                    3 -> device.library.setFavorite(device.account().id, setOf(file.id), random.nextBoolean())
                    4 -> device.upload("file $it", "content $it")
                    // Someone tidies up in the Telegram app.
                    5 -> if (random.nextInt(4) == 0) cloud.records().randomOrNull(random)?.let { (message, _) -> cloud.messages.remove(message) }
                    else -> Unit
                }
                if (random.nextInt(3) > 0) device.sync()
            }
            devices.forEach { it.sync() }
            assertTrue(cloud.deleted.all { ManifestCodec.decode(it.text).let { record -> record is JournalRecord && record.isSnapshot } })
            for (lost in 0..1) {
                val learned = listOf(false, true).map { withDeleted ->
                    val copy = cloud.copy(this, withDeleted)
                    repeat(lost) { copy.messages.removeAll { it.ref == copy.snapshots().last() } }
                    val device = Device(this, copy, "new").also { it.sync() }
                    for (file in device.files()) device.text(file)
                    device.library()
                }
                assertEquals(learned[1], learned[0], "seed $seed, without the newest $lost")
            }
        }
    }
}
