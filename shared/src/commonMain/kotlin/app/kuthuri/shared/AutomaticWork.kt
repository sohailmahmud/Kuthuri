package app.kuthuri.shared

import app.kuthuri.domain.Account
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.AuthState
import app.kuthuri.domain.BackupProfile
import app.kuthuri.domain.BackupRun
import app.kuthuri.domain.BackupStatus
import app.kuthuri.domain.BackupStore
import app.kuthuri.domain.ProfileId
import app.kuthuri.domain.SyncJournal
import app.kuthuri.storage.StorageException
import app.kuthuri.storage.StorageProvider
import app.kuthuri.transfers.BackupEngine
import app.kuthuri.transfers.DrainResult
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.StorageStatus
import app.kuthuri.transfers.SyncEngine
import app.kuthuri.transfers.TransferEngine
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** What the device offers at the moment. */
data class Conditions(val isOnline: Boolean, val isUnmetered: Boolean, val isCharging: Boolean)

/** How far the backups and imports are that the user asked for and that are not finished. */
data class AskedProgress(
    /** From 0 to 1, for all of them together. */
    val share: Double,
    /** Of the one being made. Zero while it is still looking for files. */
    val files: Int,
    val totalFiles: Int,
    val isImport: Boolean,
    /** True if none can go on for now, for example because there is no Wi-Fi. */
    val isWaiting: Boolean,
)

/**
 * Decides when to send, synchronise and back up. Android leaves this to WorkManager. iOS only offers to wake the app
 * now and then, so here it is the app that keeps track, for as long as the system lets it run.
 *
 * Nothing is lost when it is stopped at any point: what is left to do is worked out anew from the database.
 */
