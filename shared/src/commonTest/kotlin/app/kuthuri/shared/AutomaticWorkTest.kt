@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.kuthuri.shared

import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.AuthState
import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.BackupRun
import app.kuthuri.domain.BackupSource
import app.kuthuri.domain.ProfileId
import app.kuthuri.domain.SourceId
import app.kuthuri.domain.SourceKind
import app.kuthuri.storage.StorageException
import app.kuthuri.transfers.Device
import app.kuthuri.transfers.FakeCloud
import app.kuthuri.transfers.SourceText
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.StorageStatus
import app.kuthuri.transfers.test
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent

class AutomaticWorkTest {
    private class SignedIn(initial: AuthState = AuthState.Ready) : AuthGateway {
        override val state = MutableStateFlow(initial)
        override suspend fun submitPhoneNumber(phoneNumber: String) = Unit
        override suspend fun submitCode(code: String) = Unit
        override suspend fun submitPassword(password: String) = Unit
        override suspend fun submitEmailAddress(address: String) = Unit
        override suspend fun submitEmailCode(code: String) = Unit
        override suspend fun requestQrSignIn() = Unit
        override suspend fun signOut() = Unit
    }

    private class Phone(private val scope: TestScope, cloud: FakeCloud, auth: AuthState = AuthState.Ready) {
        val device = Device(scope, cloud, "phone")
        val auth = SignedIn(auth)
        val conditions = MutableStateFlow(Conditions(isOnline = true, isUnmetered = true, isCharging = true))
        val coordinator = StorageCoordinator(this.auth, device.provider, device.store, device.sync, device.clock)
        val work = AutomaticWork(
            this.auth, coordinator, device.engine, device.sync, device.backup, device.backups, device.journal, device.provider,
            conditions, device.clock,
        )

        suspend fun connect() {
            coordinator.start(scope.backgroundScope)
            coordinator.status.first { it is StorageStatus.Ready }
        }

        suspend fun profile(
            id: String, vararg files: String, kind: SourceKind = SourceKind.FOLDER, unmetered: Boolean = true, charging: Boolean = false,
        ): BackupProfile {
            device.sources[id] = files.associateWith { SourceText("content of $it") }.toMutableMap()
            return BackupProfile(
                ProfileId(id), id, listOf(BackupSource(SourceId(id), kind, id, id)), unmeteredOnly = unmetered, chargingOnly = charging,
            ).also { device.backups.save(device.account().id, it, device.clock.now()) }
        }

        suspend fun runs(profile: BackupProfile) = device.backups.observeRuns(profile.id).first()

        fun pass(time: Duration) {
            scope.advanceTimeBy(time)
            scope.runCurrent()
        }

        suspend fun names() = device.files().map { it.name }.toSet()
    }

    private val offline = Conditions(isOnline = false, isUnmetered = false, isCharging = false)
    private val mobile = Conditions(isOnline = true, isUnmetered = false, isCharging = false)
    private val wifi = Conditions(isOnline = true, isUnmetered = true, isCharging = false)

    @Test
    fun sendsWhatWasQueuedOfflineOnceThereIsAConnection() = test { cloud ->
        val phone = Phone(this, cloud).apply { connect() }
        phone.conditions.value = offline
        phone.work.start(backgroundScope)
        phone.device.add("a.txt", "a")
        phone.work.requestTransfers()
        phone.pass(1.minutes)
        assertEquals(0, phone.device.provider.uploads)
        phone.conditions.value = mobile
        phone.pass(1.minutes)
        assertEquals(setOf("a.txt"), phone.names())
        // Later ones too, and others hear of changes without being asked.
        phone.device.add("b.txt", "b")
        phone.work.requestTransfers()
        phone.pass(1.minutes)
        assertEquals(setOf("a.txt", "b.txt"), phone.names())
        phone.device.library.createFolder(phone.device.account().id, null, "Holiday", phone.device.clock.now())
        phone.pass(10.seconds)
        val other = Device(this, cloud, "other").apply { sync() }
        assertEquals("Holiday", other.library.observeFolders(other.account().id, null).first().single().name)
    }

