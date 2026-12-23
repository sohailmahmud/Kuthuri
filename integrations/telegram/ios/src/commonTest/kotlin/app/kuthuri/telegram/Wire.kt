package app.kuthuri.telegram

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.drinkless.tdlib.TdApi

/** Everything said to and by [telegram] passes through JSON, as it does with the real TDLib. */
internal fun wire(telegram: FakeTelegram): TdClientFactory {
    lateinit var factory: JsonTdClientFactory
    val clients = mutableMapOf<Int, TdClient>()
    val json = JsonTdClientFactory.json
    fun answer(clientId: Int, value: TdApi.Object, extra: JsonPrimitive? = null) {
        val content = json.encodeToJsonElement(TdApi.Object.serializer(), value).jsonObject
        factory.deliver(JsonObject(content + ("@client_id" to JsonPrimitive(clientId)) + listOfNotNull(extra?.let { "@extra" to it })).toString())
    }
    val library = object : TdJson {
        private var last = 0
        override fun createClient() = ++last
        override fun receive(timeoutSeconds: Double): String? = null
        override fun execute(request: String): String? = null
        override fun send(clientId: Int, request: String) {
            // As in reality, a client says nothing before its first request.
            val client = clients.getOrPut(clientId) { telegram.create { answer(clientId, it) } }
            val content = json.parseToJsonElement(request).jsonObject
            val extra = content["@extra"] as? JsonPrimitive ?: return
            client.send(json.decodeFromJsonElement(TdApi.Request.serializer(), content) as TdApi.Function<*>) { answer(clientId, it, extra) }
        }
    }
    return JsonTdClientFactory(library).also { factory = it }
}
