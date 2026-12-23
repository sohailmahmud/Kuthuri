package app.kuthuri.android

import android.app.Application
import android.os.Build
import android.os.SystemClock
import app.cash.sqldelight.db.SqlDriver
import app.kuthuri.database.KuthuriDatabase
import app.kuthuri.database.SqlBackupStore
import app.kuthuri.database.SqlFileLibrary
import app.kuthuri.database.SqlIndexStore
import app.kuthuri.database.SqlStatisticsStore
import app.kuthuri.database.SqlSyncJournal
import app.kuthuri.database.SqlVaultStore
import app.kuthuri.database.openAndroidDriver
import app.kuthuri.domain.Account
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.BackupStore
import app.kuthuri.domain.FileIndex
import app.kuthuri.domain.FileLibrary
import app.kuthuri.domain.StatisticsStore
import app.kuthuri.domain.SyncJournal
import app.kuthuri.domain.TransferStore
import app.kuthuri.domain.VaultStore
import app.kuthuri.security.JvmCrypto
import app.kuthuri.security.VaultCrypto
import app.kuthuri.shared.SignInModel
import app.kuthuri.shared.StatisticsModel
import app.kuthuri.shared.VaultAutoLock
import app.kuthuri.storage.StorageException
import app.kuthuri.storage.StorageProvider
import app.kuthuri.telegram.TelegramConfig
import app.kuthuri.telegram.TelegramSession
import app.kuthuri.telegram.TelegramStorageProvider
import app.kuthuri.transfers.BackupEngine
import app.kuthuri.transfers.MediaInspector
import app.kuthuri.transfers.PreviewStore
import app.kuthuri.transfers.SourceScanner
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.SyncEngine
import app.kuthuri.transfers.TransferEngine
import app.kuthuri.transfers.account
import app.kuthuri.vault.VaultManager
import java.util.Locale
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.koin.android.ext.android.get
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.binds
import org.koin.dsl.module

/** Only tests, which do not reach Telegram, change this. */
internal var hasTelegramCredentials = BuildConfig.TELEGRAM_API_ID != 0 && BuildConfig.TELEGRAM_API_HASH.isNotEmpty()

class KuthuriApp : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@KuthuriApp)
            modules(appModule)
        }
        get<CrashLog>().install()
        // Left over if the app was killed while another one showed a file from the vault.
        scope.launch { get<VaultManager>().wipeTemporaryFiles() }
        if (!hasTelegramCredentials) return
        get<TelegramSession>().start(scope)
        val coordinator = get<StorageCoordinator>()
        coordinator.start(scope)
        scope.launch {
            // Covers both launch and a new sign-in after a revoked session.
            coordinator.status.collectLatest { status -> status.account?.let { keepInStep(it) } }
        }
    }

    /** Syncs after changes here, and after changes elsewhere for as long as this process lives. */
    @OptIn(FlowPreview::class)
    private suspend fun keepInStep(account: Account) = coroutineScope {
        TransferWorker.enqueue(this@KuthuriApp)
        for (profile in get<BackupStore>().profiles(account.id)) {
            BackupWorker.schedule(this@KuthuriApp, profile, restart = false)
        }
        val here = get<SyncJournal>().observePending(account.id).filterNotNull().map {}
        val elsewhere = get<StorageProvider>().changes(account.containerRef)
            // The session ended. This starts again once there is a new one.
            .catch { if (it !is StorageException) throw it }
        merge(here, elsewhere).onStart { emit(Unit) }.debounce(SYNC_DELAY).collect { SyncWorker.request(this@KuthuriApp) }
    }

    private companion object {
        /** Lets a burst of changes travel together. */
        val SYNC_DELAY = 2.seconds
    }
}

