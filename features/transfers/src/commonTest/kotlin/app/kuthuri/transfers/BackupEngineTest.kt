@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.kuthuri.transfers

import app.kuthuri.domain.BackupFilter
import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.BackupRun.Outcome
import app.kuthuri.domain.BackupSource
import app.kuthuri.domain.FileCategory
import app.kuthuri.domain.FileScope
import app.kuthuri.domain.ProfileId
import app.kuthuri.domain.Selection
import app.kuthuri.domain.SourceId
import app.kuthuri.domain.SourceKind
import app.kuthuri.storage.StorageException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent

class BackupEngineTest {
    private fun at(millis: Long) = Instant.fromEpochMilliseconds(millis)

    private suspend fun Device.profile(
        vararg names: String,
        kind: SourceKind = SourceKind.FOLDER,
        filter: BackupFilter = BackupFilter(),
        id: String = "p",
    ): BackupProfile {
        val sources = names.map { BackupSource(SourceId("$id-$it"), kind, it, it) }
        return BackupProfile(ProfileId(id), "Profile", sources, filter).also { backups.save(account().id, it, clock.now()) }
    }

    private suspend fun Device.paths(): Set<String> = files().map { file ->
        (details(file.id)!!.path.map { it.name } + file.name).joinToString("/")
    }.toSet()

    private suspend fun Device.lastRun(profile: BackupProfile) = backups.observeRuns(profile.id).first().first()

    private suspend fun Device.failed(profile: BackupProfile) = backups.observeFailed(profile.id).first()

    @Test
    fun copiesFoldersOnceAndThenOnlyWhatIsNewOrChanged() = test { cloud ->
        val a = Device(this, cloud, "phone")
        val files = mutableMapOf(
            "a.txt" to SourceText("a"), "sub/deep/b.txt" to SourceText("b"), "empty.txt" to SourceText(""),
            ".cache/c.txt" to SourceText("hidden"),
        )
        a.sources["Docs"] = files
        val profile = a.profile("Docs")
        assertEquals(DrainResult.Finished, a.backUp(profile))
        assertEquals(setOf("Backups/phone/Docs/a.txt", "Backups/phone/Docs/sub/deep/b.txt"), a.paths())
        assertEquals(listOf(2, 2, 0), a.lastRun(profile).let { listOf(it.total, it.done, it.failed) })
        assertEquals(2, a.lastRun(profile).bytes)
        assertTrue(a.store.observeJobs(a.account().id).first().isEmpty(), "Backups do not fill the transfer list")

        val sent = cloud.messages.size
        a.backUp(profile)
        assertEquals(sent, cloud.messages.size)
        assertEquals(0, a.lastRun(profile).total)

        files["a.txt"] = SourceText("a, edited", at(6))
        files["sub/deep/b.txt"] = SourceText("b", at(7)) // Touched, but the same.
        files["new.txt"] = SourceText("new")
        files.remove("empty.txt")
        a.backUp(profile)
        assertEquals(3, a.files().size)
        val edited = a.files().single { it.name == "a.txt" }
        assertEquals("a, edited", a.restoredText(a.restore(edited)))
        assertEquals(2, a.details(edited.id)!!.versions.size)
        assertEquals(1, a.details(a.files().single { it.name == "b.txt" }.id)!!.versions.size)
        assertEquals(0, a.stagedCount())
    }

    @Test
    fun respectsWhatTheUserDidInTheLibrary() = test { cloud ->
        val a = Device(this, cloud)
        val files = mutableMapOf("a.txt" to SourceText("a"), "b.txt" to SourceText("b"), "c.txt" to SourceText("c"))
        a.sources["Docs"] = files
        val profile = a.profile("Docs")
        a.backUp(profile)
        val account = a.account().id
        fun named(name: String) = suspend { a.files().single { it.name == name } }
        val folder = named("a.txt")().folderId!!
        a.library.renameFolder(account, folder, "My papers")
        a.library.renameFile(account, named("a.txt")().id, "renamed.txt")
        a.library.move(account, Selection(setOf(named("renamed.txt")().id)), null)
        a.deleteForGood(named("b.txt")(), named("c.txt")())
        a.engine.drain(a.account())

        files["a.txt"] = SourceText("a2", at(6))
        files["c.txt"] = SourceText("c2", at(6))
        files["d.txt"] = SourceText("d")
        files.remove("b.txt") // Gone here too, which changes nothing.
        a.backUp(profile)
        val place = "Backups/test/My papers"
        assertEquals(setOf("renamed.txt", "$place/c.txt", "$place/d.txt"), a.paths())
        files.clear()
        a.backUp(profile)
        assertEquals(3, a.files().size)
    }

