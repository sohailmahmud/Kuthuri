package app.kuthuri.transfers

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.kuthuri.database.KuthuriDatabase
import app.kuthuri.database.SqlFileLibrary
import app.kuthuri.database.SqlIndexStore
import app.kuthuri.domain.Account
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.AuthState
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.FileQuery
import app.kuthuri.domain.FileScope
import app.kuthuri.domain.FolderId
import app.kuthuri.domain.JobId
import app.kuthuri.domain.MediaInfo
import app.kuthuri.domain.Selection
import app.kuthuri.domain.TransferOutcome
import app.kuthuri.domain.TransferState
import app.kuthuri.storage.StorageException
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TransferEngineTest {
    private class TestClock(private val scope: TestScope) : Clock {
        override fun now() = Instant.fromEpochMilliseconds(1_800_000_000_000 + scope.testScheduler.currentTime)
    }

    /** Real files under a private root, addressed by short absolute paths. */
    private class RootedFileSystem(private val root: Path) : ForwardingFileSystem(SYSTEM) {
        override fun onPathParameter(path: Path, functionName: String, parameterName: String) =
            root / path.toString().removePrefix("/")

        override fun onPathResult(path: Path, functionName: String) =
            ("/" + path.toString().removePrefix(root.toString()).removePrefix("/")).toPath()
    }

    private class Device(scope: TestScope, cloud: FakeCloud) {
        val clock = TestClock(scope)
        private val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val fs: FileSystem =
            RootedFileSystem(kotlin.io.path.createTempDirectory("kuthuri").toFile().apply { deleteOnExit() }.toOkioPath())
        private val driver = JdbcSqliteDriver(
            JdbcSqliteDriver.IN_MEMORY,
            Properties().apply { put("foreign_keys", "true") },
        ).also { KuthuriDatabase.Schema.create(it) }
        private val db = KuthuriDatabase(driver)
        val store = SqlIndexStore(db, dispatcher)
        val library = SqlFileLibrary(db, driver, dispatcher)
        val provider = FakeProvider(cloud, fs)
        val recovery = IndexRecovery(provider, store, clock)
        val previews = PreviewStore(provider, store, fs, "/previews".toPath(), dispatcher)

        /** Pretends that text starting with "img" is a picture. */
        private val inspector = MediaInspector { file, _, preview ->
            val text = fs.read(file) { readUtf8() }
            if (text.startsWith("img")) {
                fs.write(preview) { writeUtf8("preview of $text") }
                MediaInfo(width = 4, height = 3)
            } else {
                null
            }
        }
        var engine = newEngine()

        /** What a process restart leaves: the database and files, but no in-memory state. */
        fun newEngine() = TransferEngine(
            provider, store, store, recovery, previews, inspector, fs, "/staging".toPath(), "/restored".toPath(), "test", clock, dispatcher,
        )

        suspend fun account(): Account = store.saveAccount("fake", "user", "box", clock.now())

        suspend fun add(name: String, content: String, folder: FolderId? = null): JobId = engine.enqueueUpload(
            account().id,
            UploadSource(name, "text/plain", null) { Buffer().writeUtf8(content) },
            folder,
        )

        suspend fun upload(name: String, content: String, folder: FolderId? = null): JobId =
            add(name, content, folder).also { engine.drain(account()) }

        suspend fun job(id: JobId) = assertNotNull(store.find(id))

        suspend fun files(scope: FileScope = FileScope.Everywhere): List<FileEntry> =
            library.observeFiles(account().id, FileQuery(scope, limit = 100)).first()

        suspend fun deleteForGood(vararg files: FileEntry) {
            val items = Selection(files.map { it.id }.toSet())
            library.trash(account().id, items)
            library.requestPurge(account().id, items)
        }

        suspend fun restore(file: FileEntry): JobId =
            engine.enqueueRestore(account().id, file.version.id).also { engine.drain(account()) }

        suspend fun restoredText(id: JobId): String = fs.read(job(id).localPath.toPath()) { readUtf8() }

        fun stagedCount() = fs.listOrNull("/staging".toPath()).orEmpty().size
    }

    private fun test(block: suspend TestScope.(FakeCloud) -> Unit) =
        runTest { block(FakeCloud(TestClock(this))) }

    @Test
    fun uploadsIndexesAndRestoresIdenticalContent() = test { cloud ->
        val a = Device(this, cloud)
        val up = a.upload("notes.txt", "hello")
        assertEquals(TransferOutcome.UPLOADED, a.job(up).outcome)
        assertEquals(0, a.stagedCount())
        val file = a.files().single()
        assertTrue(file.isAvailable)
        assertEquals("hello", a.restoredText(a.restore(file)))
    }

    @Test
    fun sameContentIsSentOnceAndEveryNameSurvivesOnAnotherDevice() = test { cloud ->
        val a = Device(this, cloud)
        a.upload("one.txt", "same")
        assertEquals(TransferOutcome.ALREADY_STORED, a.job(a.upload("one.txt", "same")).outcome)
        assertEquals(TransferOutcome.REFERENCED, a.job(a.upload("two.txt", "same")).outcome)
        assertEquals(1, a.provider.uploads)

        val b = Device(this, cloud)
        assertEquals(2, b.recovery.run(b.account()).entries)
        assertEquals(setOf("one.txt", "two.txt"), b.files().map { it.version.name }.toSet())
        for (file in b.files()) assertEquals("same", b.restoredText(b.restore(file)))
        // The rebuilt index also prevents a second device from uploading the content again.
        assertEquals(TransferOutcome.REFERENCED, b.job(b.upload("three.txt", "same")).outcome)
        assertEquals(0, b.provider.uploads)
    }

    @Test
    fun recoveryIsRepeatable() = test { cloud ->
        val a = Device(this, cloud)
        a.upload("x", "1")
        repeat(2) { a.recovery.run(a.account()) }
        assertEquals(1, a.files().size)
    }

    @Test
    fun reuploadsWhenTheRemoteCopyWasDeletedAndRepairsTheSameEntry() = test { cloud ->
        val a = Device(this, cloud)
        a.upload("x", "1")
        cloud.messages.clear()
        testScheduler.advanceTimeBy(1_000)
        assertEquals(1, a.recovery.run(a.account()).newlyMissing)
        assertFalse(a.files().single().isAvailable)
        assertEquals(TransferOutcome.UPLOADED, a.job(a.upload("x", "1")).outcome)
        assertTrue(a.files().single().isAvailable)
    }

    @Test
    fun aPartialScanNeverMarksFilesMissing() = test { cloud ->
        val a = Device(this, cloud)
        a.upload("x", "1")
        a.upload("y", "2")
        testScheduler.advanceTimeBy(1_000)
        a.provider.enumerateFailsAfter = 1
        assertFailsWith<StorageException.Transient> { a.recovery.run(a.account()) }
        assertTrue(a.files().all { it.isAvailable })
        assertNull(a.account().lastFullScanAt)
    }

    @Test
    fun stoppingTheWorkerMidUploadResumesFromTheStagedCopy() = test { cloud ->
        val a = Device(this, cloud)
        val reached = CompletableDeferred<Unit>()
        a.provider.beforeUpload = {
            if (it == 1) {
                reached.complete(Unit)
                FakeProvider.hang()
            }
        }
        val id = a.add("x", "1")
        val process = launch { a.engine.drain(a.account()) }
        reached.await()
        assertEquals(TransferState.RUNNING, a.job(id).state)
        process.cancelAndJoin()

        a.engine = a.newEngine()
        assertEquals(DrainResult.Finished, a.engine.drain(a.account()))
        assertEquals(TransferState.COMPLETED, a.job(id).state)
        assertEquals(1, cloud.messages.size)
    }

    @Test
    fun jobsLeftRunningByAKilledProcessArePickedUp() = test { cloud ->
        val a = Device(this, cloud)
        val id = a.add("x", "1")
        a.store.claimNext(a.account().id, a.clock.now())
        assertEquals(TransferState.RUNNING, a.job(id).state)
        a.engine.drain(a.account())
        assertEquals(TransferState.COMPLETED, a.job(id).state)
    }

    @Test
    fun anUploadThatFinishedJustBeforeACrashIsNotSentTwice() = test { cloud ->
        val a = Device(this, cloud)
        a.provider.afterUpload = {
            a.provider.afterUpload = {}
            throw StorageException.Transient("lost the reply")
        }
        val id = a.upload("x", "1")
        assertEquals(TransferOutcome.UPLOADED, a.job(id).outcome)
        assertEquals(1, a.provider.uploads)
        assertEquals(1, cloud.messages.size)
        assertTrue(a.files().single().isAvailable)
    }

    @Test
    fun transientFailuresBackOffThenGiveUpUntilRetried() = test { cloud ->
        val a = Device(this, cloud)
        a.provider.beforeUpload = { throw StorageException.Transient("flaky") }
        val id = a.upload("x", "1")
        assertEquals(5, a.provider.uploads)
        assertEquals(TransferState.FAILED, a.job(id).state)
        assertEquals("flaky", a.job(id).lastError)
        assertEquals(1, a.stagedCount())

        a.provider.beforeUpload = {}
        a.engine.retry(id)
        a.engine.drain(a.account())
        assertEquals(TransferState.COMPLETED, a.job(id).state)
    }

    @Test
    fun rateLimitsAreWaitedOutOrHandedBack() = test { cloud ->
        val a = Device(this, cloud)
        a.provider.beforeUpload = { if (it == 1) throw StorageException.RateLimited(30.seconds) }
        val start = testScheduler.currentTime
        val id = a.upload("x", "1")
        assertEquals(TransferState.COMPLETED, a.job(id).state)
        assertTrue(testScheduler.currentTime - start >= 30_000)

        a.provider.beforeUpload = { throw StorageException.RateLimited(2.hours) }
        val slow = a.add("y", "2")
        assertEquals(DrainResult.RetryLater(2.hours), a.engine.drain(a.account()))
        assertEquals(TransferState.QUEUED, a.job(slow).state)
    }

    @Test
    fun aRevokedSessionKeepsTheQueueForTheNextSignIn() = test { cloud ->
        val a = Device(this, cloud)
        a.provider.beforeUpload = { throw StorageException.Unauthorized() }
        val id = a.add("x", "1")
        assertEquals(DrainResult.SignedOut, a.engine.drain(a.account()))
        assertEquals(TransferState.QUEUED, a.job(id).state)
        a.provider.beforeUpload = {}
        a.engine.drain(a.account())
        assertEquals(TransferState.COMPLETED, a.job(id).state)
    }

    @Test
    fun cancellingTheRunningJobLetsTheNextOneRun() = test { cloud ->
        val a = Device(this, cloud)
        val reached = CompletableDeferred<Unit>()
        a.provider.beforeUpload = {
            if (it == 1) {
                reached.complete(Unit)
                FakeProvider.hang()
            }
        }
        val first = a.add("x", "1")
        testScheduler.advanceTimeBy(10)
        val second = a.add("y", "2")
        val drain = async { a.engine.drain(a.account()) }
        reached.await()
        a.engine.cancel(first)
        assertEquals(DrainResult.Finished, drain.await())
        assertEquals(TransferState.CANCELLED, a.job(first).state)
        assertEquals(TransferState.COMPLETED, a.job(second).state)
        assertEquals(0, a.stagedCount())
    }

    @Test
    fun corruptContentIsNeverDelivered() = test { cloud ->
        val a = Device(this, cloud)
        a.upload("x", "1")
        a.provider.corruptDownloads = 1
        assertEquals("1", a.restoredText(a.restore(a.files().single())))

        a.provider.corruptDownloads = 2
        val bad = a.restore(a.files().single())
        assertEquals(TransferState.FAILED, a.job(bad).state)
        assertFalse(a.fs.exists(a.job(bad).localPath.toPath()))
        assertFalse(a.files().single().isAvailable)
        // A corrupt object must not satisfy duplicate detection either.
        assertEquals(TransferOutcome.UPLOADED, a.job(a.upload("x", "1")).outcome)
    }

    @Test
    fun refusesEmptyAndOversizedFilesWithoutLeavingCopies() = test { cloud ->
        val a = Device(this, cloud)
        assertFailsWith<StorageException.Rejected> { a.add("x", "") }
        assertFailsWith<StorageException.Rejected> { a.add("x", "z".repeat(1_001)) }
        assertEquals(0, a.stagedCount())
    }

    @Test
    fun orphanedStagingIsRemovedButQueuedAndFailedFilesAreKept() = test { cloud ->
        val a = Device(this, cloud)
        a.provider.beforeUpload = { throw StorageException.Rejected("no") }
        a.upload("../../evil", "1")
        a.fs.createDirectories("/staging/orphan".toPath())
        a.engine.drain(a.account())
        assertEquals(1, a.stagedCount())
    }

    @Test
    fun coordinatorBuildsTheIndexOnceAndFollowsSignOut() = test { cloud ->
        Device(this, cloud).upload("x", "1")
        val b = Device(this, cloud)
        val auth = FakeAuth()
        val coordinator = StorageCoordinator(auth, b.provider, b.store, b.recovery, b.clock)
        coordinator.start(backgroundScope)
        b.provider.enumerateFailsAfter = 0 // First scan drops out; it must be retried before going ready.
        auth.state.value = AuthState.Ready
        coordinator.status.first { it is StorageStatus.BuildingIndex }
        testScheduler.advanceTimeBy(1_000)
        b.provider.enumerateFailsAfter = Int.MAX_VALUE
        assertIs<StorageStatus.Ready>(coordinator.status.first { it is StorageStatus.Ready })
        assertEquals("x", b.files().single().version.name)
        auth.state.value = AuthState.WaitPhoneNumber(sessionWasRevoked = true)
        coordinator.status.first { it is StorageStatus.SignedOut }
        assertEquals("x", b.files().single().version.name)
    }

    @Test
    fun deletingForGoodRemovesTheContentAndStaysDeletedEverywhere() = test { cloud ->
        val a = Device(this, cloud)
        a.upload("keep", "1")
        a.upload("drop", "img 2")
        val b = Device(this, cloud)
        b.recovery.run(b.account())

        val drop = a.files().first { it.name == "drop" }
        a.deleteForGood(drop)
        assertEquals(DrainResult.Finished, a.engine.drain(a.account()))
        assertEquals(1, cloud.messages.count { it.content != null })
        assertFalse(a.fs.exists(a.previews.pathFor(drop.version.hash)))

        // A device that knew the file, and one that never did.
        b.recovery.run(b.account())
        val c = Device(this, cloud)
        c.recovery.run(c.account())
        for (device in listOf(a, b, c)) assertEquals(listOf("keep"), device.files().map { it.name })
    }

    @Test
    fun deletingOneOfTwoFilesWithTheSameContentKeepsTheOther() = test { cloud ->
        val a = Device(this, cloud)
        a.upload("original", "same")
        a.upload("other", "same")
        a.deleteForGood(a.files().first { it.name == "original" })
        a.engine.drain(a.account())

        val b = Device(this, cloud)
        b.recovery.run(b.account())
        assertEquals("same", b.restoredText(b.restore(b.files().single())))
        // Deleting the last user of the content finally removes it.
        a.deleteForGood(a.files().single())
        a.engine.drain(a.account())
        assertEquals(0, cloud.messages.count { it.content != null })
    }

    @Test
    fun deletionNoticesContentThatAnotherDeviceStartedSharing() = test { cloud ->
        val a = Device(this, cloud)
        a.upload("mine", "same")
        val b = Device(this, cloud)
        b.recovery.run(b.account())
        assertEquals(TransferOutcome.REFERENCED, b.job(b.upload("theirs", "same")).outcome)

        // A has not synced since, so its index says that nobody else uses this content.
        a.deleteForGood(a.files().single())
        a.engine.drain(a.account())
        assertEquals("same", b.restoredText(b.restore(b.files().first { it.name == "theirs" })))
        assertEquals(listOf("theirs"), a.files().map { it.name })
    }

    @Test
    fun anInterruptedDeletionIsFinishedLater() = test { cloud ->
        val a = Device(this, cloud)
        a.upload("x", "1")
        a.deleteForGood(a.files().single())
        a.provider.beforeDelete = { throw StorageException.Transient("offline") }
        assertIs<DrainResult.RetryLater>(a.engine.drain(a.account()))
        assertEquals(1, cloud.messages.count { it.content != null })
        // Out of sight and beyond recall meanwhile.
        assertTrue(a.files().isEmpty() && a.files(FileScope.Trash).isEmpty())

        a.provider.beforeDelete = {}
        assertEquals(DrainResult.Finished, a.engine.drain(a.account()))
        assertEquals(0, cloud.messages.count { it.content != null })
        assertTrue(a.store.filesToPurge(a.account().id).isEmpty())
    }

    @Test
    fun copiesShareContentAndReachOtherDevices() = test { cloud ->
        val a = Device(this, cloud)
        a.upload("x.txt", "1")
        val original = a.files().single()
        repeat(2) { a.engine.enqueueCopy(a.account().id, original.version, original.name, null) }
        a.engine.drain(a.account())
        assertEquals(1, a.provider.uploads)
        assertEquals(listOf("x (2).txt", "x (3).txt", "x.txt"), a.files().map { it.name })

        val b = Device(this, cloud)
        b.recovery.run(b.account())
        assertEquals(3, b.files().size)
    }

    @Test
    fun uploadsLandInTheirFolderAndTheTrashDoesNotCountAsStored() = test { cloud ->
        val a = Device(this, cloud)
        val folder = a.library.createFolder(a.account().id, null, "Docs", a.clock.now())
        a.upload("x", "1", folder)
        assertEquals(TransferOutcome.ALREADY_STORED, a.job(a.upload("x", "1", folder)).outcome)
        assertEquals(TransferOutcome.REFERENCED, a.job(a.upload("x", "1")).outcome)
        assertEquals(1, a.files(FileScope.In(folder)).size)

        a.library.trash(a.account().id, Selection(a.files(FileScope.In(folder)).map { it.id }.toSet()))
        a.upload("x", "1", folder)
        assertEquals(1, a.files(FileScope.In(folder)).size)

        // The folder goes away while an upload into it is waiting.
        a.add("late", "2", folder)
        a.library.trash(a.account().id, Selection(folders = setOf(folder)))
        a.engine.drain(a.account())
        assertTrue(a.files(FileScope.In(null)).any { it.name == "late" })
    }

    @Test
    fun previewsAndMediaDetailsReachOtherDevices() = test { cloud ->
        val a = Device(this, cloud)
        a.upload("p", "img 1")
        a.upload("t", "text")
        val b = Device(this, cloud)
        b.recovery.run(b.account())
        val (photo, text) = b.files().sortedBy { it.name }
        assertEquals(4, photo.version.media?.width)
        val path = assertNotNull(b.previews.load(b.account().id, photo.version))
        assertEquals("preview of img 1", b.fs.read(path) { readUtf8() })
        assertNull(b.previews.load(b.account().id, text.version))
    }

    private class FakeAuth : AuthGateway {
        override val state = MutableStateFlow<AuthState>(AuthState.Initializing)
        override suspend fun submitPhoneNumber(phoneNumber: String) = Unit
        override suspend fun submitCode(code: String) = Unit
        override suspend fun submitPassword(password: String) = Unit
        override suspend fun submitEmailAddress(address: String) = Unit
        override suspend fun submitEmailCode(code: String) = Unit
        override suspend fun requestQrSignIn() = Unit
        override suspend fun signOut() = Unit
    }
}
