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
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.kuthuri.domain.JobId
import app.kuthuri.domain.MediaInfo
import app.kuthuri.domain.Selection
import app.kuthuri.domain.SourceId
import app.kuthuri.domain.FileVersion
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

/** The process was killed. Everything it still tries fails, so clean-up code cannot run either, as in reality. */
internal class Killed : Error("killed")

/** Lets a test kill the simulated process at a chosen file, database or network operation. */
internal class Life {
    private var stepsLeft = Int.MAX_VALUE
    val isOver get() = stepsLeft == 0

    fun step() {
        if (isOver) throw Killed()
        if (stepsLeft != Int.MAX_VALUE) stepsLeft--
        if (isOver) throw Killed()
    }

    fun endAfter(steps: Int) {
        stepsLeft = steps
    }

    fun begin() {
        stepsLeft = Int.MAX_VALUE
    }
}

private class MortalDriver(private val driver: SqlDriver, private val life: Life) : SqlDriver by driver {
    override fun execute(identifier: Int?, sql: String, parameters: Int, binders: (SqlPreparedStatement.() -> Unit)?): QueryResult<Long> {
        life.step()
        return driver.execute(identifier, sql, parameters, binders)
    }

    override fun <R> executeQuery(
        identifier: Int?, sql: String, mapper: (SqlCursor) -> QueryResult<R>, parameters: Int, binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<R> {
        life.step()
        return driver.executeQuery(identifier, sql, mapper, parameters, binders)
    }
}

/** Real files under a private root, addressed by short absolute paths. */
internal class RootedFileSystem(private val root: Path, private val life: Life = Life()) : ForwardingFileSystem(SYSTEM) {
    override fun onPathParameter(path: Path, functionName: String, parameterName: String): Path {
        life.step()
        return root / path.toString().removePrefix("/")
    }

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
    val life = Life()
    var freeBytes = Long.MAX_VALUE
    private val dispatcher = StandardTestDispatcher(scope.testScheduler)
    val fs: FileSystem =
        RootedFileSystem(kotlin.io.path.createTempDirectory("kuthuri").toFile().apply { deleteOnExit() }.toOkioPath(), life)
    private val driver: SqlDriver = MortalDriver(
        JdbcSqliteDriver(
            JdbcSqliteDriver.IN_MEMORY,
            Properties().apply { put("foreign_keys", "true") },
        ).also { KuthuriDatabase.Schema.create(it) },
        life,
    )
    private val db = KuthuriDatabase(driver)
    val store = SqlIndexStore(db, dispatcher)
    val library = SqlFileLibrary(db, driver, dispatcher, clock)
    val journal = SqlSyncJournal(db, dispatcher)
    val provider = FakeProvider(cloud, fs, life)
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
        freeBytes = { freeBytes },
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
        life.begin()
        engine = newEngine()
        backup = newBackup()
    }

    suspend fun backUp(profile: BackupProfile) = backup.run(account(), profile.id)

    /** Records [keys] as backed up in [version], without sending anything. */
    fun markBackedUp(source: SourceId, keys: Collection<String>, version: FileVersion) = db.transaction {
        for (key in keys) {
            driver.execute(
                null,
                "INSERT OR REPLACE INTO backup_items(source_id, item_key, name, size_bytes, modified_at, state, file_id, version_id, updated_at) " +
                    "VALUES (?, ?, ?, ?, 5, 'DONE', ?, ?, 0)",
                6,
            ) {
                listOf(source.value, key, key.substringAfterLast('/'), version.sizeBytes.toString(), version.fileId.value, version.id.value)
                    .forEachIndexed { i, value -> bindString(i, value) }
            }
        }
    }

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
