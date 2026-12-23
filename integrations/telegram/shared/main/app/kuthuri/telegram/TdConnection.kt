package app.kuthuri.telegram

import app.kuthuri.storage.StorageException
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.update
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.suspendCancellableCoroutine
import org.drinkless.tdlib.TdApi

/** Coroutine access to one [TdClient], from creation until TDLib closes it. */
@OptIn(ExperimentalAtomicApi::class)
internal class TdConnection(factory: TdClientFactory, private val onAuthState: (TdApi.AuthorizationState) -> Unit) {
    private val subscribers = AtomicReference(emptyList<Channel<TdApi.Object>>())

    @Volatile
    private var closed = false
    private val client = factory.create(::onUpdate)

    private fun onUpdate(update: TdApi.Object) {
        if (update is TdApi.UpdateAuthorizationState) {
            onAuthState(update.authorizationState)
        } else {
            subscribers.load().forEach { it.trySend(update) }
        }
    }

    suspend fun <R : TdApi.Object> send(request: TdApi.Function<R>): R = suspendCancellableCoroutine { continuation ->
        if (closed) {
            continuation.resumeWithException(StorageException.Unauthorized())
            return@suspendCancellableCoroutine
        }
        client.send(request) { result ->
            if (result is TdApi.Error) {
                val error = if (closed) StorageException.Unauthorized() else result.toStorageException()
                continuation.resumeWithException(error)
            } else {
                @Suppress("UNCHECKED_CAST")
                continuation.resume(result as R)
            }
        }
    }

    /** For requests whose outcome does not matter. */
    fun request(request: TdApi.Function<*>) = client.send(request) {}

    /**
     * Runs [block] with every update from this point on. Subscribe before sending a request whose outcome is an
     * update: it can arrive ahead of the request's own result. The channel fails if the session ends.
     */
    suspend fun <T> withUpdates(block: suspend (ReceiveChannel<TdApi.Object>) -> T): T {
        val channel = Channel<TdApi.Object>(Channel.UNLIMITED)
        subscribers.update { it + channel }
        if (closed) channel.close(StorageException.Unauthorized())
        try {
            return block(channel)
        } finally {
            subscribers.update { it - channel }
            channel.cancel()
        }
    }

    fun markClosed() {
        closed = true
        subscribers.load().forEach { it.close(StorageException.Unauthorized()) }
    }
}

private val floodWait = Regex("""(?:retry after |FLOOD_(?:PREMIUM_)?WAIT_)(\d+)""", RegexOption.IGNORE_CASE)

internal fun TdApi.Error.toStorageException(): StorageException {
    val wait = floodWait.find(message)?.groupValues?.get(1)?.toLongOrNull()
    return when {
        code == 429 || wait != null -> StorageException.RateLimited((wait ?: 30).seconds)
        code == 401 -> StorageException.Unauthorized(message)
        code == 404 -> StorageException.NotFound(message)
        code >= 500 || code < 0 -> StorageException.Transient(message)
        else -> StorageException.Rejected(message)
    }
}
