package app.kuthuri.shared

import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.BackupSource
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.Folder
import app.kuthuri.domain.StoredVersion
import app.kuthuri.domain.Tag
import app.kuthuri.domain.TransferJob
import app.kuthuri.vault.VaultItem
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSince1970

// Swift sees neither flows nor Kotlin's inline classes, such as ids, durations, as what they are.

class Subscription internal constructor(private val job: Job) {
    fun end() = job.cancel()
}

/** Calls [onEach] on the main thread with each value, at once with the current one if there is one. */
fun subscribe(flow: Flow<*>, onEach: (Any?) -> Unit): Subscription =
    Subscription(CoroutineScope(Dispatchers.Main.immediate).launch { flow.collect { onEach(it) } })

val FileEntry.key: String get() = id.value
val Folder.key: String get() = id.value
val Tag.key: String get() = id.value
val TransferJob.key: String get() = id.value
val StoredVersion.key: String get() = version.id.value
val VaultItem.key: String get() = entry.id.value
val BackupProfile.key: String get() = id.value
val BackupSource.key: String get() = id.value

val BackupProfile.hours: Int get() = interval.inWholeHours.toInt()

/** When a photo was taken, or else the best guess. */
val FileEntry.shownOn: NSDate get() = version.shownAt.toDate()

/** Of a video. */
val FileVersion.seconds: Double? get() = media?.duration?.inWholeMilliseconds?.let { it / 1_000.0 }

fun Instant.toDate(): NSDate = NSDate.dateWithTimeIntervalSince1970(toEpochMilliseconds() / 1_000.0)

val FileVersion.key: String get() = id.value

fun SignInModel.sendPhoneNumber(text: String) = submit { submitPhoneNumber(text) }

fun SignInModel.sendCode(text: String) = submit { submitCode(text) }

fun SignInModel.sendPassword(text: String) = submit { submitPassword(text) }

fun SignInModel.sendEmailAddress(text: String) = submit { submitEmailAddress(text) }

fun SignInModel.sendEmailCode(text: String) = submit { submitEmailCode(text) }

fun SignInModel.useQrCode() = submit { requestQrSignIn() }

/** Signing out is the only way back that TDLib accepts from every step, including the QR code. */
fun SignInModel.startOver() = submit { signOut() }
