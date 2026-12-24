package app.kuthuri.database

import app.cash.sqldelight.db.QueryResult
import app.kuthuri.domain.AccountId
import app.kuthuri.domain.Change
import app.kuthuri.domain.ContentHash
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileQuery
import app.kuthuri.domain.FileScope
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.FolderId
import app.kuthuri.domain.LibraryException
import app.kuthuri.domain.RemoteObject
import app.kuthuri.domain.Selection
import app.kuthuri.domain.VersionId
import app.kuthuri.testing.memoryDriver
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.time.measureTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/** Devices that exchanged the same changes must show the same library, whatever happened and in whatever order. */
class ConvergenceTest {
    private class Device(skew: Long) {
        private var tick = 1_000_000 + skew
        private val clock = object : Clock {
            override fun now() = Instant.fromEpochMilliseconds(tick)
        }
        val driver = memoryDriver(KuthuriDatabase.Schema)
        private val db = KuthuriDatabase(driver)
        val store = SqlIndexStore(db, Dispatchers.Unconfined)
        val library = SqlFileLibrary(db, driver, Dispatchers.Unconfined, clock)
        val journal = SqlSyncJournal(db, Dispatchers.Unconfined)
        val account: AccountId = runBlocking { store.saveAccount("fake", "me", "box", clock.now()).id }

        suspend fun know(versions: List<FileVersion>, deleted: Map<FileId, Set<VersionId>?> = emptyMap()) =
            store.record(account, versions, emptyList<RemoteObject>(), deleted, clock.now())

        /** Everything unpublished so far. */
        suspend fun publish(): List<Change> {
            val entry = journal.nextEntry(account, 10_000) ?: return emptyList()
            journal.confirmPublished(account, entry.sequence)
            return entry.changes
        }

        fun pass(millis: Long) {
            tick += millis
        }

        fun rows(sql: String): List<String> = driver.executeQuery(null, sql, { c ->
            val rows = mutableListOf<String>()
            while (c.next().value) rows += (0..6).joinToString("|") { i -> c.getString(i).toString() }
            QueryResult.Value(rows)
        }, 0).value

        fun view(): List<String> =
            rows("SELECT id, folder_id, name, favorite, trash_root, conflict, search_text FROM files ORDER BY id") +
                rows("SELECT id, parent_id, name, trash_root, '', '', '' FROM folders ORDER BY id") +
                // Lower-cased here: devices may show one tag in different capitals, and SQLite only folds ASCII.
                rows("SELECT ft.file_id, t.name, '', '', '', '', '' FROM file_tags ft JOIN tags t ON t.id = ft.tag_id")
                    .map { it.lowercase() }.sorted()

        fun strings(sql: String) = rows("SELECT x, 0, 0, 0, 0, 0, 0 FROM ($sql) ORDER BY x").map { it.substringBefore('|') }
    }

    private fun version(file: String, id: String = "v$file", at: Long = 0, parents: List<String> = emptyList()) = FileVersion(
        VersionId(id), FileId(file), "$file.txt", "text/plain", ContentHash("a".repeat(64)), 1, null,
        Instant.fromEpochMilliseconds(at), DeviceId("d"), parents = parents.map(::VersionId),
    )

    private suspend fun Device.actAtRandom(random: Random) {
        val files = strings("SELECT id AS x FROM files")
        val folders = strings("SELECT id AS x FROM folders WHERE trash_root IS NULL")
        val trashed = strings("SELECT trash_root AS x FROM files WHERE trash_root = id UNION SELECT id FROM folders WHERE trash_root = id")
        fun file() = FileId(files.random(random))
        fun folder() = folders.randomOrNull(random)?.let(::FolderId)
        try {
            when (random.nextInt(11)) {
                0, 1 -> library.createFolder(account, folder().takeIf { random.nextBoolean() }, "n${random.nextInt(4)}", Instant.fromEpochMilliseconds(0))
                2, 3 -> folder()?.let { library.move(account, Selection(folders = setOf(it)), folder()) }
                4 -> library.move(account, Selection(setOf(file())), folder())
                5 -> library.renameFile(account, file(), "r${random.nextInt(4)}")
                6 -> folder()?.let { library.renameFolder(account, it, "n${random.nextInt(9)}") }
                7 -> library.setFavorite(account, setOf(file()), random.nextBoolean())
                8 -> {
                    val file = file()
                    val tag = library.observeDetails(account, file).first()?.tags?.randomOrNull(random)
                    if (tag != null) library.removeTag(account, file, tag.id) else library.addTag(account, setOf(file), listOf("T", "t", "É", "é").random(random))
                }
                9 -> library.trash(account, Selection(setOf(file()), setOfNotNull(folder())))
                else -> trashed.randomOrNull(random)?.let {
                    val items = Selection(setOf(FileId(it)), setOf(FolderId(it)))
                    if (random.nextInt(3) == 0) library.requestPurge(account, items) else library.restoreFromTrash(account, items)
                }
            }
        } catch (_: LibraryException) {
            // The random action was not allowed, which changes nothing.
        }
        pass(random.nextLong(3))
    }

