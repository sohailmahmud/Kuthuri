package app.kuthuri.android

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.kuthuri.domain.Account
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.AuthState
import app.kuthuri.transfers.DrainResult
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.StorageStatus
import app.kuthuri.transfers.TransferEngine
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/** Waits for storage to be usable, or to need the user. Returns null if neither happens in time. */
internal suspend fun awaitStorage(coordinator: StorageCoordinator, auth: AuthGateway): StorageStatus? =
    withTimeoutOrNull(2.minutes) {
        combine(coordinator.status, auth.state, ::Pair).first { (status, auth) ->
            val needsUser = auth !is AuthState.Ready && auth !is AuthState.Initializing && auth !is AuthState.SigningOut
            status is StorageStatus.Ready || status is StorageStatus.Failed || needsUser
        }.first
    }

internal val StorageStatus.account: Account? get() = (this as? StorageStatus.Ready)?.account

/** The notification for a long transfer. Without a [total] it only shows that something is happening. */
internal fun progressInfo(context: Context, id: Int, title: String, done: Int = 0, total: Int = 0): ForegroundInfo {
    val channel = "transfers"
    context.getSystemService(NotificationManager::class.java).createNotificationChannel(
        NotificationChannel(channel, context.getString(R.string.channel_transfers), NotificationManager.IMPORTANCE_LOW),
    )
    val notification = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_mark)
        .setContentTitle(title)
        .setProgress(total, done, total == 0)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .build()
    return ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
}

/** Drains the transfer queue. WorkManager starts it again if the process dies or the network drops. */
class TransferWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters), KoinComponent {
    private val engine: TransferEngine by inject()
    private val auth: AuthGateway by inject()
    private val coordinator: StorageCoordinator by inject()

    override suspend fun doWork(): Result {
        if (!hasTelegramCredentials) return Result.success()
        try {
            setForeground(getForegroundInfo())
        } catch (_: IllegalStateException) {
            // Android refuses foreground services started from the background. Carry on within the normal time limit.
        }
        // A fresh process has to reopen the session first. If sign-in is needed, KuthuriApp enqueues work after it.
        val status = awaitStorage(coordinator, auth) ?: return Result.retry()
        val account = status.account ?: return Result.success()

        when (val result = engine.drain(account)) {
            DrainResult.Finished, DrainResult.SignedOut -> Unit
            is DrainResult.RetryLater -> enqueue(applicationContext, result.after)
        }
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        progressInfo(applicationContext, id = 1, applicationContext.getString(R.string.notification_title))

    companion object {
        private const val WORK = "transfers"

        /** Appends, so a job queued just as a running worker finishes is not missed. */
        fun enqueue(context: Context, delay: Duration = Duration.ZERO) {
            val request = OneTimeWorkRequestBuilder<TransferWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(delay.inWholeMilliseconds, TimeUnit.MILLISECONDS)
                .build()
            // A long pause gets its own name, or it would hold back work queued after it.
            val name = if (delay == Duration.ZERO) WORK else "$WORK-delayed"
            WorkManager.getInstance(context)
                .enqueueUniqueWork(name, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
