package app.kuthuri.shared

import app.kuthuri.vault.VaultManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Locks the vault once the app has been out of sight for a while. [uptime] is in milliseconds and counts sleep. */
class VaultAutoLock(private val vault: VaultManager, private val scope: CoroutineScope, private val uptime: () -> Long) {
    private var hiddenSince: Long? = null
    private var timer: Job? = null

    fun onHidden() {
        hiddenSince = uptime()
        timer = scope.launch {
            delay(LOCK_AFTER_MS)
            vault.lock()
        }
    }

    fun onShown() {
        timer?.cancel()
        // The system may have frozen the app, and its timers with it.
        val wasHiddenLong = hiddenSince?.let { uptime() - it >= LOCK_AFTER_MS } ?: false
        hiddenSince = null
        if (wasHiddenLong) scope.launch { vault.lock() }
    }

    private companion object {
        /** Long enough to choose files in another app. */
        const val LOCK_AFTER_MS = 60_000L
    }
}