    @Test
    fun aReinstalledDeviceRecognisesItsPhotosWhereverTheyAreNow() = test { cloud ->
        val before = Device(this, cloud, "phone")
        val photos = mutableMapOf("1.jpg" to SourceText("img one"), "2.jpg" to SourceText("img two"), "3.jpg" to SourceText("img 3"))
        before.sources["Camera"] = photos
        before.backUp(before.profile("Camera", kind = SourceKind.PHOTOS))
        val account = before.account().id
        val album = before.library.createFolder(account, null, "Holiday", before.clock.now())
        val (one, two) = listOf("1.jpg", "2.jpg").map { name -> before.files().single { it.name == name }.id }
        before.library.move(account, Selection(setOf(one)), album)
        before.library.trash(account, Selection(setOf(two)))
        before.sync()

        val after = Device(this, cloud, "phone")
        after.sources["Camera"] = photos
        photos["4.jpg"] = SourceText("img 4")
        after.backUp(after.profile("Camera", kind = SourceKind.PHOTOS))
        assertEquals(1, after.provider.uploads)
        assertEquals(setOf("Holiday/1.jpg", "Backups/phone/Camera/3.jpg", "Backups/phone/Camera/4.jpg"), after.paths())
        assertEquals(1, after.files(FileScope.Trash).size)
    }

    @Test
    fun aFileChangedOnTwoDevicesIsFlaggedNotOverwritten() = test { cloud ->
        val (a, b) = listOf(Device(this, cloud, "a"), Device(this, cloud, "b"))
        val files = mutableMapOf("plan.txt" to SourceText("first"))
        a.sources["Docs"] = files
        val profile = a.profile("Docs")
        a.backUp(profile)
        b.sync()
        b.engine.enqueueUpload(b.account().id, UploadSource("x", "text/plain", null) { okio.Buffer().writeUtf8("from b") }, replaces = b.files().single())
        b.engine.drain(b.account())
        files["plan.txt"] = SourceText("from a", at(6))
        a.backUp(profile)
        assertTrue(a.files().single().hasConflict)
        assertEquals(3, a.details(a.files().single().id)!!.versions.size)
    }

    @Test
    fun stoppingMidwayLosesNothing() = test { cloud ->
        val a = Device(this, cloud)
        a.sources["Docs"] = (1..4).associate { "$it.txt" to SourceText("text $it", at(-it.toLong())) }.toMutableMap()
        a.sources["Other"] = mutableMapOf("o.txt" to SourceText("other"))
        val profile = a.profile("Docs")
        val other = a.profile("Other", id = "q")
        val reached = CompletableDeferred<Unit>()
        a.provider.beforeUpload = { if (it == 2) { reached.complete(Unit); FakeProvider.hang() } }
        val running = launch { a.backUp(profile) }
        reached.await()
        running.cancel()
        runCurrent()
        assertEquals(Outcome.STOPPED, a.lastRun(profile).outcome)
        assertEquals(1, a.lastRun(profile).done)

        // Neither the user's own transfers nor another profile, which may allow mobile data, may send its files.
        a.restart()
        a.engine.drain(a.account())
        a.backUp(other)
        assertEquals(setOf("1.txt", "o.txt"), a.files().map { it.name }.toSet())
        assertEquals(1, a.stagedCount())

        a.backUp(profile)
        assertEquals(5, a.files().size)
        assertEquals(listOf(3, 3), a.lastRun(profile).let { listOf(it.total, it.done) })
        assertEquals(6, a.provider.uploads)
    }

    @Test
    fun givesUpOnAFileButNotOnTheRest() = test { cloud ->
        val a = Device(this, cloud)
        val files = mutableMapOf(
            "bad.txt" to SourceText("bad", isUnreadable = true), "big.txt" to SourceText("x".repeat(1_001)), "ok.txt" to SourceText("ok"),
        )
        a.sources["Docs"] = files
        val profile = a.profile("Docs", "Gone")
        a.backUp(profile)
        assertEquals(listOf("ok.txt"), a.files().map { it.name })
        assertEquals(listOf("bad.txt", "big.txt"), a.failed(profile).map { it.name })
        assertEquals("Gone: not there", a.lastRun(profile).message)
        assertEquals(Outcome.COMPLETED, a.lastRun(profile).outcome)

        assertEquals(listOf(1, 1, 0), List(3) { a.backUp(profile).let { _ -> a.lastRun(profile).failed } })
        files["bad.txt"] = files.getValue("bad.txt").copy(isUnreadable = false)
        a.backUp(profile)
        assertEquals(1, a.files().size)
        a.backups.retryFailed(profile.id)
        a.backUp(profile)
        assertEquals(2, a.files().size)
        files.remove("big.txt")
        a.backUp(profile)
        assertTrue(a.failed(profile).isEmpty())
    }

    @Test
    fun waitsForSpaceWithoutGivingUpOnAFile() = test { cloud ->
        val a = Device(this, cloud)
        a.sources["Docs"] = mutableMapOf("large.txt" to SourceText("x".repeat(500)), "small.txt" to SourceText("s"))
        val profile = a.profile("Docs")
        a.freeBytes = (100L shl 20) + 100
        repeat(5) { assertIs<DrainResult.RetryLater>(a.backUp(profile)) }
        assertEquals(listOf("small.txt"), a.files().map { it.name })
        assertEquals(emptyList(), a.failed(profile))
        assertTrue("free space" in a.lastRun(profile).message!!)
        a.freeBytes = Long.MAX_VALUE
        assertEquals(DrainResult.Finished, a.backUp(profile))
        assertEquals(2, a.files().size)
    }

