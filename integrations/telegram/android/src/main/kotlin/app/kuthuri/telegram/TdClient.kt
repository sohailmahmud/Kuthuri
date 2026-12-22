package app.kuthuri.telegram

import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi

/** One TDLib client instance. Callbacks arrive on TDLib's own thread and must not block. */
internal fun interface TdClient {
    fun send(request: TdApi.Function<*>, onResult: (TdApi.Object) -> Unit)
}

internal fun interface TdClientFactory {
    fun create(onUpdate: (TdApi.Object) -> Unit): TdClient
}

internal object NativeTdClientFactory : TdClientFactory {
    override fun create(onUpdate: (TdApi.Object) -> Unit): TdClient {
        // Errors only: more verbose TDLib logs can include message content.
        Client.execute(TdApi.SetLogVerbosityLevel(1))
        val client = Client.create({ onUpdate(it) }, null, null)
        return TdClient { request, onResult -> client.send(request) { onResult(it) } }
    }
}
