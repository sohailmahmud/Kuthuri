package app.kuthuri.android

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import app.kuthuri.domain.Account
import app.kuthuri.domain.AccountId
import app.kuthuri.transfers.StorageStatus
import java.io.File
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder

/** What a user may pass on when something went wrong, and that it gives nothing away. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [26, 36])
class DiagnosticsTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val before = Thread.getDefaultUncaughtExceptionHandler()

    @AfterTest
    fun tearDown() = Thread.setDefaultUncaughtExceptionHandler(before)

    @Test
    fun remembersWhereItCrashedButNotTheMessage() {
        val log = CrashLog(app)
        assertNull(log.read())
        var passedOn: Throwable? = null
        Thread.setDefaultUncaughtExceptionHandler { _, error -> passedOn = error }
        log.install()

        val error = IllegalStateException("cannot read salary.pdf", IOException("salary.pdf"))
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), error)

        assertEquals(error, passedOn, "Android has to hear of it too")
        val text = CrashLog(app).read()!!
        assertContains(text, "java.lang.IllegalStateException")
        assertContains(text, "Caused by java.io.IOException")
        assertContains(text, "remembersWhereItCrashed")
        assertFalse("salary" in text)
    }

    @Test
    fun survivesCausesInACircleAndAFullDisk() {
        val first = RuntimeException("a")
        first.initCause(RuntimeException("b", first))
        CrashLog(app).record(first)

        File(app.noBackupFilesDir, "last-crash.txt").apply { delete() }.mkdirs()
        var passedOn = false
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> passedOn = true }
        CrashLog(app).apply { install() }
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), first)
        assertEquals(true, passedOn)
    }

    @Test
    @Config(sdk = [36])
    fun reportsEndingsOnlyAndroidKnowsOf() {
        val manager = shadowOf(app.getSystemService(ActivityManager::class.java))
        for (reason in listOf(ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_USER_REQUESTED)) {
            manager.addApplicationExitInfo(ApplicationExitInfoBuilder.newBuilder().setReason(reason).setTimestamp(0).build())
        }
        val account = Account(AccountId("secret-id"), "secret-channel", null)
        val report = diagnosticReport(app, StorageStatus.Ready(account), emptyList(), null)
        assertContains(report, "Storage: ready")
        assertEquals(listOf("Stopped: crash in native code, 1970-01-01T00:00:00Z"), report.lines().filter { it.startsWith("Stopped") })
        assertFalse("ecret" in report)
    }
}
