package app.kuthuri.android

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import app.kuthuri.domain.TransferJob
import app.kuthuri.transfers.StorageStatus
import java.io.File
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Remembers the last crash on this device. Messages of exceptions are left out, because they can hold names of files
 * and folders. What remains is which code failed.
 */
class CrashLog(context: Context) {
    private val file = File(context.noBackupFilesDir, "last-crash.txt")

    fun install() {
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Failing here must not hide the crash itself.
            runCatching { record(error) }
            next?.uncaughtException(thread, error)
        }
    }

    fun record(error: Throwable) = file.writeText("${Clock.System.now()}, version ${BuildConfig.VERSION_NAME}\n${describe(error)}")

    fun read(): String? = runCatching { file.readText() }.getOrNull()

    private fun describe(error: Throwable): String = buildString {
        // A cause can lead back to where it started.
        val seen = mutableSetOf<Throwable>()
        var current: Throwable? = error
        while (current != null && seen.add(current) && seen.size <= MAX_CAUSES) {
            append(if (seen.size == 1) "" else "Caused by ").appendLine(current.javaClass.name)
            for (frame in current.stackTrace.take(MAX_FRAMES)) append("  at ").appendLine(frame)
            current = current.cause
        }
    }

    private companion object {
        const val MAX_CAUSES = 5
        const val MAX_FRAMES = 40
    }
}

/** What someone helping needs to know. The user reads it first and decides whether, and to whom, it goes. */
fun diagnosticReport(context: Context, status: StorageStatus, jobs: List<TransferJob>, crash: String?): String = buildString {
    appendLine("Kuthuri ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
    appendLine("Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT}, ${Build.MANUFACTURER} ${Build.MODEL}, ${Build.SUPPORTED_ABIS.first()}")
    appendLine("Free space: ${context.noBackupFilesDir.usableSpace / MEGABYTE} MB")
    // Class names are shortened in a release.
    val storage = when (status) {
        StorageStatus.SignedOut -> "signed out"
        StorageStatus.Connecting -> "connecting"
        StorageStatus.BuildingIndex -> "building index"
        is StorageStatus.Ready -> "ready"
        is StorageStatus.Failed -> "failed"
    }
    appendLine("Storage: $storage")
    appendLine("Photo access: ${context.photoAccess()}, with places: ${context.hasPhotoLocations()}")
    for ((kind, group) in jobs.groupBy { "${it.direction} ${it.state}".lowercase() }.toSortedMap()) {
        appendLine("Transfers, $kind: ${group.size}")
    }
    recentExits(context).forEach { appendLine("Stopped: $it") }
    appendLine().append(crash?.let { "Last crash: $it" } ?: "No crash recorded")
}.trim()

/** Android also knows of endings the app cannot see itself, such as crashes in native code. */
private fun recentExits(context: Context): List<String> {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
    return context.getSystemService(ActivityManager::class.java)
        .getHistoricalProcessExitReasons(null, 0, MAX_EXITS)
        .mapNotNull { exit ->
            val reason = when (exit.reason) {
                ApplicationExitInfo.REASON_ANR -> "not responding"
                ApplicationExitInfo.REASON_CRASH -> "crash"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash in native code"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "too much battery or processor use"
                ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "could not start"
                else -> return@mapNotNull null
            }
            "$reason, ${Instant.fromEpochMilliseconds(exit.timestamp)}"
        }
}

private const val MEGABYTE = 1024 * 1024
private const val MAX_EXITS = 10