    @Test
    fun pausesWhenTheConnectionIsTheProblem() = test { cloud ->
        val a = Device(this, cloud)
        a.sources["Docs"] = (1..9).associate { "$it.txt" to SourceText("text $it") }.toMutableMap()
        val profile = a.profile("Docs")
        a.provider.beforeUpload = { throw StorageException.Transient("connection lost") }
        assertIs<DrainResult.RetryLater>(a.backUp(profile))
        assertEquals(3, a.lastRun(profile).failed)
        a.provider.beforeUpload = { throw StorageException.RateLimited(2.hours) }
        assertEquals(DrainResult.RetryLater(2.hours), a.backUp(profile))
        a.provider.beforeUpload = { throw StorageException.Unauthorized("signed out") }
        assertEquals(DrainResult.SignedOut, a.backUp(profile))
        a.provider.beforeUpload = {}
        assertEquals(DrainResult.Finished, a.backUp(profile))
        assertEquals(9, a.files().size)
    }

    @Test
    fun repairsContentThatDisappeared() = test { cloud ->
        val a = Device(this, cloud)
        a.sources["Docs"] = mutableMapOf("a.txt" to SourceText("a"))
        val profile = a.profile("Docs")
        a.backUp(profile)
        a.library.renameFile(a.account().id, a.files().single().id, "b.txt")
        cloud.messages.removeAll { it.content != null }
        delay(1)
        a.sync.sync(a.account(), complete = true)
        assertEquals(false, a.files().single().isAvailable)
        a.backUp(profile)
        val file = a.files().single()
        assertEquals("b.txt" to "a", file.name to a.restoredText(a.restore(file)))
        assertEquals(1, a.details(file.id)!!.versions.size)
    }

    @Test
    fun changingAProfileWithdrawsWhatItNoLongerCovers() = test { cloud ->
        val a = Device(this, cloud)
        a.sources["Docs"] = mutableMapOf("a.txt" to SourceText("a"))
        val profile = a.profile("Docs")
        a.provider.beforeUpload = { throw StorageException.Unauthorized("signed out") }
        a.backUp(profile)
        assertEquals(1, a.stagedCount())
        a.backups.save(a.account().id, profile.copy(isEnabled = false), a.clock.now())
        a.provider.beforeUpload = {}
        a.backUp(profile)
        a.engine.drain(a.account())
        assertEquals(0 to 0, a.stagedCount() to a.files().size)
        a.backups.save(a.account().id, profile, a.clock.now())
        a.backUp(profile)
        a.backups.delete(profile.id)
        assertEquals(1, a.files().size)
        assertTrue(a.backups.observeStatus(a.account().id).first().isEmpty())
        assertEquals(DrainResult.Finished, a.backUp(profile))
        assertNull(a.backups.state(app.kuthuri.domain.BackupItemId(profile.sources[0].id, "a.txt")))
    }

    @Test
    fun filtersByTypeAndPattern() {
        val filter = BackupFilter(setOf(FileCategory.DOCUMENT), listOf("*.pdf", "note?.txt"), listOf(".*", "draft*", "Old (1)"))
        val matches = filter.matcher()
        assertTrue(matches(emptyList(), "Report.PDF", "application/pdf"))
        assertTrue(matches(listOf("Old"), "note1.txt", "text/plain"))
        assertTrue(!matches(emptyList(), "note12.txt", "text/plain"))
        assertTrue(!matches(emptyList(), "Draft.pdf", "application/pdf"))
        assertTrue(!matches(listOf("x", "old (1)"), "a.pdf", "application/pdf"))
        assertTrue(!matches(listOf(".thumbs"), "a.pdf", "application/pdf"))
        assertTrue(!matches(emptyList(), "a.pdf", "image/png"))
    }

    /** iOS does not say how large a photo is until it is read. */
    @Test
    fun backsUpFilesOfUnknownSizeOnce() = test { cloud ->
        val a = Device(this, cloud, "phone")
        val photo = SourceText("photo", hidesSize = true)
        a.sources["Camera"] = mutableMapOf("1.jpg" to photo)
        val profile = a.profile("Camera")
        assertEquals(DrainResult.Finished, a.backUp(profile))
        assertEquals(1 to 5L, a.lastRun(profile).let { it.done to it.bytes })
        a.backUp(profile)
        assertEquals(0, a.lastRun(profile).total)
        a.sources["Camera"]!!["1.jpg"] = photo.copy(text = "edited", modifiedAt = at(9))
        a.backUp(profile)
        assertEquals(6L, a.files().single().version.sizeBytes)
    }
}
