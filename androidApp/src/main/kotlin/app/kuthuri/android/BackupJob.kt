package app.kuthuri.android

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.annotation.RequiresApi
import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.ProfileId
import app.kuthuri.shared.BackupActivity
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs a backup that the user asked for, from Android 14. Android has a kind of job for transfers that a user started, which the limit
 * of six hours a day for other long work does not apply to. WorkManager does not offer it, and still runs everything else.
 *
 * Nothing is lost if this job disappears, for example because the user stops the app: the backup's schedule covers the same files.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class BackupJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** By job id. Only used on the main thread. */
    private val running = mutableMapOf<Int, Job>()

    override fun onStartJob(parameters: JobParameters): Boolean {
        val id = parameters.profile() ?: return false
        // Android ends a job of this kind that does not show itself at once.
        show(parameters, 0, 0)
        set(this, id, BackupActivity.RUNNING)
        running[parameters.jobId] = scope.launch {
            val isFinished = try {
                runBackup(applicationContext, id) { _, run -> show(parameters, run.done + run.failed, run.total) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false // A full disk, for example.
            }
            withContext(Dispatchers.Main) {
                running.remove(parameters.jobId)
                set(this@BackupJob, id, if (isFinished) null else BackupActivity.WAITING)
                jobFinished(parameters, !isFinished)
            }
        }
        return true
    }

    /** The network went, or Android needs the phone for something else. The job starts again unless the app gave it up. */
    override fun onStopJob(parameters: JobParameters): Boolean {
        running.remove(parameters.jobId)?.cancel()
        val isGivenUp = parameters.stopReason == JobParameters.STOP_REASON_CANCELLED_BY_APP
        parameters.profile()?.let { set(this, it, if (isGivenUp) null else BackupActivity.WAITING) }
        return !isGivenUp
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun show(parameters: JobParameters, done: Int, total: Int) {
        val notification = progressInfo(this, NOTIFICATION, backupTitle(this, done, total), done, total).notification
        setNotification(parameters, NOTIFICATION, notification, JOB_END_NOTIFICATION_POLICY_REMOVE)
    }

    companion object {
        private const val PROFILE = "profile"
        private const val NOTIFICATION = 3
        private val PAUSE = 10.minutes

        /** Null until what an earlier process left has been looked up. */
        private val activity = MutableStateFlow<Map<ProfileId, BackupActivity>?>(null)

        /** Apart from WorkManager's jobs, whose numbers are its own. */
        private fun jobs(context: Context): JobScheduler = context.getSystemService(JobScheduler::class.java).forNamespace("backup")

        private fun number(id: ProfileId) = id.value.hashCode()

        private fun JobParameters.profile() = extras.getString(PROFILE)?.let(::ProfileId)

        /** Starts as soon as there is a permitted network. Returns false if Android refuses, as it does when the app is not on screen. */
        fun start(context: Context, profile: BackupProfile): Boolean {
            val network = if (profile.unmeteredOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
            val job = JobInfo.Builder(number(profile.id), ComponentName(context, BackupJob::class.java))
                .setUserInitiated(true)
                .setRequiredNetworkType(network)
                .setBackoffCriteria(PAUSE.inWholeMilliseconds, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setExtras(PersistableBundle().apply { putString(PROFILE, profile.id.value) })
                .build()
            // Replaces an earlier one, which may be sitting out a pause.
            if (jobs(context).schedule(job) != JobScheduler.RESULT_SUCCESS) return false
            set(context, profile.id, BackupActivity.WAITING)
            return true
        }

        fun cancel(context: Context, id: ProfileId) {
            jobs(context).cancel(number(id))
            set(context, id, null)
        }

        fun observe(context: Context): Flow<Map<ProfileId, BackupActivity>> {
            lookUp(context)
            return activity.filterNotNull()
        }

        private fun lookUp(context: Context) {
            if (activity.value != null) return
            val left = jobs(context).allPendingJobs.mapNotNull { it.extras.getString(PROFILE)?.let(::ProfileId) }
            activity.compareAndSet(null, left.associateWith { BackupActivity.WAITING })
        }

        private fun set(context: Context, id: ProfileId, now: BackupActivity?) {
            lookUp(context)
            activity.update { if (now == null) it.orEmpty() - id else it.orEmpty() + (id to now) }
        }
    }
}