class AutomaticWork(
    private val auth: AuthGateway,
    private val coordinator: StorageCoordinator,
    private val transfers: TransferEngine,
    private val sync: SyncEngine,
    private val backups: BackupEngine,
    private val store: BackupStore,
    private val journal: SyncJournal,
    private val provider: StorageProvider,
    private val conditions: StateFlow<Conditions>,
    private val clock: Clock,
) {
    private class Running(val id: ProfileId, val stop: CompletableDeferred<Unit> = CompletableDeferred())

    private val transfersWanted = Channel<Unit>(Channel.CONFLATED)
    private val syncWanted = Channel<Unit>(Channel.CONFLATED)

    /** Backups the user asked for. They do not wait for a charger. */
    private val asked = MutableStateFlow(emptySet<ProfileId>())
    private val pausedUntil = MutableStateFlow(emptyMap<ProfileId, Instant>())
    private val running = MutableStateFlow<Running?>(null)
    private val settingsChanged = MutableStateFlow(0)

    /** The backup being made, if any. */
    val runningBackup = running.map { it?.id }

    /** Backups the user asked for that have not finished, for example because there is no Wi-Fi. */
    val waitingBackups: StateFlow<Set<ProfileId>> = asked

    /** Null when the user asked for none, or all have finished. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val askedProgress: Flow<AskedProgress?> = coordinator.status.flatMapLatest { status ->
        val account = (status as? StorageStatus.Ready)?.account ?: return@flatMapLatest flowOf(null)
        // Those that finished count too, or the share would start again with each.
        val seen = mutableSetOf<ProfileId>()
        var reached = 0.0
        val state = combine(asked, running, pausedUntil, conditions, ::Asked)
        combine(state, store.observeStatus(account.id), transfers.currentShare) { now, statuses, current ->
            if (now.asked.isEmpty()) {
                seen.clear()
                reached = 0.0
                return@combine null
            }
            seen += now.asked
            val status = statuses.find { it.profile.id == now.running?.id && it.profile.id in now.asked }
            val run = status?.lastRun?.takeIf { it.finishedAt == null }
            val files = run?.let { it.done + it.failed } ?: 0
            val total = run?.total ?: 0
            val isWaiting = status == null &&
                statuses.none { it.profile.id in now.asked && isAllowed(it.profile, now.conditions) && !isPaused(it.profile.id) }
            // A later run only counts what is left, so it starts again. Otherwise a file is sent a moment before it is counted.
            if (isWaiting) reached = 0.0
            val finished = seen.size - now.asked.size
            reached = maxOf(reached, (finished + if (total > 0) minOf((files + current) / total, 1.0) else 0.0) / seen.size)
            AskedProgress(
                share = reached,
                files = files,
                totalFiles = total,
                isImport = status?.profile?.isImport == true,
                isWaiting = isWaiting,
            )
        }
    }.distinctUntilChanged()

    private class Asked(val asked: Set<ProfileId>, val running: Running?, val paused: Map<ProfileId, Instant>, val conditions: Conditions)

    /** Call after adding to the transfer queue. */
    fun requestTransfers() {
        transfersWanted.trySend(Unit)
    }

    fun requestBackup(id: ProfileId) {
        pausedUntil.update { it - id }
        asked.update { it + id }
    }

    /** Call after changing or deleting a profile, or to stop its backup. A run under the old settings ends. */
    fun backupChanged(id: ProfileId) {
        asked.update { it - id }
        pausedUntil.update { it - id }
        running.value?.takeIf { it.id == id }?.stop?.complete(Unit)
        settingsChanged.update { it + 1 }
    }

    /** Works for as long as [scope] lives, and starts anew after each sign-in. */
    fun start(scope: CoroutineScope) {
        scope.launch {
            coordinator.status.collectLatest { status -> if (status is StorageStatus.Ready) work(status.account) }
        }
    }

    /**
     * For when the system wakes the app: does what is due and returns. Can be cancelled at any moment. Work that
     * [start] is already doing is waited for, not repeated.
     */
    suspend fun runDue() {
        val account = withTimeoutOrNull(2.minutes) { awaitAccount() } ?: return
        attempt { sync.sync(account) }
        attempt { transfers.drain(account) }
        for (profile in due(account)) backUp(account, profile)
    }

    /** When [runDue] will next have a backup to make. Null if there is none planned. */
    suspend fun nextBackup(): Instant? {
        val account = (coordinator.status.value as? StorageStatus.Ready)?.account ?: return null
        return store.observeStatus(account.id).first().mapNotNull { dueAt(it) }.minOrNull()
    }

    /** Null if only the user can help, for example by signing in. */
    private suspend fun awaitAccount(): Account? = combine(coordinator.status, auth.state, ::Pair).first { (status, auth) ->
        val needsUser = auth !is AuthState.Ready && auth !is AuthState.Initializing && auth !is AuthState.SigningOut
        status is StorageStatus.Ready || status is StorageStatus.Failed || needsUser
    }.first.let { (it as? StorageStatus.Ready)?.account }

    private suspend fun work(account: Account) = coroutineScope {
        launch { watchForChanges(account) }
        launch { keepSynchronised(account) }
        launch { keepTransferring(account) }
        launch { keepBackingUp(account) }
        transfersWanted.trySend(Unit)
    }

    /** Asks for a sync after changes here and elsewhere. */
    @OptIn(FlowPreview::class)
    private suspend fun watchForChanges(account: Account) {
        val here = journal.observePending(account.id).filterNotNull().map {}
        // It ends with the session. This starts again once there is a new one.
        val elsewhere = provider.changes(account.containerRef).catch { if (it !is StorageException) throw it }
        // Lets a burst of changes travel together.
        merge(here, elsewhere).onStart { emit(Unit) }.debounce(2.seconds).collect { syncWanted.trySend(Unit) }
    }

    private suspend fun keepSynchronised(account: Account) {
        for (request in syncWanted) {
            var pause = 30.seconds
            while (true) {
                awaitOnline()
                // If the session ended, this is about to be cancelled.
                if (attempt { sync.sync(account) } != null) break
                withTimeoutOrNull(pause) { syncWanted.receive() }
                pause = minOf(pause * 2, LONGEST_PAUSE)
            }
        }
    }

    private suspend fun keepTransferring(account: Account) {
        for (request in transfersWanted) {
            while (true) {
                awaitOnline()
                val result = attempt { transfers.drain(account) } ?: DrainResult.RetryLater(SHORTEST_PAUSE)
                if (result is DrainResult.SignedOut) return
                // A new transfer may be allowed even if an earlier one has to wait.
                if (result is DrainResult.RetryLater) withTimeoutOrNull(result.after) { transfersWanted.receive() } else break
            }
        }
    }

    private suspend fun keepBackingUp(account: Account) {
        while (true) {
            val seen = Triple(asked.value, settingsChanged.value, conditions.value)
            val profiles = store.profiles(account.id).filter { it.isEnabled }
            val next = profiles.find { it.id in asked.value && isAllowed(it, conditions.value) && !isPaused(it.id) }
                ?: due(account).firstOrNull()
            if (next != null) {
                if (backUp(account, next) is DrainResult.SignedOut) return
            } else {
                // Until something changes, or time makes another one due.
                withTimeoutOrNull(1.minutes) {
                    combine(asked, settingsChanged, conditions, ::Triple).first { it != seen }
                }
            }
        }
    }

    /** Returns null if it was cut short because the conditions changed or the user stopped it. */
    private suspend fun backUp(account: Account, profile: BackupProfile): DrainResult? = coroutineScope {
        val current = Running(profile.id)
        val work = async(start = CoroutineStart.LAZY) {
            attempt { backups.run(account, profile.id) } ?: DrainResult.RetryLater(SHORTEST_PAUSE)
        }
        val lost = async { conditions.first { !isAllowed(profile, it) } }
        running.value = current
        try {
            val result = select {
                work.onAwait { it }
                current.stop.onAwait { null }
                lost.onAwait { null }
            }
            if (result is DrainResult.RetryLater) {
                pausedUntil.update { it + (profile.id to clock.now() + result.after.coerceIn(SHORTEST_PAUSE, LONGEST_PAUSE)) }
            }
            if (result == DrainResult.Finished) asked.update { it - profile.id }
            result
        } finally {
            work.cancelAndJoin()
            lost.cancel()
            running.compareAndSet(current, null)
        }
    }

    private suspend fun due(account: Account): List<BackupProfile> {
        val now = clock.now()
        return store.observeStatus(account.id).first()
            .filter { status -> dueAt(status)?.let { it <= now } == true && isAllowed(status.profile, conditions.value) }
            .map { it.profile }
    }

    private fun dueAt(status: BackupStatus): Instant? {
        val profile = status.profile
        if (!profile.isEnabled) return null
        val run = status.lastRun
        val planned = when {
            // Also one that was running when the app was killed.
            run == null || run.outcome != BackupRun.Outcome.COMPLETED -> Instant.DISTANT_PAST
            profile.isImport -> return null
            else -> run.startedAt + profile.interval
        }
        return maxOf(planned, pausedUntil.value[profile.id] ?: planned)
    }

    private fun isPaused(id: ProfileId) = pausedUntil.value[id]?.let { it > clock.now() } == true

    private fun isAllowed(profile: BackupProfile, now: Conditions) = now.isOnline &&
        (now.isUnmetered || !profile.unmeteredOnly) &&
        (now.isCharging || !profile.chargingOnly || profile.isImport || profile.id in asked.value)

    /** Null if it failed. A full disk, for example, must neither end all other work nor the app. */
    private suspend fun <T : Any> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun awaitOnline() {
        conditions.first { it.isOnline }
    }

    private companion object {
        val SHORTEST_PAUSE: Duration = 1.minutes
        val LONGEST_PAUSE: Duration = 60.minutes
    }
}
