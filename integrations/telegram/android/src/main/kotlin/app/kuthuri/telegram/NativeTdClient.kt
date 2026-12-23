package app.kuthuri.telegram

import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi

internal object NativeTdClientFactory : TdClientFactory {
    override fun create(onUpdate: (TdApi.Object) -> Unit): TdClient {
        // Errors only: more verbose TDLib logs can include message content.
        Client.execute(TdApi.SetLogVerbosityLevel(1))
        val client = Client.create({ onUpdate(it) }, null, null)
        return TdClient { request, onResult -> client.send(request) { onResult(it) } }
    }
}

fun TelegramSession(config: TelegramConfig) = TelegramSession(config, NativeTdClientFactory)
