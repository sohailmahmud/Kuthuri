package app.kuthuri.android

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.BackupStore
import app.kuthuri.domain.ProfileId
import app.kuthuri.shared.BackupActivity
import app.kuthuri.transfers.BackupEngine
import app.kuthuri.transfers.DrainResult
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.account
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Runs one backup profile. WorkManager stops it when its conditions no longer hold, or when Android's time limit is
 * reached, and starts it again later. The engine carries on from where it was.
 */
class BackupWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters), KoinComponent {
    private val engine: BackupEngine by inject()
    private val store: BackupStore by inject()
    private val auth: AuthGateway by inject()
    private val coordinator: StorageCoordinator by inject()

    override suspend fun doWork(): Result {
        if (!hasTelegramCredentials) return Result.success()
        val id = ProfileId(inputData.getString(PROFILE) ?: return Result.success())
        val isForeground = try {
            setForeground(getForegroundInfo())
            true
        } catch (_: IllegalStateException) {
            false // Usual for scheduled runs, which then have Android's normal time limit of about ten minutes.
        }
        val status = awaitStorage(coordinator, auth) ?: return Result.retry()
        val account = status.account ?: return Result.success()
        val profile = store.profiles(account.id).find { it.id == id && it.isEnabled }
        if (profile == null) {
            // Deleted, or another account is signed in now. KuthuriApp schedules it again if that one returns.
            cancel(applicationContext, id)
            return Result.success()
        }
        val result = engine.run(account, id) { run ->
            if (isForeground) setForeground(info(run.done + run.failed, run.total, profile.isImport))
        }
        return if (result is DrainResult.RetryLater) Result.retry() else Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = info(0, 0)

    private fun info(done: Int, total: Int, isImport: Boolean = false): ForegroundInfo {
        val title = if (total == 0) {
            applicationContext.getString(R.string.backup_checking)
        } else {
            applicationContext.getString(if (isImport) R.string.import_progress else R.string.backup_progress, done, total)
        }
        return progressInfo(applicationContext, id = 2, title, done, total)
    }

    companion object {
        private const val PROFILE = "profile"
        private const val ALL = "backup"

        private fun scheduled(id: ProfileId) = "backup-${id.value}"

        private fun immediate(id: ProfileId) = "backup-now-${id.value}"

        private fun constraints(profile: BackupProfile) = Constraints.Builder()
            .setRequiredNetworkType(if (profile.unmeteredOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)

        /** With [restart], a run that began under earlier settings is stopped first. */
        fun schedule(context: Context, profile: BackupProfile, restart: Boolean) {
            if (restart || !profile.isEnabled) cancel(context, profile.id)
            if (!profile.isEnabled) return
            if (profile.isImport) {
                // WorkManager itself continues one that was interrupted.
                if (restart) runNow(context, profile)
                return
            }
            val request = PeriodicWorkRequestBuilder<BackupWorker>(profile.interval.inWholeMinutes, TimeUnit.MINUTES)
                .setConstraints(
                    constraints(profile).setRequiresCharging(profile.chargingOnly).setRequiresBatteryNotLow(true).build(),
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
                .setInputData(workDataOf(PROFILE to profile.id.value))
                .addTag(ALL).addTag(profile.id.value)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(scheduled(profile.id), ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        /** Runs as soon as there is a permitted network, whatever the battery's state. */
        fun runNow(context: Context, profile: BackupProfile) {
            val request = OneTimeWorkRequestBuilder<BackupWorker>()
                .setConstraints(constraints(profile).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
                .setInputData(workDataOf(PROFILE to profile.id.value))
                .addTag(ALL).addTag(profile.id.value)
                .build()
            // Replaced, because an earlier request may be sitting out a pause.
            WorkManager.getInstance(context)
                .enqueueUniqueWork(immediate(profile.id), ExistingWorkPolicy.REPLACE, request)
        }

        fun cancel(context: Context, id: ProfileId) {
            val manager = WorkManager.getInstance(context)
            manager.cancelUniqueWork(scheduled(id))
            manager.cancelUniqueWork(immediate(id))
        }

        /** What each profile is doing. Waiting for its next scheduled time does not count. */
        fun observe(context: Context): Flow<Map<ProfileId, BackupActivity>> =
            WorkManager.getInstance(context).getWorkInfosByTagFlow(ALL).map { works ->
                buildMap {
                    for (work in works) {
                        val id = ProfileId(work.tags.firstOrNull { it != ALL && '.' !in it } ?: continue)
                        when {
                            work.state == WorkInfo.State.RUNNING -> put(id, BackupActivity.RUNNING)
                            work.state == WorkInfo.State.ENQUEUED && work.periodicityInfo == null ->
                                if (id !in this) put(id, BackupActivity.WAITING)
                        }
                    }
                }
            }
    }
}
