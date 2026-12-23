@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.kuthuri.transfers

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.kuthuri.database.KuthuriDatabase
import app.kuthuri.database.SqlBackupStore
import app.kuthuri.database.SqlFileLibrary
import app.kuthuri.database.SqlIndexStore
import app.kuthuri.database.SqlStatisticsStore
import app.kuthuri.database.SqlSyncJournal
import app.kuthuri.database.SqlVaultStore
import app.kuthuri.domain.Account
import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileQuery
import app.kuthuri.domain.FileScope
import app.kuthuri.domain.FolderId
import app.kuthuri.domain.JobId
import app.kuthuri.domain.MediaInfo
import app.kuthuri.domain.Selection
import java.util.Properties
import kotlin.test.assertNotNull
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath

internal class TestClock(private val scope: TestScope, private val error: Duration = Duration.ZERO) : Clock {
    override fun now() = Instant.fromEpochMilliseconds(1_800_000_000_000 + scope.testScheduler.currentTime) + error
}

/** Real files under a private root, addressed by short absolute paths. */
internal class RootedFileSystem(private val root: Path) : ForwardingFileSystem(SYSTEM) {
    override fun onPathParameter(path: Path, functionName: String, parameterName: String) =
        root / path.toString().removePrefix("/")

    override fun onPathResult(path: Path, functionName: String) =
        ("/" + path.toString().removePrefix(root.toString()).removePrefix("/")).toPath()
}

internal data class SourceText(
    val text: String,
    val modifiedAt: Instant = Instant.fromEpochMilliseconds(5),
    val mimeType: String = "text/plain",
    val isUnreadable: Boolean = false,
)

/** One installation of the app. Its clock may be off by [clockError]. */
internal class Device(scope: TestScope, cloud: FakeCloud, val name: String = "test", clockError: Duration = Duration.ZERO) {
    val clock = TestClock(scope, clockError)
    private val dispatcher = StandardTestDispatcher(scope.testScheduler)
    val fs: FileSystem =
        RootedFileSystem(kotlin.io.path.createTempDirectory("kuthuri").toFile().apply { deleteOnExit() }.toOkioPath())
    private val driver = JdbcSqliteDriver(
        JdbcSqliteDriver.IN_MEMORY,
        Properties().apply { put("foreign_keys", "true") },
    ).also { KuthuriDatabase.Schema.create(it) }
    private val db = KuthuriDatabase(driver)
    val store = SqlIndexStore(db, dispatcher)
    val library = SqlFileLibrary(db, driver, dispatcher, clock)
    val journal = SqlSyncJournal(db, dispatcher)
    val provider = FakeProvider(cloud, fs)
    val sync = SyncEngine(provider, store, journal, fs, "/outbox".toPath(), name, clock, dispatcher)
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
        provider, store, store, sync, previews, inspector, fs, "/staging".toPath(), "/restored".toPath(), name, clock, dispatcher,
    )

    val vaults = SqlVaultStore(db, dispatcher, clock)
    val statistics = SqlStatisticsStore(db, dispatcher)
    val backups = SqlBackupStore(db, dispatcher)

    /** Source folders of this device: file paths, relative to the source, and their content. */
    val sources = mutableMapOf<String, MutableMap<String, SourceText>>()
    private val scanner = SourceScanner { source ->
        val files = sources[source.locator] ?: throw SourceUnavailableException("not there")
        files.map { (path, file) ->
            val parts = path.split('/')
            SourceFile(path, parts.dropLast(1), parts.last(), file.mimeType, file.text.length.toLong(), file.modifiedAt) {
                if (file.isUnreadable) throw IOException("unreadable")
                Buffer().writeUtf8(file.text)
            }
        }
    }
    private fun newBackup() = BackupEngine(backups, library, store, engine, sync, provider, scanner, name, clock)
    private var backup = newBackup()

    fun restart() {
        engine = newEngine()
        backup = newBackup()
    }

    suspend fun backUp(profile: BackupProfile) = backup.run(account(), profile.id)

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

    suspend fun details(file: FileId) = library.observeDetails(account().id, file).first()

    suspend fun sync() = sync.sync(account())

    suspend fun restore(file: FileEntry): JobId =
        engine.enqueueRestore(account().id, file.version.id).also { engine.drain(account()) }

    suspend fun restoredText(id: JobId): String = fs.read(job(id).localPath.toPath()) { readUtf8() }

    fun stagedCount() = fs.listOrNull("/staging".toPath()).orEmpty().size
}

internal fun test(block: suspend TestScope.(FakeCloud) -> Unit) =
    runTest { block(FakeCloud(TestClock(this))) }
