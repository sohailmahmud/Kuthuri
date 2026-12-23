package app.kuthuri.android

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.kuthuri.domain.AuthGateway
import app.kuthuri.storage.StorageException
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.SyncEngine
import app.kuthuri.transfers.account
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/** Exchanges changes with other devices. Unlike a transfer this is brief, so it needs no notification. */
class SyncWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters), KoinComponent {
    private val sync: SyncEngine by inject()
    private val auth: AuthGateway by inject()
    private val coordinator: StorageCoordinator by inject()

    override suspend fun doWork(): Result {
        if (!hasTelegramCredentials) return Result.success()
        val status = awaitStorage(coordinator, auth) ?: return Result.retry()
        val account = status.account ?: return Result.success()
        return try {
            sync.sync(account)
            Result.success()
        } catch (_: StorageException.Unauthorized) {
            Result.success() // KuthuriApp asks again after the next sign-in.
        } catch (_: StorageException) {
            Result.retry()
        }
    }

    companion object {
        private const val WORK = "sync"

        /** Does nothing if a sync is already waiting to start, for example for a connection. */
        suspend fun request(context: Context) {
            val manager = WorkManager.getInstance(context)
            val isWaiting = manager.getWorkInfosForUniqueWorkFlow(WORK).first()
                .any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
            if (isWaiting) return
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            // Appended: a running sync may already be past the point of seeing the latest change.
            manager.enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