    @Test
    fun aPauseTheProviderAsksForDoesNotHoldUpNewTransfers() = test { cloud ->
        val phone = Phone(this, cloud).apply { connect() }
        phone.device.provider.beforeUpload = { if (it <= 2) throw StorageException.RateLimited(5.hours) } // Starting up tries once as well.
        phone.work.start(backgroundScope)
        phone.device.add("a.txt", "a")
        phone.work.requestTransfers()
        phone.pass(1.minutes)
        assertEquals(emptySet(), phone.names())
        phone.device.add("b.txt", "b")
        phone.work.requestTransfers()
        phone.pass(1.minutes)
        assertTrue("b.txt" in phone.names())
        phone.pass(6.hours)
        assertEquals(setOf("a.txt", "b.txt"), phone.names())
    }

    @Test
    fun backsUpOnScheduleAndOnlyWhenAllowed() = test { cloud ->
        val phone = Phone(this, cloud).apply { connect() }
        val profile = phone.profile("p", "1.txt", charging = true)
        phone.conditions.value = mobile
        phone.work.start(backgroundScope)
        phone.pass(2.minutes)
        phone.conditions.value = wifi
        phone.pass(2.minutes)
        assertEquals(emptyList(), phone.runs(profile), "It has to wait for a charger")
        phone.conditions.value = wifi.copy(isCharging = true)
        phone.pass(1.seconds)
        assertEquals(setOf("1.txt"), phone.names())
        assertEquals(phone.runs(profile).single().startedAt + 6.hours, phone.work.nextBackup())
        phone.device.sources["p"]!!["2.txt"] = SourceText("two")
        phone.pass(5.hours)
        assertEquals(1, phone.runs(profile).size)
        phone.pass(2.hours)
        assertEquals(setOf("1.txt", "2.txt") to 2, phone.names() to phone.runs(profile).size)
    }

    @Test
    fun askingForABackupDoesNotNeedACharger() = test { cloud ->
        val phone = Phone(this, cloud).apply { connect() }
        val profile = phone.profile("p", "1.txt", charging = true)
        phone.conditions.value = mobile
        phone.work.start(backgroundScope)
        phone.work.requestBackup(profile.id)
        phone.pass(2.minutes)
        assertEquals(setOf(profile.id) to emptySet<String>(), phone.work.waitingBackups.value to phone.names())
        phone.conditions.value = wifi
        phone.pass(1.minutes)
        assertEquals(emptySet<ProfileId>() to setOf("1.txt"), phone.work.waitingBackups.value to phone.names())
    }

    @Test
    fun losingWifiStopsABackupThatNeedsItAndItCarriesOnLater() = test { cloud ->
        val phone = Phone(this, cloud).apply { connect() }
        val profile = phone.profile("p", "1.txt", "2.txt", "3.txt")
        phone.device.provider.beforeUpload = { if (it == 2) awaitCancellation() }
        phone.work.start(backgroundScope)
        phone.pass(1.minutes)
        assertEquals(profile.id, phone.work.runningBackup.first())
        phone.conditions.value = mobile
        phone.pass(1.minutes)
        assertNull(phone.work.runningBackup.first())
        assertEquals(BackupRun.Outcome.STOPPED to 1, phone.runs(profile).single().let { it.outcome to it.done })
        phone.conditions.value = wifi
        phone.pass(1.minutes)
        assertEquals(setOf("1.txt", "2.txt", "3.txt"), phone.names())
    }

    @Test
    fun turningAProfileOffStopsItsBackup() = test { cloud ->
        val phone = Phone(this, cloud).apply { connect() }
        val profile = phone.profile("p", "1.txt")
        phone.device.provider.beforeUpload = { awaitCancellation() }
        phone.work.start(backgroundScope)
        phone.pass(1.minutes)
        phone.device.backups.save(phone.device.account().id, profile.copy(isEnabled = false), phone.device.clock.now())
        phone.work.backupChanged(profile.id)
        phone.pass(8.hours)
        assertNull(phone.work.runningBackup.first())
        assertEquals(1, phone.runs(profile).size)
        assertNull(phone.work.nextBackup())
    }

    @Test
    fun anImportRunsOnceEvenIfTheAppWasKilledBeforeItBegan() = test { cloud ->
        val phone = Phone(this, cloud).apply { connect() }
        val profile = phone.profile("p", "1.txt", kind = SourceKind.IMPORT_FOLDER)
        phone.work.start(backgroundScope)
        phone.pass(1.minutes)
        assertEquals(setOf("1.txt"), phone.names())
        phone.pass(30.hours)
        assertEquals(1, phone.runs(profile).size)
    }

