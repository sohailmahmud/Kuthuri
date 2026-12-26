package app.kuthuri.android

import android.app.Application
import android.app.job.JobParameters
import android.os.Build
import android.os.Looper
import android.os.PersistableBundle
import androidx.work.Configuration
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.ListenableWorker.Result
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import app.kuthuri.domain.Account
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.AuthState
import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.BackupSource
import app.kuthuri.domain.BackupStore
import app.kuthuri.domain.ProfileId
import app.kuthuri.domain.SourceId
import app.kuthuri.domain.SourceKind
import app.kuthuri.domain.TransferJob
import app.kuthuri.domain.TransferState
import app.kuthuri.domain.TransferStore
import app.kuthuri.shared.BackupActivity
import app.kuthuri.storage.StorageException
import app.kuthuri.storage.StorageProvider
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.StorageStatus
import app.kuthuri.transfers.TransferEngine
import app.kuthuri.transfers.UploadSource
import com.google.common.util.concurrent.Futures
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Buffer
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatform
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers

/** The background workers with the real engines, and Android's ways of interrupting them. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [26, 36])
class BackgroundTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val auth = FakeAuth()
    private val provider by lazy { MemoryProvider(app.cacheDir) }
    private inline fun <reified T : Any> get(): T = KoinPlatform.getKoin().get()

    @BeforeTest
    fun setUp() {
        hasTelegramCredentials = true
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
        startKoin {
            allowOverride(true)
            androidContext(app)
            modules(
                appModule,
                module {
                    single<AuthGateway> { auth }
                    single<StorageProvider> { provider }
                },
            )
        }
        get<StorageCoordinator>().start(scope)
    }

    @AfterTest
    fun tearDown() {
        hasTelegramCredentials = false
        scope.cancel()
        stopKoin()
    }

    private suspend fun signIn(): Account {
        auth.state.value = AuthState.Ready
        return (get<StorageCoordinator>().status.first { it is StorageStatus.Ready } as StorageStatus.Ready).account
    }

    private suspend fun queue(account: Account) = get<TransferEngine>().enqueueUpload(
        account.id, UploadSource("a.txt", "text/plain", null) { Buffer().writeUtf8("content") },
    )

    private suspend fun jobs(account: Account): List<TransferJob> = get<TransferStore>().observeJobs(account.id).first()

    private inline fun <reified W : ListenableWorker> worker(vararg data: Pair<String, Any?>, refuseForeground: Boolean = false) =
        TestListenableWorkerBuilder<W>(app).setInputData(workDataOf(*data)).apply {
            // What Android does if the app is not in use.
            if (refuseForeground) setForegroundUpdater(ForegroundUpdater { _, _, _ -> Futures.immediateFailedFuture(IllegalStateException("not allowed")) })
        }.build()

    private fun works(name: String) = WorkManager.getInstance(app).getWorkInfosForUniqueWork(name).get()

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(30.seconds) { block() } }

    @Test
    fun sendsTheQueueEvenWithoutAForegroundService() = test {
        val account = signIn()
        queue(account)
        assertEquals(Result.success(), worker<TransferWorker>(refuseForeground = true).doWork())
        assertEquals(TransferState.COMPLETED, jobs(account).single().state)
    }

    @Test
    fun beingStoppedMidwayCostsNothing() = test {
        val account = signIn()
        queue(account)
        val started = CompletableDeferred<Unit>()
        provider.beforeUpload = {
            started.complete(Unit)
            awaitCancellation()
        }
        // Android stops a worker when the network goes, or when its time is up. WorkManager then cancels it.
        val run = launch { worker<TransferWorker>().doWork() }
        started.await()
        run.cancel()
        run.join()
        assertEquals(TransferState.QUEUED to 0, jobs(account).single().let { it.state to it.attempts })
        provider.beforeUpload = {}
        assertEquals(Result.success(), worker<TransferWorker>().doWork())
        assertEquals(TransferState.COMPLETED, jobs(account).single().state)
        assertEquals(1, provider.size)
    }

    @Test
    fun aLongPauseIsLeftToWorkManager() = test {
        val account = signIn()
        queue(account)
        provider.beforeUpload = { throw StorageException.RateLimited(20.minutes) }
        assertEquals(Result.success(), worker<TransferWorker>().doWork())
        assertEquals(TransferState.QUEUED, jobs(account).single().state)
        val later = works("transfers-delayed").last()
        assertEquals(WorkInfo.State.ENQUEUED, later.state)
        assertEquals(20.minutes.inWholeMilliseconds, later.initialDelayMillis)
        assertEquals(NetworkType.CONNECTED, later.constraints.requiredNetworkType)
    }

    @Test
    fun waitsForSignInWithoutLosingTheQueue() = test {
        val account = signIn()
        queue(account)
        auth.state.value = AuthState.WaitPhoneNumber(sessionWasRevoked = true)
        get<StorageCoordinator>().status.first { it is StorageStatus.SignedOut }
        assertEquals(Result.success(), worker<TransferWorker>().doWork())
        assertEquals(TransferState.QUEUED, jobs(account).single().state)
        signIn()
        worker<TransferWorker>().doWork()
        assertEquals(TransferState.COMPLETED, jobs(account).single().state)
    }

    @Test
    fun syncTriesAgainWhenTheConnectionFails() = test {
        signIn()
        provider.beforeRead = { throw StorageException.Transient("no route") }
        assertEquals(Result.retry(), worker<SyncWorker>().doWork())
        provider.beforeRead = {}
        assertEquals(Result.success(), worker<SyncWorker>().doWork())
    }

    @Test
    fun aBackupRetriesWhileStorageIsDownAndStopsOnceDeleted() = test {
        val account = signIn()
        val profile = BackupProfile(
            ProfileId("p"), "p", listOf(BackupSource(SourceId("s"), SourceKind.FOLDER, "content://gone/tree/x", "Gone")),
            chargingOnly = true,
        )
        get<BackupStore>().save(account.id, profile, Clock.System.now())
        BackupWorker.schedule(app, profile, restart = false)
        val scheduled = works("backup-p").single()
        assertTrue(scheduled.constraints.requiresCharging() && scheduled.constraints.requiresBatteryNotLow())
        assertEquals(NetworkType.UNMETERED, scheduled.constraints.requiredNetworkType)

        provider.beforeRead = { throw StorageException.Transient("no route") }
        assertEquals(Result.retry(), worker<BackupWorker>("profile" to "p").doWork())
        provider.beforeRead = {}
        // The folder is gone, which is reported in the history and is no reason to try again at once.
        assertEquals(Result.success(), worker<BackupWorker>("profile" to "p", refuseForeground = true).doWork())
        assertTrue("Gone" in get<BackupStore>().observeRuns(profile.id).first().first().message!!)

        get<BackupStore>().delete(profile.id)
        assertEquals(Result.success(), worker<BackupWorker>("profile" to "p").doWork())
        WorkManager.getInstance(app).cancelUniqueWork("none").result.get()
        assertIs<WorkInfo.State>(works("backup-p").single().state)
        assertEquals(WorkInfo.State.CANCELLED, works("backup-p").single().state)
    }

    private suspend fun save(account: Account, id: String, kind: SourceKind = SourceKind.FOLDER) = BackupProfile(
        ProfileId(id), id, listOf(BackupSource(SourceId(id), kind, "content://gone/tree/x", "Gone")),
    ).also { get<BackupStore>().save(account.id, it, Clock.System.now()) }

    private suspend fun activity(profile: BackupProfile) = BackupWorker.observe(app).first()[profile.id]

    @Test
    fun aBackupTheUserStartsIsAJobOfItsOwnWhereAndroidHasThem() = test {
        val account = signIn()
        val (backup, import) = save(account, "now") to save(account, "import", SourceKind.IMPORT_FOLDER)
        BackupWorker.runNow(app, backup)
        assertEquals(if (Build.VERSION.SDK_INT >= 34) 0 else 1, works("backup-now-now").size)
        assertEquals(BackupActivity.WAITING, activity(backup))
        // An import has no schedule that would finish it if the job were lost.
        BackupWorker.runNow(app, import)
        assertEquals(NetworkType.UNMETERED, works("backup-now-import").single().constraints.requiredNetworkType)
        BackupWorker.cancel(app, backup.id)
        BackupWorker.cancel(app, import.id)
        WorkManager.getInstance(app).cancelUniqueWork("none").result.get()
        assertNull(activity(backup))
    }

    private fun parameters(profile: BackupProfile, stopReason: Int = 0): JobParameters = Shadow.newInstanceOf(JobParameters::class.java).also {
        ReflectionHelpers.setField(it, "jobId", 7)
        ReflectionHelpers.setField(it, "extras", PersistableBundle().apply { putString("profile", profile.id.value) })
        ReflectionHelpers.setField(it, "mStopReason", stopReason)
    }

    /** The job reports its end on the main thread, which is this one. */
    private suspend fun until(isTrue: () -> Boolean) {
        while (!isTrue()) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(10)
        }
    }

    @Test
    @Config(sdk = [36])
    fun theUsersJobBacksUpAndTriesAgainOnlyIfThereIsMoreToDo() = test {
        val profile = save(signIn(), "p")
        fun run(): Boolean {
            val job = Robolectric.buildService(BackupJob::class.java).create().get()
            assertTrue(job.onStartJob(parameters(profile)))
            runBlocking { until { shadowOf(job).isJobFinished } }
            return shadowOf(job).isRescheduleNeeded
        }
        provider.beforeRead = { throw StorageException.Transient("no route") }
        assertTrue(run())
        assertEquals(BackupActivity.WAITING, activity(profile))
        provider.beforeRead = {}
        assertFalse(run())
        assertNull(activity(profile))
        assertTrue("Gone" in get<BackupStore>().observeRuns(profile.id).first().first().message!!)
        // Without the profile there is nothing to do, now or later.
        get<BackupStore>().delete(profile.id)
        assertFalse(run())
    }

    @Test
    @Config(sdk = [36])
    fun theUsersJobCanBeStoppedAtAnyTime() = test {
        val profile = save(signIn(), "p")
        val job = Robolectric.buildService(BackupJob::class.java).create().get()
        for ((reason, startsAgain) in listOf(
            JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY to true, JobParameters.STOP_REASON_CANCELLED_BY_APP to false,
        )) {
            val started = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            provider.beforeRead = {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            }
            assertTrue(job.onStartJob(parameters(profile)))
            started.await()
            assertEquals(BackupActivity.RUNNING, activity(profile))
            assertEquals(startsAgain, job.onStopJob(parameters(profile, reason)))
            stopped.await()
            assertEquals(if (startsAgain) BackupActivity.WAITING else null, activity(profile))
            assertFalse(shadowOf(job).isJobFinished, "A stopped job must not report its end")
        }
    }
}
