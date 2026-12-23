package app.kuthuri.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import app.kuthuri.domain.AccountId
import app.kuthuri.domain.FileQuery
import app.kuthuri.domain.FileScope
import app.kuthuri.testing.temporaryDirectory
import co.touchlab.sqliter.DatabaseConfiguration
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okio.FileSystem

/** The database as iOS opens it. */
class NativeDatabaseTest {
    private val directory = temporaryDirectory()

    @AfterTest
    fun cleanUp() = FileSystem.SYSTEM.deleteRecursively(directory)

    @Test
    fun keepsItsContentAndItsRules() {
        openNativeDriver(directory).let { driver ->
            val store = SqlIndexStore(KuthuriDatabase(driver), Dispatchers.IO)
            runBlocking { store.saveAccount("telegram", "1", "box", Instant.fromEpochMilliseconds(1)) }
            driver.close()
        }
        val driver = openNativeDriver(directory)
        assertEquals("1", driver.executeQuery(null, "SELECT count(*) FROM accounts", { it.next(); QueryResult.Value(it.getString(0)) }, 0).value)
        assertFails("Foreign keys are off") {
            driver.execute(null, "INSERT INTO files(id, account_id, name, added_at) VALUES ('f', 'nobody', 'a', 1)", 0)
        }
        driver.close()
    }

    @Test
    fun upgradesTheFirstVersion() {
        NativeSqliteDriver(
            DatabaseConfiguration("index.db", 1, create = { db ->
                for (sql in FIRST_VERSION) db.rawExecSql(sql)
            }, extendedConfig = DatabaseConfiguration.Extended(basePath = directory.toString())),
        ).apply { execute(null, "INSERT INTO accounts VALUES ('acc', 'telegram', '1', 'box', NULL, 1)", 0) }.close()

        val driver = openNativeDriver(directory)
        val library = SqlFileLibrary(KuthuriDatabase(driver), driver, Dispatchers.IO)
        runBlocking {
            assertEquals(emptyList(), library.observeFiles(AccountId("acc"), FileQuery(FileScope.Everywhere, limit = 9)).first())
            library.createFolder(AccountId("acc"), null, "New", Instant.fromEpochMilliseconds(5))
        }
        driver.close()
    }

    private companion object {
        val FIRST_VERSION = listOf(
            """CREATE TABLE devices (
    id TEXT NOT NULL PRIMARY KEY,
    name TEXT NOT NULL,
    is_local INTEGER NOT NULL,
    created_at INTEGER NOT NULL
)""",
            """CREATE TABLE accounts (
    id TEXT NOT NULL PRIMARY KEY,
    provider TEXT NOT NULL,
    account_key TEXT NOT NULL,
    container_ref TEXT NOT NULL,
    last_full_scan_at INTEGER,
    created_at INTEGER NOT NULL,
    UNIQUE (provider, account_key)
)""",
            """CREATE TABLE files (
    id TEXT NOT NULL,
    account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    PRIMARY KEY (account_id, id)
)""",
            """CREATE TABLE file_versions (
    id TEXT NOT NULL,
    account_id TEXT NOT NULL,
    file_id TEXT NOT NULL,
    name TEXT NOT NULL,
    mime_type TEXT NOT NULL,
    sha256 TEXT NOT NULL,
    size_bytes INTEGER NOT NULL,
    modified_at INTEGER,
    created_at INTEGER NOT NULL,
    -- Not a foreign key: a version can arrive from a device this one knows nothing else about.
    device_id TEXT NOT NULL,
    PRIMARY KEY (account_id, id),
    FOREIGN KEY (account_id, file_id) REFERENCES files(account_id, id) ON DELETE CASCADE
)""",
            """CREATE TABLE remote_objects (
    account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    ref TEXT NOT NULL,
    sha256 TEXT NOT NULL,
    size_bytes INTEGER NOT NULL,
    status TEXT NOT NULL,
    recorded_at INTEGER NOT NULL,
    PRIMARY KEY (account_id, ref)
)""",
            """CREATE TABLE transfer_jobs (
    id TEXT NOT NULL PRIMARY KEY,
    account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    direction TEXT NOT NULL,
    state TEXT NOT NULL,
    version_id TEXT NOT NULL,
    file_id TEXT NOT NULL,
    name TEXT NOT NULL,
    mime_type TEXT NOT NULL,
    sha256 TEXT NOT NULL,
    size_bytes INTEGER NOT NULL,
    modified_at INTEGER,
    version_created_at INTEGER NOT NULL,
    device_id TEXT NOT NULL,
    local_path TEXT NOT NULL,
    bytes_done INTEGER NOT NULL,
    attempts INTEGER NOT NULL,
    started_at INTEGER,
    created_at INTEGER NOT NULL,
    outcome TEXT,
    last_error TEXT
)""",
            """CREATE INDEX file_versions_by_file ON file_versions(account_id, file_id, created_at)""",
            """CREATE INDEX file_versions_by_content ON file_versions(account_id, sha256)""",
            """CREATE INDEX remote_objects_by_content ON remote_objects(account_id, sha256, status)""",
            """CREATE INDEX transfer_jobs_by_state ON transfer_jobs(account_id, state, created_at)""",
        )
    }
}