    @Test
    fun devicesAgreeAfterAnyMixOfOfflineChanges() = runBlocking {
        repeat(60) { seed ->
            val random = Random(seed)
            // Clocks that disagree by up to an hour.
            val devices = List(3) { Device(random.nextLong(3_600_000)) }
            val versions = List(6) { version("f$it") }
            devices.forEach { it.know(versions) }
            repeat(4) {
                val published = devices.map { device ->
                    repeat(random.nextInt(12)) { device.actAtRandom(random) }
                    device.publish()
                }
                for (device in devices) {
                    val incoming = published.flatten().shuffled(random)
                    // Some of it arrives twice.
                    device.journal.merge(device.account, incoming)
                    device.journal.merge(device.account, incoming.take(5))
                }
            }
            val views = devices.map { it.view() }
            assertEquals(views[0], views[1], "seed $seed")
            assertEquals(views[0], views[2], "seed $seed")
            for (device in devices) assertNull(device.journal.observePending(device.account).first())
            // Every folder can be reached from the top.
            for (id in devices[0].strings("SELECT id AS x FROM folders WHERE trash_root IS NULL")) {
                assertTrue(devices[0].library.observePath(devices[0].account, FolderId(id)).first().isNotEmpty(), "seed $seed")
            }
            // A device that starts from a snapshot sees the same, even if it learns of the files afterwards.
            val fresh = Device(0)
            fresh.journal.merge(fresh.account, devices[1].journal.snapshot(devices[1].account))
            fresh.know(versions.shuffled(random))
            assertEquals(views[0], fresh.view(), "seed $seed")
        }
    }

    @Test
    fun foldersMovedIntoEachOtherStayReachable() = runBlocking {
        val (a, b) = List(2) { Device(0) }
        val x = a.library.createFolder(a.account, null, "x", Instant.fromEpochMilliseconds(0))
        val y = a.library.createFolder(a.account, null, "y", Instant.fromEpochMilliseconds(0))
        b.journal.merge(b.account, a.publish())
        b.pass(50)
        a.library.move(a.account, Selection(folders = setOf(x)), y)
        b.library.move(b.account, Selection(folders = setOf(y)), x)
        val fromA = a.publish()
        a.journal.merge(a.account, b.publish())
        b.journal.merge(b.account, fromA)
        assertEquals(a.view(), b.view())
        assertEquals(listOf("y", "x"), a.library.observePath(a.account, x).first().map { it.name })
    }

    @Test
    fun independentVersionsAreBothKeptAndFlaggedUntilOneIsChosen() = runBlocking {
        val first = version("f", "v1", 1)
        val mine = version("f", "v2", 2, listOf("v1"))
        val theirs = version("f", "v3", 3, listOf("v1"))
        for (order in listOf(listOf(first, mine, theirs), listOf(theirs, mine, first), listOf(mine, first, theirs))) {
            val device = Device(0)
            order.forEach { device.know(listOf(it)) }
            suspend fun details() = device.library.observeDetails(device.account, FileId("f")).first()!!
            assertTrue(details().entry.hasConflict)
            assertEquals(listOf("v3" to true, "v2" to true, "v1" to false), details().versions.map { it.version.id.value to it.isCandidate })
            device.know(listOf(version("f", "v4", 4, listOf("v2", "v3"))))
            assertEquals("v4" to false, details().entry.let { it.version.id.value to it.hasConflict })
            assertEquals(4, details().versions.size)
        }
    }

    @Test
    fun aVersionTheDeleterHadNotSeenSurvivesAndIsFlagged() = runBlocking {
        val first = version("f", "v1", 1)
        val edit = version("f", "v2", 2, listOf("v1"))
        for (order in listOf(0, 1)) {
            val device = Device(0)
            device.know(listOf(first))
            if (order == 0) device.know(listOf(edit))
            device.know(emptyList(), mapOf(FileId("f") to setOf(VersionId("v1"))))
            if (order == 1) device.know(listOf(edit))
            val file = device.library.observeFiles(device.account, FileQuery(FileScope.Everywhere, conflictsOnly = true, limit = 9)).first().single()
            assertEquals("v2", file.version.id.value)
        }
    }

