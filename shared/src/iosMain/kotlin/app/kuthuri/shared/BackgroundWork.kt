@file:OptIn(ExperimentalForeignApi::class)

package app.kuthuri.shared

import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import platform.BackgroundTasks.BGAppRefreshTaskRequest
import platform.BackgroundTasks.BGProcessingTaskRequest
import platform.BackgroundTasks.BGTask
import platform.BackgroundTasks.BGTaskRequest
import platform.BackgroundTasks.BGTaskScheduler
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.UIKit.UIApplication
import platform.UIKit.UIBackgroundTaskInvalid

/**
 * What iOS allows an app that is not on screen: about half a minute after leaving it, a short refresh now and then, and
 * longer stretches at times iOS picks, usually at night while charging. It decides if and when. There is no way to
 * insist, and none of it happens after the user closes the app from the app switcher.
 *
 * Transfers cannot be handed to the system as they can for a website, because Telegram has its own protocol.
 */
class BackgroundWork internal constructor(private val scope: CoroutineScope, private val work: AutomaticWork) {
    /** Has to be called before the app has finished launching. Both identifiers must be in Info.plist. */
    fun register() {
        for (identifier in listOf(REFRESH, BACKUP)) {
            BGTaskScheduler.sharedScheduler.registerForTaskWithIdentifier(identifier, null) { task -> task?.let(::run) }
        }
    }

    /** Call when the app leaves the screen. Lets what is being sent finish if it is small, and asks to be woken later. */
    fun leftScreen() {
        val application = UIApplication.sharedApplication
        var token = UIBackgroundTaskInvalid
        fun end() {
            if (token != UIBackgroundTaskInvalid) application.endBackgroundTask(token)
            token = UIBackgroundTaskInvalid
        }
        token = application.beginBackgroundTaskWithExpirationHandler(::end)
        scope.launch {
            schedule()
            withTimeoutOrNull(AFTER_LEAVING) { work.runDue() }
            platform.darwin.dispatch_async(platform.darwin.dispatch_get_main_queue(), ::end)
        }
    }

    private fun run(task: BGTask) {
        val job = scope.launch {
            schedule() // Each request is good for one time.
            work.runDue()
        }
        // Being cut off loses nothing: a transfer starts again, and a backup carries on with the next file.
        task.expirationHandler = { job.cancel() }
        job.invokeOnCompletion { task.setTaskCompletedWithSuccess(it == null) }
    }

    private suspend fun schedule() {
        submit(BGAppRefreshTaskRequest(REFRESH), null)
        val backup = BGProcessingTaskRequest(BACKUP).apply {
            requiresNetworkConnectivity = true
            // Without a charger iOS gives less time, but some people only charge with the app in use.
            requiresExternalPower = false
        }
        submit(backup, work.nextBackup())
    }

    private fun submit(request: BGTaskRequest, earliest: Instant?) {
        request.earliestBeginDate = earliest?.let { NSDate.dateWithTimeIntervalSince1970(it.epochSeconds.toDouble()) }
        // Refused if the user turned off Background App Refresh. The app then works while it is open.
        BGTaskScheduler.sharedScheduler.submitTaskRequest(request, null)
    }

    companion object {
        const val REFRESH = "app.kuthuri.refresh"
        const val BACKUP = "app.kuthuri.backup"
        private val AFTER_LEAVING = 5.minutes
    }
}
