package app.kuthuri.telegram

import org.drinkless.tdlib.TdApi

/** One TDLib client instance. Callbacks arrive on TDLib's own thread and must not block. */
internal fun interface TdClient {
    fun send(request: TdApi.Function<*>, onResult: (TdApi.Object) -> Unit)
}

internal fun interface TdClientFactory {
    fun create(onUpdate: (TdApi.Object) -> Unit): TdClient
}