internal val appModule = module {
    single<Clock> { Clock.System }
    single { KeystoreSecretStore(androidContext()) }
    single {
        val secrets = get<KeystoreSecretStore>()
        TelegramSession(
            TelegramConfig(
                apiId = BuildConfig.TELEGRAM_API_ID,
                apiHash = BuildConfig.TELEGRAM_API_HASH,
                directory = androidContext().noBackupFilesDir.toOkioPath() / "tdlib",
                deviceModel = deviceName(),
                systemVersion = "Android ${Build.VERSION.RELEASE}",
                appVersion = BuildConfig.VERSION_NAME,
                languageCode = Locale.getDefault().language.ifEmpty { "en" },
                databaseKey = { withContext(Dispatchers.IO) { secrets.getOrCreate("tdlib-database") } },
            ),
        )
    } binds arrayOf(AuthGateway::class)
    single<StorageProvider> { TelegramStorageProvider(get()) }
    single<SqlDriver> { openAndroidDriver(androidContext()) }
    single { KuthuriDatabase(get()) }
    single { SqlIndexStore(get(), Dispatchers.IO) } binds arrayOf(FileIndex::class, TransferStore::class)
    single<FileLibrary> { SqlFileLibrary(get(), get(), Dispatchers.IO, get()) }
    single<MediaInspector> { AndroidMediaInspector() }
    single {
        val directory = androidContext().noBackupFilesDir.toOkioPath() / "previews"
        PreviewStore(get(), get(), FileSystem.SYSTEM, directory, Dispatchers.IO)
    }
    single<SyncJournal> { SqlSyncJournal(get(), Dispatchers.IO) }
    single {
        val outbox = androidContext().noBackupFilesDir.toOkioPath() / "outbox"
        SyncEngine(get(), get(), get(), FileSystem.SYSTEM, outbox, deviceName(), get(), Dispatchers.IO)
    }
    single { StorageCoordinator(get(), get(), get(), get(), get()) }
    single {
        val files = androidContext().noBackupFilesDir.toOkioPath()
        TransferEngine(
            provider = get(),
            index = get(),
            transfers = get(),
            sync = get(),
            previews = get(),
            inspector = get(),
            fileSystem = FileSystem.SYSTEM,
            stagingDir = files / "staging",
            restoreDir = files / "restored",
            deviceName = deviceName(),
            clock = get(),
            io = Dispatchers.IO,
            freeBytes = { androidContext().noBackupFilesDir.usableSpace },
        )
    }
    single<BackupStore> { SqlBackupStore(get(), Dispatchers.IO) }
    single { DeviceScanner(androidContext()) } binds arrayOf(SourceScanner::class)
    single { BackupEngine(get(), get(), get(), get(), get(), get(), get(), deviceName(), get()) }
    viewModel { BackupViewModel(androidContext() as Application, get(), get(), get()) }
    single<StatisticsStore> { SqlStatisticsStore(get(), Dispatchers.IO) }
    viewModel { StatisticsModel(get(), get(), get(), FileSystem.SYSTEM, androidContext().noBackupFilesDir.toOkioPath()) }
    single { CrashLog(androidContext()) }
    single { Appearance(androidContext()) }
    single { DocumentReader(androidContext()) }
    single<VaultStore> { SqlVaultStore(get(), Dispatchers.IO, get()) }
    single {
        val files = androidContext().noBackupFilesDir.toOkioPath()
        VaultManager(
            VaultCrypto(JvmCrypto), get(), get(), get(), get(), get(), FileSystem.SYSTEM, files / "vault-previews",
            files / "vault-open", Dispatchers.IO, Dispatchers.Default,
        )
    }
    single { BiometricUnlock(androidContext()) }
    single { VaultAutoLock(get(), CoroutineScope(SupervisorJob() + Dispatchers.Default), SystemClock::elapsedRealtime) }
    viewModel { VaultViewModel(androidContext() as Application, get(), get(), get(), get()) }
    viewModel { SignInModel(get()) }
    viewModel { ExplorerViewModel(androidContext() as Application, get(), get(), get(), get(), get(), get(), get(), get(), get(), get()) }
}

private fun deviceName() = "${Build.MANUFACTURER} ${Build.MODEL}"
