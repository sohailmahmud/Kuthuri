package app.kuthuri.android

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.kuthuri.database.KuthuriDatabase
import app.kuthuri.database.SqlBackupStore
import app.kuthuri.database.SqlFileLibrary
import app.kuthuri.database.SqlIndexStore
import app.kuthuri.database.SqlStatisticsStore
import app.kuthuri.database.openAndroidDriver
import app.kuthuri.domain.AccountId
import app.kuthuri.domain.FileQuery
import app.kuthuri.domain.FileScope
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.UnrecoverableKeyException
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What the app keeps on the device: after an update, when it is damaged, and when the Keystore fails. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [26, 36])
class LocalDataTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val file: File get() = app.getDatabasePath("index.db").apply { parentFile!!.mkdirs() }
    private val account = AccountId("acc")

    private fun SqlDriver.rows(sql: String): List<String> = executeQuery(null, sql, { cursor ->
        QueryResult.Value(buildList { while (cursor.next().value) add(cursor.getString(0).orEmpty()) })
    }, 0).value

    /** Upgrades through Android's own database code, as an installed update would, from every schema there has been. */
    @Test
    fun upgradesEveryEarlierDatabaseWithItsContent() {
        val latest = KuthuriDatabase.Schema.version
        for (version in 1 until latest) {
            app.deleteDatabase("index.db")
            File("../core/database/src/commonMain/sqldelight/databases/$version.db").copyTo(file)
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { old ->
                old.version = version.toInt()
                old.setForeignKeyConstraintsEnabled(true)
                fill(old, version.toInt())
            }
            val driver = openAndroidDriver(app)
            val db = KuthuriDatabase(driver)
            assertEquals(listOf("$latest"), driver.rows("PRAGMA user_version"), "from $version")
            assertEquals(listOf("ok"), driver.rows("PRAGMA integrity_check"))
            assertEquals(emptyList(), driver.rows("PRAGMA foreign_key_check"))
            assertEquals(listOf("1"), driver.rows("PRAGMA foreign_keys"))
            runBlocking {
                val library = SqlFileLibrary(db, driver, Dispatchers.Unconfined, Clock.System)
                val files = library.observeFiles(account, FileQuery(FileScope.Everywhere, limit = 1_000)).first()
                assertEquals(FILES, files.size, "from $version")
                assertEquals(setOf(true), files.map { it.isAvailable }.toSet())
                assertEquals("file 7.jpg", files.single { it.id.value == "f7" }.name)
                assertEquals(1, SqlIndexStore(db, Dispatchers.Unconfined).observeJobs(account).first().size)
                assertEquals(FILES.toLong(), SqlStatisticsStore(db, Dispatchers.Unconfined).load(account).byCategory.values.sumOf { it.count }.toLong())
                if (version >= 2) assertEquals("Top", library.observeFolders(account, null).first().single().name)
                if (version >= 4) assertEquals("Phone", SqlBackupStore(db, Dispatchers.Unconfined).profiles(account).single().name)
                // It also has to be writable.
                library.renameFile(account, files.first().id, "renamed.jpg")
            }
            driver.close()
        }
    }

    private fun fill(db: SQLiteDatabase, version: Int) {
        /** Fills in a row whichever columns that version had: given values, and something plausible for the rest. */
        fun insert(table: String, vararg given: Pair<String, Any?>) {
            val values = linkedMapOf<String, Any?>()
            db.rawQuery("PRAGMA table_info($table)", null).use { columns ->
                while (columns.moveToNext()) {
                    val name = columns.getString(1)
                    val isOptional = columns.getInt(3) == 0 || !columns.isNull(4)
                    if (name in given.toMap()) values[name] = given.toMap()[name]
                    else if (!isOptional) values[name] = if (columns.getString(2) == "INTEGER") 1 else "x"
                }
            }
            db.execSQL(
                "INSERT INTO $table(${values.keys.joinToString()}) VALUES (${values.keys.joinToString { "?" }})", values.values.toTypedArray(),
            )
        }
        val hash = "a".repeat(64)
        insert("accounts", "id" to "acc", "provider" to "telegram")
        insert("devices", "id" to "dev", "is_local" to 1)
        insert("remote_objects", "account_id" to "acc", "ref" to "1/1", "sha256" to hash, "size_bytes" to 5, "status" to "AVAILABLE")
        if (version >= 2) insert("folders", "account_id" to "acc", "id" to "top", "name" to "Top")
        repeat(FILES) { i ->
            insert("files", "account_id" to "acc", "id" to "f$i", "name" to "file $i.jpg", "current_version_id" to "v$i", "search_text" to "file", "category" to "IMAGE", "size_bytes" to 5)
            insert(
                "file_versions", "account_id" to "acc", "id" to "v$i", "file_id" to "f$i", "name" to "file $i.jpg", "mime_type" to "image/jpeg",
                "sha256" to hash, "size_bytes" to 5, "created_at" to i, "device_id" to "dev",
            )
        }
        insert(
            "transfer_jobs", "id" to "job", "account_id" to "acc", "direction" to "UPLOAD", "state" to "QUEUED", "sha256" to hash,
            "local_path" to "/staging/job/a", "outcome" to null,
        )
        if (version >= 4) {
            insert("backup_profiles", "id" to "p", "account_id" to "acc", "name" to "Phone", "categories" to "", "include_patterns" to "", "exclude_patterns" to "")
            insert("backup_sources", "id" to "s", "profile_id" to "p", "kind" to "FOLDER")
        }
    }

    /** The index can be read again from Telegram, so an unreadable one is replaced. */
    @Test
    fun replacesAnUnreadableDatabase() {
        file.writeBytes(ByteArray(20_000) { (it * 7).toByte() })
        val driver = openAndroidDriver(app)
        val store = SqlIndexStore(KuthuriDatabase(driver), Dispatchers.Unconfined)
        runBlocking {
            store.saveAccount("telegram", "1", "box", Clock.System.now())
            assertEquals("box", store.findAccount("telegram", "1")?.containerRef)
        }
        driver.close()
    }

    @Test
    fun replacesASecretWhoseKeyIsLostOrBroken() {
        Security.addProvider(TestKeystore())
        try {
            val first = KeystoreSecretStore(app).getOrCreate("a")
            assertContentEquals(first, KeystoreSecretStore(app).getOrCreate("a"))
            for (failure in listOf<() -> Exception>({ UnrecoverableKeyException("invalid") }, { java.security.ProviderException("busy") })) {
                val before = KeystoreSecretStore(app).getOrCreate("a")
                TestKeystore.failure = failure
                val after = KeystoreSecretStore(app).getOrCreate("a")
                assertFalse(before.contentEquals(after))
                assertContentEquals(after, KeystoreSecretStore(app).getOrCreate("a"))
            }
            val before = KeystoreSecretStore(app).getOrCreate("a")
            TestKeystore.keys.clear()
            assertFalse(before.contentEquals(KeystoreSecretStore(app).getOrCreate("a")))
            // Cut short, as after a full disk.
            val preferences = app.getSharedPreferences("secrets", 0)
            preferences.all.keys.forEach { preferences.edit().putString(it, "AAAA").commit() }
            KeystoreSecretStore(app).getOrCreate("a")
        } finally {
            Security.removeProvider("AndroidKeyStore")
            TestKeystore.keys.clear()
            TestKeystore.failure = null
        }
    }

    /** Robolectric has no Keystore. [failure] lasts until the key is deleted, as with a key Android has invalidated. */
    class TestKeystore : Provider("AndroidKeyStore", 1.0, "") {
        init {
            put("KeyStore.AndroidKeyStore", Store::class.java.name)
            put("KeyGenerator.AES", Generator::class.java.name)
        }

        companion object {
            val keys = mutableMapOf<String, SecretKey>()
            var failure: (() -> Exception)? = null
        }

        class Generator : KeyGeneratorSpi() {
            private lateinit var alias: String

            override fun engineInit(random: SecureRandom?) = Unit
            override fun engineInit(size: Int, random: SecureRandom?) = Unit
            override fun engineInit(params: AlgorithmParameterSpec, random: SecureRandom?) {
                alias = (params as android.security.keystore.KeyGenParameterSpec).keystoreAlias
            }

            override fun engineGenerateKey(): SecretKey =
                SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES").also { keys[alias] = it }
        }

        class Store : KeyStoreSpi() {
            override fun engineGetKey(alias: String, password: CharArray?): Key? {
                failure?.let { throw it() }
                return keys[alias]
            }

            override fun engineDeleteEntry(alias: String) {
                keys.remove(alias)
                failure = null
            }

            override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
            override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
            override fun engineGetCertificate(alias: String): Certificate? = null
            override fun engineGetCreationDate(alias: String): Date? = null
            override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<Certificate>?) = Unit
            override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<Certificate>?) = Unit
            override fun engineSetCertificateEntry(alias: String, cert: Certificate) = Unit
            override fun engineAliases(): Enumeration<String> = Collections.enumeration(keys.keys)
            override fun engineContainsAlias(alias: String) = alias in keys
            override fun engineSize() = keys.size
            override fun engineIsKeyEntry(alias: String) = alias in keys
            override fun engineIsCertificateEntry(alias: String) = false
            override fun engineGetCertificateAlias(cert: Certificate): String? = null
            override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
        }
    }

    private companion object {
        const val FILES = 40
    }
}