    @Test
    fun aDeletionIsCalledOffIfTheFileWasStillInUseElsewhere() = runBlocking {
        val (a, b) = List(2) { Device(0) }
        val folder = a.library.createFolder(a.account, null, "x", Instant.fromEpochMilliseconds(0))
        listOf(a, b).forEach { it.know(listOf(version("f"), version("g"))) }
        a.library.move(a.account, Selection(setOf(FileId("f"), FileId("g"))), folder)
        b.journal.merge(b.account, a.publish())
        a.library.trash(a.account, Selection(folders = setOf(folder)))
        a.library.requestPurge(a.account, Selection(folders = setOf(folder)))
        assertEquals(2, a.store.filesToPurge(a.account).size)

        // Meanwhile, on the other device, one file is renamed.
        b.pass(100)
        b.library.renameFile(b.account, FileId("f"), "needed")
        a.journal.merge(a.account, b.publish())
        assertEquals(listOf(FileId("g")), a.store.filesToPurge(a.account))
        assertEquals(listOf("needed"), a.library.observeFiles(a.account, FileQuery(FileScope.Trash, limit = 9)).first().map { it.name })

        // Renaming the folder counts as using everything in it.
        b.library.renameFolder(b.account, folder, "keep")
        a.journal.merge(a.account, b.publish())
        assertEquals(emptyList(), a.store.filesToPurge(a.account))
    }

    @Test
    fun anInterruptedEntryIsRepeatedWithTheSameNumber() = runBlocking {
        val a = Device(0)
        a.know(listOf(version("f")))
        a.library.renameFile(a.account, FileId("f"), "one")
        val entry = a.journal.nextEntry(a.account, 10)!!
        assertEquals(entry, a.journal.nextEntry(a.account, 10))
        a.library.renameFile(a.account, FileId("f"), "two")
        assertEquals(1, a.journal.nextEntry(a.account, 10)!!.sequence)
        a.journal.confirmPublished(a.account, 1)
        val next = a.journal.nextEntry(a.account, 10)!!
        assertEquals(2 to listOf("two"), next.sequence.toInt() to next.changes.map { it.value })
        a.journal.confirmPublished(a.account, 2)
        assertNull(a.journal.nextEntry(a.account, 10))
    }

    @Test
    fun aNewContainerReceivesEverythingAgain() = runBlocking {
        val (a, b) = List(2) { Device(0) }
        listOf(a, b).forEach { it.know(listOf(version("f"))) }
        a.library.renameFile(a.account, FileId("f"), "mine")
        b.library.setFavorite(b.account, setOf(FileId("f")), true)
        a.journal.merge(a.account, b.publish())
        a.publish()
        a.store.saveAccount("fake", "me", "box", Instant.fromEpochMilliseconds(0)) // The same one: nothing to do.
        assertNull(a.journal.nextEntry(a.account, 10))
        a.store.saveAccount("fake", "me", "another", Instant.fromEpochMilliseconds(0))
        val entry = a.journal.nextEntry(a.account, 10)!!
        assertEquals(1, entry.sequence)
        val fresh = Device(0)
        fresh.know(listOf(version("f")))
        fresh.journal.merge(fresh.account, entry.changes)
        assertEquals(a.view(), fresh.view())
    }

    @Test
    fun rebuildingALargeLibraryStaysFast() = runBlocking {
        val device = Device(0)
        val count = 50_000
        val changes = (0 until 500).map { Change("d$it", "d.name", "Folder $it", 1, DeviceId("z")) } +
            (0 until count).flatMap {
                listOf(Change("f$it", "f.folder", "d${it % 500}", 1, DeviceId("z")), Change("f$it", "f.favorite", "1", 1, DeviceId("z")))
            }
        val merge = changes.chunked(1_000).map { batch -> measureTime { device.journal.merge(device.account, batch) } }
        val files = (0 until count).chunked(200).map { ids -> measureTime { device.know(ids.map { version("f$it") }) } }
        assertEquals(100, device.library.observeFiles(device.account, FileQuery(FileScope.In(FolderId("d7")), limit = 999)).first().size)
        for ((what, times) in listOf("100,500 changes" to merge, "50,000 files" to files)) {
            // The first batch prepares the statements and is not counted. Medians, because the machine has other work too.
            val some = (times.size - 1) / 5
            val first = times.drop(1).take(some).sorted()[some / 2]
            val last = times.takeLast(some).sorted()[some / 2]
            println("$what: ${times.fold(Duration.ZERO, Duration::plus)}, a batch took $first at first and $last at the end")
            assertTrue(last < first * 4, "$what became slower as the library grew: $first, then $last")
        }
        // Many times what it takes, as test machines can be slow and busy.
        assertTrue((merge + files).fold(Duration.ZERO, Duration::plus) < 5.minutes)
    }
}