    @Test
    fun whenWokenDoesWhatIsDueAndReturns() = test { cloud ->
        val phone = Phone(this, cloud).apply { connect() }
        val due = phone.profile("due", "1.txt")
        phone.profile("needs a charger", "2.txt", charging = true)
        phone.conditions.value = wifi
        phone.device.add("queued.txt", "q")
        phone.work.runDue()
        assertEquals(setOf("1.txt", "queued.txt"), phone.names())
        phone.work.runDue()
        assertEquals(1, phone.runs(due).size)
    }

    @Test
    fun whenWokenWithoutASessionDoesNothing() = test { cloud ->
        val phone = Phone(this, cloud, AuthState.WaitPhoneNumber())
        phone.profile("p", "1.txt")
        phone.work.runDue()
        assertNull(phone.work.nextBackup())
        assertEquals(emptySet(), phone.names())
    }

    @Test
    fun anUnexpectedFailureDoesNotEndAllWork() = test { cloud ->
        val phone = Phone(this, cloud).apply { connect() }
        val profile = phone.profile("p", "1.txt")
        phone.device.provider.beforeEnumerate = { error("a full disk, for example") }
        phone.work.start(backgroundScope)
        phone.pass(5.minutes)
        phone.device.provider.beforeEnumerate = {}
        phone.pass(5.minutes)
        assertEquals(setOf("1.txt"), phone.names())
        assertNotNull(phone.runs(profile).firstOrNull { it.outcome == BackupRun.Outcome.COMPLETED })
    }

    @Test
    fun tellsHowFarTheBackupsAreThatTheUserAskedFor() = test { cloud ->
        val phone = Phone(this, cloud).apply { connect() }
        val first = phone.profile("first", "1.txt", "2.txt")
        val second = phone.profile("second", "3.txt", kind = SourceKind.IMPORT_FOLDER)
        val seen = mutableListOf<AskedProgress?>()
        backgroundScope.launch { phone.work.askedProgress.collect { seen += it } }
        phone.conditions.value = mobile
        phone.work.start(backgroundScope)
        phone.pass(1.minutes)
        assertEquals(listOf<AskedProgress?>(null), seen)

        phone.work.requestBackup(first.id)
        phone.work.requestBackup(second.id)
        phone.pass(1.seconds)
        assertEquals(AskedProgress(0.0, 0, 0, isImport = false, isWaiting = true), seen.last())

        val halfway = CompletableDeferred<Unit>()
        phone.device.provider.beforeUpload = { if (it == 2) halfway.await() }
        phone.conditions.value = wifi
        phone.pass(1.minutes)
        val now = assertNotNull(seen.last())
        assertEquals(listOf<Any>(1, 2, false), listOf(now.files, now.totalFiles, now.isWaiting))
        assertEquals(0.25, now.share)
        halfway.complete(Unit)
        phone.pass(1.minutes)
        assertNull(seen.last())
        val shares = seen.filterNotNull().map { it.share }
        assertEquals(shares.sorted(), shares, "It never goes back")
        assertTrue(shares.last() > 0.5)
        assertTrue(seen.any { it?.isImport == true })
        // One that is due by itself is nobody's to wait for.
        phone.pass(7.hours)
        assertNull(seen.last())
        assertEquals(2, phone.runs(first).size)
    }

    @Test
    fun aLargeFileMovesTheProgressWhileItIsSent() = test { cloud ->
        val phone = Phone(this, cloud).apply { connect() }
        val profile = phone.profile("p", "1.txt")
        val seen = mutableListOf<AskedProgress?>()
        backgroundScope.launch { phone.work.askedProgress.collect { seen += it } }
        phone.device.provider.afterUpload = { awaitCancellation() } // After one byte was reported.
        phone.work.start(backgroundScope)
        phone.work.requestBackup(profile.id)
        phone.pass(1.minutes)
        assertEquals(1.0 / "content of 1.txt".length, assertNotNull(seen.last()).share)
        // Turning it off ends the wait.
        phone.work.backupChanged(profile.id)
        phone.device.backups.save(phone.device.account().id, profile.copy(isEnabled = false), phone.device.clock.now())
        phone.pass(1.seconds)
        assertNull(seen.last())
    }
}
