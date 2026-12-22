package app.kuthuri.android

import android.app.Application
import android.os.Build
import app.cash.sqldelight.db.SqlDriver
import app.kuthuri.database.KuthuriDatabase
import app.kuthuri.database.SqlFileLibrary
import app.kuthuri.database.SqlIndexStore
import app.kuthuri.database.openAndroidDriver
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.FileIndex
import app.kuthuri.domain.FileLibrary
import app.kuthuri.domain.TransferStore
import app.kuthuri.storage.StorageProvider
import app.kuthuri.telegram.TelegramConfig
import app.kuthuri.telegram.TelegramSession
import app.kuthuri.telegram.TelegramStorageProvider
import app.kuthuri.transfers.IndexRecovery
import app.kuthuri.transfers.MediaInspector
import app.kuthuri.transfers.PreviewStore
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.StorageStatus
import app.kuthuri.transfers.TransferEngine
import java.util.Locale
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

val hasTelegramCredentials: Boolean
    get() = BuildConfig.TELEGRAM_API_ID != 0 && BuildConfig.TELEGRAM_API_HASH.isNotEmpty()

class KuthuriApp : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@KuthuriApp)
            modules(appModule)
        }
        if (!hasTelegramCredentials) return
        get<TelegramSession>().start(scope)
        val coordinator = get<StorageCoordinator>()
        coordinator.start(scope)
        scope.launch {
            // Covers both launch and a new sign-in after a revoked session.
            coordinator.status.collect { if (it is StorageStatus.Ready) TransferWorker.enqueue(this@KuthuriApp) }
        }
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
                directory = androidContext().noBackupFilesDir.resolve("tdlib"),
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
    single<FileLibrary> { SqlFileLibrary(get(), get(), Dispatchers.IO) }
    single<MediaInspector> { AndroidMediaInspector() }
    single {
        val directory = androidContext().noBackupFilesDir.toOkioPath() / "previews"
        PreviewStore(get(), get(), FileSystem.SYSTEM, directory, Dispatchers.IO)
    }
    single { IndexRecovery(get(), get(), get()) }
    single { StorageCoordinator(get(), get(), get(), get(), get()) }
    single {
        val files = androidContext().noBackupFilesDir.toOkioPath()
        TransferEngine(
            provider = get(),
            index = get(),
            transfers = get(),
            recovery = get(),
            previews = get(),
            inspector = get(),
            fileSystem = FileSystem.SYSTEM,
            stagingDir = files / "staging",
            restoreDir = files / "restored",
            deviceName = deviceName(),
            clock = get(),
            io = Dispatchers.IO,
        )
    }
    viewModel { SignInViewModel(get()) }
    viewModel { ExplorerViewModel(androidContext() as Application, get(), get(), get(), get(), get(), get()) }
}

private fun deviceName() = "${Build.MANUFACTURER} ${Build.MODEL}"
