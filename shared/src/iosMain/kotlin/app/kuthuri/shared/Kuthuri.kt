@file:OptIn(ExperimentalForeignApi::class)

package app.kuthuri.shared

import app.kuthuri.database.KuthuriDatabase
import app.kuthuri.database.SqlBackupStore
import app.kuthuri.database.SqlFileLibrary
import app.kuthuri.database.SqlIndexStore
import app.kuthuri.database.SqlStatisticsStore
import app.kuthuri.database.SqlSyncJournal
import app.kuthuri.database.SqlVaultStore
import app.kuthuri.database.openNativeDriver
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.BackupStore
import app.kuthuri.domain.FileLibrary
import app.kuthuri.domain.StatisticsStore
import app.kuthuri.domain.TransferStore
import app.kuthuri.security.Argon2id
import app.kuthuri.security.VaultCrypto
import app.kuthuri.security.iosCrypto
import app.kuthuri.telegram.TdJson
import app.kuthuri.telegram.TelegramConfig
import app.kuthuri.telegram.TelegramSession
import app.kuthuri.telegram.TelegramStorageProvider
import app.kuthuri.transfers.BackupEngine
import app.kuthuri.transfers.PreviewStore
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.SyncEngine
import app.kuthuri.transfers.TransferEngine
import app.kuthuri.vault.VaultManager
import kotlin.time.Clock
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSLocale
import platform.Foundation.NSNumber
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDomainMask
import platform.Foundation.currentLocale
import platform.Foundation.languageCode
import platform.UIKit.UIDevice

/**
 * The whole app without its screens. Create one, on the main thread, while the app launches.
 *
 * TDLib and Argon2id are written in C and C++, and the app links them. [tdlib] and [argon2id] pass calls on to them.
 */
class Kuthuri(apiId: Int, apiHash: String, version: String, tdlib: TdJson, argon2id: Argon2id) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val clock = Clock.System
    private val files = privateDirectory()
    private val secrets = KeychainSecretStore()

    /** The user's own name for the device is not available to apps, so this is "iPhone" or "iPad". */
    private val deviceName = UIDevice.currentDevice.model

    private val session = TelegramSession(
        TelegramConfig(
            apiId = apiId,
            apiHash = apiHash,
            directory = files / "tdlib",
            deviceModel = deviceName,
            systemVersion = "${UIDevice.currentDevice.systemName} ${UIDevice.currentDevice.systemVersion}",
            appVersion = version,
            languageCode = NSLocale.currentLocale.languageCode,
            databaseKey = { withContext(Dispatchers.IO) { secrets.getOrCreate("tdlib-database") } },
        ),
        tdlib,
        scope,
    )
    private val provider = TelegramStorageProvider(session)
    private val driver = openNativeDriver(files)
    private val database = KuthuriDatabase(driver)
    private val index = SqlIndexStore(database, Dispatchers.IO)
    private val journal = SqlSyncJournal(database, Dispatchers.IO)

    val auth: AuthGateway = session
    val library: FileLibrary = SqlFileLibrary(database, driver, Dispatchers.IO, clock)
    val transferList: TransferStore = index
    val backupStore: BackupStore = SqlBackupStore(database, Dispatchers.IO)
    val statistics: StatisticsStore = SqlStatisticsStore(database, Dispatchers.IO)
    val previews = PreviewStore(provider, index, FileSystem.SYSTEM, files / "previews", Dispatchers.IO)
    val sync = SyncEngine(provider, index, journal, FileSystem.SYSTEM, files / "outbox", deviceName, clock, Dispatchers.IO)
    val coordinator = StorageCoordinator(auth, provider, index, sync, clock)
    val transfers = TransferEngine(
        provider = provider,
        index = index,
        transfers = index,
        sync = sync,
        previews = previews,
        inspector = AppleMediaInspector(),
        fileSystem = FileSystem.SYSTEM,
        stagingDir = files / "staging",
        restoreDir = files / "restored",
        deviceName = deviceName,
        clock = clock,
        io = Dispatchers.IO,
        freeBytes = ::freeBytes,
    )
    val vault = VaultManager(
        VaultCrypto(iosCrypto(argon2id)), SqlVaultStore(database, Dispatchers.IO, clock), library, index, transfers, sync,
        FileSystem.SYSTEM, files / "vault-previews", files / "vault-open", Dispatchers.IO, Dispatchers.Default,
    )
    val photos = PhotoLibrary(NSTemporaryDirectory().toPath() / "photos")
    val conditions = DeviceConditions()
    val work = AutomaticWork(
        auth, coordinator, transfers, sync,
        BackupEngine(
            backupStore, library, index, transfers, sync, provider, AppleSourceScanner(photos, Dispatchers.IO), deviceName, clock,
        ),
        backupStore, journal, provider, conditions.state, clock,
    )
    val background = BackgroundWork(scope, work)

    fun start() {
        background.register()
        scope.launch(Dispatchers.IO) {
            // Left over if the app was killed.
            vault.wipeTemporaryFiles()
            try {
                photos.removeLeftovers()
            } catch (_: IOException) {
                // iOS empties this place itself in time.
            }
        }
        session.start(scope)
        coordinator.start(scope)
        work.start(scope)
    }

    private fun freeBytes(): Long {
        val attributes = NSFileManager.defaultManager.attributesOfFileSystemForPath(files.toString(), null)
        // Unknown is not the same as full.
        return (attributes?.get(NSFileSystemFreeSize) as? NSNumber)?.longLongValue ?: Long.MAX_VALUE
    }

    private companion object {
        /** Not in iCloud or computer backups: it can be had from Telegram again, and the session must stay on this device. */
        fun privateDirectory(): Path {
            val support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String
            val directory = support.toPath() / "kuthuri"
            FileSystem.SYSTEM.createDirectories(directory)
            check(directory.toUrl().setResourceValue(true, NSURLIsExcludedFromBackupKey, null)) { "Could not keep files out of backups" }
            return directory
        }
    }
}
