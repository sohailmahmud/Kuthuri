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
import app.kuthuri.transfers.account
import app.kuthuri.vault.VaultManager
import kotlin.time.Clock
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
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
import platform.posix.CLOCK_MONOTONIC_RAW
import platform.posix.clock_gettime_nsec_np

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
    private val library: FileLibrary = SqlFileLibrary(database, driver, Dispatchers.IO, clock)
    private val backupStore: BackupStore = SqlBackupStore(database, Dispatchers.IO)
    private val statisticsStore: StatisticsStore = SqlStatisticsStore(database, Dispatchers.IO)
    private val previews = PreviewStore(provider, index, FileSystem.SYSTEM, files / "previews", Dispatchers.IO)
    private val sync = SyncEngine(provider, index, journal, FileSystem.SYSTEM, files / "outbox", deviceName, clock, Dispatchers.IO)
    val coordinator = StorageCoordinator(auth, provider, index, sync, clock)
    private val transfers = TransferEngine(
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
    private val vaultManager = VaultManager(
        VaultCrypto(iosCrypto(argon2id)), SqlVaultStore(database, Dispatchers.IO, clock), library, index, transfers, sync,
        FileSystem.SYSTEM, files / "vault-previews", files / "vault-open", Dispatchers.IO, Dispatchers.Default,
    )
    private val named = NamedFiles(NSTemporaryDirectory().toPath() / "shared")
    val photos = PhotoLibrary(NSTemporaryDirectory().toPath() / "photos")
    private val conditions = DeviceConditions()
    private val work = AutomaticWork(
        auth, coordinator, transfers, sync,
        BackupEngine(
            backupStore, library, index, transfers, sync, provider, AppleSourceScanner(photos, Dispatchers.IO), deviceName, clock,
        ),
        backupStore, journal, provider, conditions.state, clock,
    )
    private val background = BackgroundWork(scope, work)
    private val autoLock = VaultAutoLock(vaultManager, scope) { (clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW.convert()) / 1_000_000u).toLong() }
    private val hasCredentials = apiId != 0 && apiHash.isNotEmpty()
    private val about = "Kuthuri $version\n${UIDevice.currentDevice.systemName} ${UIDevice.currentDevice.systemVersion}, $deviceName"

    /** Why the app cannot work at all, or null. Only for whoever builds it. */
    val problem: String? = if (hasCredentials) null else
        "This build has no Telegram API credentials. Add them to iosApp/Local.xcconfig and build again. The README explains how to get them."

    // What the screens show and do.
    val signIn = SignInModel(auth)
    val explorer = AppleExplorer(
        auth, coordinator, library, index, transfers, previews, sync, journal, work::requestTransfers, named,
    )
    val backups = AppleBackups(coordinator, backupStore, photos, work)
    val vault = AppleVault(coordinator, vaultManager, work::requestTransfers)
    val statistics = StatisticsModel(coordinator, statisticsStore, backupStore, FileSystem.SYSTEM, files)

    fun start() {
        background.register()
        scope.launch(Dispatchers.IO) {
            // Left over if the app was killed.
            vaultManager.wipeTemporaryFiles()
            named.removeLeftovers()
            try {
                photos.removeLeftovers()
            } catch (_: IOException) {
                // iOS empties this place itself in time.
            }
        }
        if (!hasCredentials) return
        session.start(scope)
        coordinator.start(scope)
        work.start(scope)
    }

    /** Call when the app comes onto the screen. */
    fun appeared() = autoLock.onShown()

    /** Call when it leaves the screen. */
    fun leftScreen() {
        autoLock.onHidden()
        if (hasCredentials) background.leftScreen()
    }

    /** What someone helping needs to know. The user reads it first and decides whether, and to whom, it goes. */
    @Throws(CancellationException::class)
    suspend fun report(): String {
        val status = coordinator.status.value
        val jobs = status.account?.let { index.observeJobs(it.id).first() }.orEmpty()
        return "$about\nFree space: ${freeBytes() / 1_048_576} MB\nPhoto access: ${photos.access()}\n${describeWork(status, jobs)}".trim()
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
