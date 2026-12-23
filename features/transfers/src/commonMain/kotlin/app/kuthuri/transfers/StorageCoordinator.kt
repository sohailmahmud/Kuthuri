package app.kuthuri.transfers

import app.kuthuri.domain.Account
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.AuthState
import app.kuthuri.domain.FileIndex
import app.kuthuri.storage.StorageException
import app.kuthuri.storage.StorageProvider
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface StorageStatus {
    data object SignedOut : StorageStatus

    data object Connecting : StorageStatus

    /** First use on this device: reading what the account already holds. */
    data object BuildingIndex : StorageStatus

    data class Ready(val account: Account) : StorageStatus

    data class Failed(val message: String) : StorageStatus
}

/** Null unless the storage is ready for use. */
val StorageStatus.account: Account? get() = (this as? StorageStatus.Ready)?.account

/** Turns a signed-in session into a usable account: finds its container and makes sure the index is populated. */
class StorageCoordinator(
    private val auth: AuthGateway,
    private val provider: StorageProvider,
    private val index: FileIndex,
    private val sync: SyncEngine,
    private val clock: Clock,
) {
    private val mutableStatus = MutableStateFlow<StorageStatus>(StorageStatus.SignedOut)
    val status: StateFlow<StorageStatus> = mutableStatus

    private val retries = MutableStateFlow(0)

    fun start(scope: CoroutineScope) {
        scope.launch {
            val signedIn = auth.state.map { it is AuthState.Ready }.distinctUntilChanged()
            combine(signedIn, retries, ::Pair).collectLatest { (ready, _) ->
                if (ready) connect() else mutableStatus.value = StorageStatus.SignedOut
            }
        }
    }

    fun retry() = retries.update { it + 1 }

    private suspend fun connect() {
        var backoff = 2.seconds
        while (true) {
            mutableStatus.value = StorageStatus.Connecting
            try {
                val container = provider.connect { index.findAccount(provider.id, it)?.containerRef }
                val account = index.saveAccount(provider.id, container.accountKey, container.ref, clock.now())
                if (account.lastFullScanAt == null) {
                    // Uploading before this finishes would miss duplicates already stored by other devices.
                    mutableStatus.value = StorageStatus.BuildingIndex
                    sync.refresh(account)
                }
                mutableStatus.value = StorageStatus.Ready(account)
                return
            } catch (_: StorageException.Unauthorized) {
                mutableStatus.value = StorageStatus.SignedOut
                return
            } catch (e: StorageException.RateLimited) {
                delay(e.retryAfter)
            } catch (_: StorageException.Transient) {
                delay(backoff)
                backoff = minOf(backoff * 2, 60.seconds)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Besides what Telegram refuses, this covers a full disk. Crashing would happen again at every start.
                mutableStatus.value = StorageStatus.Failed(e.message ?: "The local index could not be used")
                return
            }
        }
    }
}
