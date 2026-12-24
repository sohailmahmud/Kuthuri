package app.kuthuri.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.kuthuri.domain.AccountId
import app.kuthuri.domain.ContentHash
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.FileCategory
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileQuery
import app.kuthuri.domain.FileScope
import app.kuthuri.domain.FileSort
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.FolderId
import app.kuthuri.domain.LibraryCounts
import app.kuthuri.domain.LibraryException
import app.kuthuri.domain.LibraryException.Reason
import app.kuthuri.domain.MediaInfo
import app.kuthuri.domain.RemoteObject
import app.kuthuri.domain.RemoteRef
import app.kuthuri.domain.Selection
import app.kuthuri.domain.Usage
import app.kuthuri.domain.VersionId
import java.io.File
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlin.time.measureTime
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

class LibraryTest {
    private val now = Instant.fromEpochMilliseconds(1_000)
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, foreignKeys())
        .also { KuthuriDatabase.Schema.create(it) }
    private val db = KuthuriDatabase(driver)
    private val store = SqlIndexStore(db, Dispatchers.Unconfined)
    private val library = SqlFileLibrary(db, driver, Dispatchers.Unconfined)
    private val account: AccountId = runBlocking { store.saveAccount("fake", "me", "box", now).id }

    private fun foreignKeys() = Properties().apply { put("foreign_keys", "true") }

    private fun version(name: String, size: Long = 1, mime: String = "text/plain", at: Long = 0) = FileVersion(
        VersionId(Uuid.random().toString()), FileId(Uuid.random().toString()), name, mime,
        ContentHash(size.toString(16).padStart(64, '0')), size, null, Instant.fromEpochMilliseconds(at), DeviceId("d"),
    )

    private suspend fun add(vararg versions: FileVersion) =
        store.record(account, versions.toList(), emptyList(), emptyMap(), now)

    private suspend fun add(name: String): FileId = version(name).also { add(it) }.fileId

    private suspend fun list(query: FileQuery) = library.observeFiles(account, query).first()

    private suspend fun names(scope: FileScope = FileScope.Everywhere, text: String = "") =
        list(FileQuery(scope, text, limit = 100)).map { it.name }

    private suspend fun folder(name: String, parent: FolderId? = null) =
        library.createFolder(account, parent, name, now)

    private suspend fun folders(parent: FolderId? = null) = library.observeFolders(account, parent).first().map { it.name }

    private suspend fun assertFails(reason: Reason, block: suspend () -> Unit) =
        assertEquals(reason, assertFailsWith<LibraryException> { block() }.reason)

    private fun test(block: suspend () -> Unit) = runBlocking { block() }

    @Test
    fun folderNamesAreCheckedAndUniqueAmongSiblings() = test {
        val docs = folder(" Docs ")
        assertEquals(listOf("Docs"), folders())
        assertFails(Reason.NAME_TAKEN) { folder("docs") }
        folder("docs", docs)
        for (bad in listOf("", "  ", "..", "a/b", "a\nb", "x".repeat(256))) assertFails(Reason.INVALID_NAME) { folder(bad) }
        assertFails(Reason.NOT_FOUND) { folder("x", FolderId("nowhere")) }
        library.renameFolder(account, docs, "DOCS") // Changing only the case is not a clash with itself.
        assertEquals(listOf("DOCS"), folders())
    }

    @Test
    fun countsWhatIsInEachPlaceAndListsEveryFolder() = test {
        val a = folder("a")
        val b = folder("b", a)
        val (inA, inB, top) = List(3) { add("$it") }
        library.move(account, Selection(setOf(inA)), a)
        library.move(account, Selection(setOf(inB)), b)
        library.setFavorite(account, setOf(inA, top), true)
        assertEquals(LibraryCounts(mapOf(a to 1, b to 1), favorites = 2), library.observeCounts(account).first())
        assertEquals(listOf("a", "b"), library.observeAllFolders(account).first().map { it.name })
        library.trash(account, Selection(setOf(top), setOf(b)))
        // The file inside a folder in the trash is part of it.
        assertEquals(LibraryCounts(mapOf(a to 1), favorites = 1, trash = 2), library.observeCounts(account).first())
        assertEquals(listOf("a"), library.observeAllFolders(account).first().map { it.name })
        library.emptyTrash(account)
        assertEquals(0, library.observeCounts(account).first().trash)
    }

    @Test
    fun foldersCannotBeMovedIntoThemselvesAndAFailedMoveChangesNothing() = test {
        val a = folder("a")
        val b = folder("b", a)
        val c = folder("c", b)
        val file = add("f")
        assertFails(Reason.FOLDER_INTO_ITSELF) { library.move(account, Selection(setOf(file), setOf(a)), c) }
        assertFails(Reason.FOLDER_INTO_ITSELF) { library.move(account, Selection(folders = setOf(a)), a) }
        assertEquals(listOf("f"), names(FileScope.In(null)))
        library.move(account, Selection(setOf(file), setOf(c)), null)
        assertEquals(listOf("a", "c"), folders())
        assertEquals(listOf("a", "b"), library.observePath(account, b).first().map { it.name })
    }

    @Test
    fun filesAreNumberedWhenTheirNameIsTaken() = test {
        val target = folder("t")
        val first = add("a.tar.gz")
        library.move(account, Selection(setOf(first)), target)
        library.move(account, Selection(setOf(add("A.tar.gz"))), target)
        assertEquals(listOf("A.tar (2).gz", "a.tar.gz"), names(FileScope.In(target)))
        assertFails(Reason.NAME_TAKEN) { library.renameFile(account, first, "a.tar (2).gz") }
        library.move(account, Selection(setOf(add(".hidden"), add(".hidden"))), target)
        assertTrue(".hidden (2)" in names(FileScope.In(target)))
    }

    @Test
    fun trashingAFolderTakesItsContentsAndRestoringBringsThemBack() = test {
        val a = folder("a")
        val b = folder("b", a)
        val inner = add("inner")
        val earlier = add("earlier")
        library.move(account, Selection(setOf(inner, earlier)), b)
        library.trash(account, Selection(setOf(earlier)))
        library.trash(account, Selection(folders = setOf(a)))

        assertEquals(emptyList(), names())
        assertEquals(listOf("earlier"), names(FileScope.Trash))
        assertEquals(listOf("a"), library.observeTrashedFolders(account).first().map { it.name })

        // Its own folder is still in the trash, so this one goes to the top level.
        library.restoreFromTrash(account, Selection(setOf(earlier)))
        assertEquals(listOf("earlier"), names(FileScope.In(null)))

        folder("A") // Takes the name meanwhile.
        library.restoreFromTrash(account, Selection(folders = setOf(a)))
        assertEquals(listOf("A", "a (2)"), folders())
        assertEquals(listOf("inner"), names(FileScope.In(b)))
    }

    @Test
    fun purgingReachesEverythingInATrashedFolderAndCannotBeUndone() = test {
        val a = folder("a")
        val inner = add("inner")
        val live = add("live")
        library.move(account, Selection(setOf(inner)), a)
        library.trash(account, Selection(folders = setOf(a)))
        library.requestPurge(account, Selection(setOf(live), setOf(a))) // "live" is not in the trash.
        assertEquals(listOf(inner), store.filesToPurge(account))
        library.restoreFromTrash(account, Selection(setOf(inner), setOf(a)))
        assertEquals(listOf("live"), names())
        library.trash(account, Selection(setOf(live)))
        library.emptyTrash(account)
        assertEquals(setOf(inner, live), store.filesToPurge(account).toSet())
        assertEquals(emptyList(), names(FileScope.Trash))
    }

    @Test
    fun searchMatchesPartsOfNamesAndTagsInAnyScript() = test {
        val receipt = add("IMG_2024 Résumé.PDF")
        add("কুঠুরি ছবি.jpg")
        add("100%_done.txt")
        library.addTag(account, setOf(receipt), "Work")
        assertEquals(listOf("IMG_2024 Résumé.PDF"), names(text = "RÉSU img"))
        assertEquals(listOf("কুঠুরি ছবি.jpg"), names(text = "ঠুরি"))
        assertEquals(listOf("100%_done.txt"), names(text = "%_"))
        assertEquals(listOf("IMG_2024 Résumé.PDF"), names(text = "work pdf"))
        assertEquals(emptyList(), names(text = "' OR 1=1 --"))
        library.renameFile(account, receipt, "cv.pdf")
        assertEquals(listOf("cv.pdf"), names(text = "work"))
        assertEquals(emptyList(), names(text = "résumé"))
    }

    @Test
    fun tagsAreSharedByNameAndVanishWhenUnused() = test {
        val a = add("a")
        val b = add("b")
        library.addTag(account, setOf(a), "Trip")
        library.addTag(account, setOf(b), "trip")
        val tag = library.observeTags(account).first().single()
        assertEquals(2, list(FileQuery(FileScope.Everywhere, tagId = tag.id, limit = 9)).size)
        library.removeTag(account, a, tag.id)
        assertEquals(listOf("b"), list(FileQuery(FileScope.Everywhere, tagId = tag.id, limit = 9)).map { it.name })
        store.forgetFile(account, b)
        assertEquals(emptyList(), library.observeTags(account).first())
    }

    @Test
    fun filtersSortsAndReportsDetails() = test {
        val photo = version("b.jpg", 30, "image/jpeg", at = 1)
        val note = version("a.txt", 20, at = 3)
        val sheet = version("c.xlsx", 10, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", at = 2)
        store.record(account, listOf(photo, note, sheet), listOf(RemoteObject(RemoteRef("r"), photo.hash, 30)), emptyMap(), now)
        suspend fun order(sort: FileSort, down: Boolean = false) =
            list(FileQuery(FileScope.In(null), sort = sort, descending = down, limit = 9)).joinToString("") { it.name.take(1) }
        assertEquals("abc", order(FileSort.NAME))
        assertEquals("cba", order(FileSort.NAME, down = true))
        assertEquals("bca", order(FileSort.ADDED))
        assertEquals("cab", order(FileSort.SIZE))
        val documents = list(FileQuery(FileScope.Everywhere, category = FileCategory.DOCUMENT, limit = 9))
        assertEquals(listOf("a.txt", "c.xlsx"), documents.map { it.name })

        library.setFavorite(account, setOf(photo.fileId), true)
        val favorite: FileEntry = list(FileQuery(FileScope.Everywhere, favoritesOnly = true, limit = 9)).single()
        assertTrue(favorite.isAvailable && favorite.isFavorite)
        val docs = folder("docs")
        library.move(account, Selection(setOf(photo.fileId)), docs)
        assertEquals(listOf("docs"), library.observeDetails(account, photo.fileId).first()!!.path.map { it.name })
        assertEquals(1, list(FileQuery(FileScope.Everywhere, limit = 1)).size)
    }

    @Test
    fun upgradingFromTheFirstReleaseKeepsFiles() {
        val file = File.createTempFile("kuthuri", ".db")
        try {
            // The recorded schema of version 1.
            File("src/commonMain/sqldelight/databases/1.db").copyTo(file, overwrite = true)
            val old = JdbcSqliteDriver("jdbc:sqlite:${file.path}", foreignKeys())
            fun run(sql: String) = old.execute(null, sql, 0)
            run("INSERT INTO accounts VALUES ('acc', 'telegram', '1', 'box', NULL, 1)")
            run("INSERT INTO files VALUES ('f', 'acc')")
            for ((id, name, at) in listOf(Triple("v1", "old.txt", 1), Triple("v2", "Photo.JPG", 2))) {
                run("INSERT INTO file_versions VALUES ('$id', 'acc', 'f', '$name', 'image/jpeg', '${"a".repeat(64)}', 7, NULL, $at, 'd')")
            }
            KuthuriDatabase.Schema.migrate(old, 1, KuthuriDatabase.Schema.version)
            val upgraded = SqlFileLibrary(KuthuriDatabase(old), old, Dispatchers.Unconfined)
            val query = FileQuery(FileScope.In(null), "photo", FileCategory.IMAGE, limit = 9)
            val entry = runBlocking { upgraded.observeFiles(AccountId("acc"), query).first() }.single()
            assertEquals("Photo.JPG" to "v2", entry.name to entry.version.id.value)
            assertEquals(2L, old.executeQuery(null, "SELECT shown_at FROM files", { it.next(); QueryResult.Value(it.getLong(0)) }, 0).value)
            old.close()
        } finally {
            file.delete()
        }
    }

    @Test
    fun upgradingFromTheSecondReleaseSharesTheOrganisationMadeSoFar() {
        val file = File.createTempFile("kuthuri", ".db")
        try {
            File("src/commonMain/sqldelight/databases/2.db").copyTo(file, overwrite = true)
            val old = JdbcSqliteDriver("jdbc:sqlite:${file.path}", foreignKeys())
            fun run(sql: String) = old.execute(null, sql, 0)
            run("INSERT INTO accounts VALUES ('acc', 'telegram', '1', 'box', 5, 1)")
            run("INSERT INTO folders VALUES ('top', 'acc', NULL, 'Top', 1, NULL), ('sub', 'acc', 'top', 'Sub', 2, NULL)")
            for ((id, name, rest) in listOf(
                Triple("f1", "renamed.txt", "'sub', 1, NULL"), Triple("f2", "f2.txt", "NULL, 0, 'f2'"),
            )) {
                run("INSERT INTO files(id, account_id, name, current_version_id, search_text, folder_id, favorite, trash_root, added_at) " +
                    "VALUES ('$id', 'acc', '$name', 'v$id', '', $rest, 7)")
                run("INSERT INTO file_versions(id, account_id, file_id, name, mime_type, sha256, size_bytes, created_at, device_id) " +
                    "VALUES ('v$id', 'acc', '$id', '$id.txt', 'text/plain', '${"a".repeat(64)}', 7, 7, 'd')")
            }
            run("INSERT INTO tags VALUES ('t', 'acc', 'Été')")
            run("INSERT INTO file_tags VALUES ('acc', 'f1', 't')")
            KuthuriDatabase.Schema.migrate(old, 2, KuthuriDatabase.Schema.version)

            val upgraded = KuthuriDatabase(old)
            val acc = AccountId("acc")
            runBlocking {
                val changes = SqlSyncJournal(upgraded, Dispatchers.Unconfined).nextEntry(acc, 100)!!.changes
                // A second device that knows the files but not how they were organised.
                store.record(account, listOf(version("f1.txt").copy(VersionId("vf1"), FileId("f1")), version("f2.txt").copy(VersionId("vf2"), FileId("f2"))), emptyList(), emptyMap(), now)
                SqlSyncJournal(db, Dispatchers.Unconfined).merge(account, changes)
                assertEquals(listOf("renamed.txt"), names(FileScope.In(FolderId("sub")), "été"))
                assertEquals(listOf("f2.txt"), names(FileScope.Trash))
                assertEquals(listOf("Top", "Sub"), library.observePath(account, FolderId("sub")).first().map { it.name })
                val here = SqlFileLibrary(upgraded, old, Dispatchers.Unconfined)
                here.removeTag(acc, FileId("f1"), here.observeTags(acc).first().single().id)
                assertEquals(emptyList(), here.observeTags(acc).first())
            }
            old.close()
        } finally {
            file.delete()
        }
    }

    /** The blueprint's targets are 200 ms to list and 500 ms to search on a phone; this allows a quarter of each. */
    @Test
    fun staysFastWithAHundredThousandFiles() = test {
        val mimes = listOf("image/jpeg", "video/mp4", "text/plain")
        (0 until 100_000).chunked(10_000).forEach { chunk ->
            add(*chunk.map { version("IMG_${it * 7919 % 100_000} holiday.jpg", it + 1L, mimes[it % 3], it.toLong()) }.toTypedArray())
        }
        suspend fun check(label: String, limit: Duration, query: FileQuery) {
            list(query)
            val time = (1..5).map { measureTime { list(query) } }.sorted()[2]
            println("$label: $time")
            assertTrue(time < limit, "$label took $time")
        }
        val top = FileScope.In(null)
        check("timeline", 50.milliseconds, FileQuery(FileScope.Everywhere, mediaOnly = true, sort = FileSort.SHOWN, descending = true, limit = 200))
        val statistics = SqlStatisticsStore(db, Dispatchers.Unconfined)
        val time = measureTime { assertEquals(100_000, statistics.load(account).byCategory.values.sumOf { it.count }) }
        println("statistics: $time")
        assertTrue(time < 2_000.milliseconds)
        check("by name", 50.milliseconds, FileQuery(top, limit = 200))
        check("by date", 50.milliseconds, FileQuery(top, sort = FileSort.ADDED, descending = true, limit = 200))
        check("videos", 50.milliseconds, FileQuery(top, category = FileCategory.VIDEO, limit = 200))
        check("search, many", 125.milliseconds, FileQuery(FileScope.Everywhere, "holiday", limit = 200))
        check("search, none", 125.milliseconds, FileQuery(FileScope.Everywhere, "zzz", limit = 200))
        check("same name", 50.milliseconds, FileQuery(FileScope.Everywhere, "img_9999", limit = 200))
        val plan = driver.executeQuery(null, "SELECT count(*) FROM files", { it.next(); QueryResult.Value(it.getLong(0)) }, 0)
        assertEquals(100_000, plan.value)
    }

    @Test
    fun theTimelineUsesTheTimeAPhotoWasTaken() = test {
        fun photo(name: String, taken: Long?, modified: Long?, added: Long) = version(name, mime = "image/jpeg", at = added).copy(
            modifiedAt = modified?.let(Instant::fromEpochMilliseconds),
            media = taken?.let { MediaInfo(takenAt = Instant.fromEpochMilliseconds(it)) },
        )
        add(photo("taken", 5, 90, 90), photo("modified", null, 7, 90), photo("added", null, null, 6), version("text", at = 8))
        val query = FileQuery(FileScope.Everywhere, mediaOnly = true, sort = FileSort.SHOWN, descending = true, limit = 9)
        assertEquals(listOf("modified", "added", "taken"), list(query).map { it.name })
    }

    @Test
    fun vaultFilesAreOnlyInTheVaultAndCountedApart() = test {
        val hidden = version("", size = 30, mime = "application/octet-stream").copy(sealed = "x")
        val first = version("a.txt", size = 5)
        add(hidden, first, version("copy.txt", size = 5), version("b.jpg", size = 7, mime = "image/jpeg"))
        add(version("a.txt", size = 9, at = 1).copy(fileId = first.fileId, parents = listOf(first.id)))
        val gone = add("gone.txt")
        library.trash(account, Selection(setOf(gone)))
        for (scope in listOf(FileScope.Everywhere, FileScope.In(null), FileScope.Trash)) {
            assertTrue(list(FileQuery(scope, limit = 9)).none { it.id == hidden.fileId })
        }
        assertEquals(listOf(hidden.fileId), list(FileQuery(FileScope.Vault, limit = 9)).map { it.id })

        val statistics = SqlStatisticsStore(db, Dispatchers.Unconfined).load(account)
        assertEquals(mapOf(FileCategory.DOCUMENT to Usage(2, 14), FileCategory.IMAGE to Usage(1, 7)), statistics.byCategory)
        assertEquals(Usage(1, 30), statistics.vault)
        assertEquals(Usage(1, 1), statistics.trash)
        assertEquals(Usage(1, 5), statistics.oldVersions)
        assertEquals(Usage(1, 5), statistics.duplicates)
    }

    /** Files other devices named alike keep their names, so that every device shows the same ones. */
    @Test
    fun manyFilesWithOneNameStayFastAndAreNumberedOnceMovedHere() = test {
        val target = folder("t")
        val files = Array(5_000) { version("image.jpg") }
        val time = measureTime {
            add(*files)
            assertEquals(setOf("image.jpg"), list(FileQuery(FileScope.In(null), limit = 9_999)).map { it.name }.toSet())
            library.move(account, Selection(files.map { it.fileId }.toSet()), target)
        }
        println("5,000 equal names: $time")
        assertEquals(5_000, list(FileQuery(FileScope.In(target), limit = 9_999)).map { it.name }.toSet().size)
        assertTrue(time < 20_000.milliseconds)
    }
}
