package app.kuthuri.telegram

import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.FileSystem
import okio.Path.Companion.toPath
import org.drinkless.tdlib.TdApi

/**
 * A pretend Telegram for the whole app, to see and test its screens without an account. Any phone number, the code 11111 and any
 * password sign in. It forgets everything when the app ends. Only in builds with `-Pkuthuri.sample=true`.
 */
class SampleTelegram : TdJson {
    private val directory = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "telegram-${Uuid.random()}"
    private val telegram = FakeTelegram().apply {
        keep = { path ->
            FileSystem.SYSTEM.createDirectories(directory)
            (directory / Uuid.random().toString()).also { FileSystem.SYSTEM.copy(path.toPath(), it) }.toString()
        }
    }
    private val requests = Channel<Pair<Int, String>>(Channel.UNLIMITED)
    // Both are only used by the one thread that calls receive.
    private val answers = ArrayDeque<String>()
    private val clients = mutableMapOf<Int, TdClient>()
    private var last = 0

    override fun createClient() = ++last

    override fun execute(request: String): String? = null

    override fun send(clientId: Int, request: String) {
        requests.trySend(clientId to request)
    }

    override fun receive(timeoutSeconds: Double): String? {
        if (answers.isEmpty()) {
            runBlocking { withTimeoutOrNull(timeoutSeconds.seconds) { requests.receive() } }?.let { (id, request) -> handle(id, request) }
        }
        return answers.removeFirstOrNull()
    }

    private fun handle(clientId: Int, request: String) {
        val client = clients.getOrPut(clientId) { telegram.create { answer(clientId, it) } }
        val content = JsonTdClientFactory.json.parseToJsonElement(request).jsonObject
        val extra = content["@extra"] ?: return
        val function = JsonTdClientFactory.json.decodeFromJsonElement(TdApi.Request.serializer(), content) as TdApi.Function<*>
        client.send(function) { answer(clientId, it, extra.jsonPrimitive) }
    }

    private fun answer(clientId: Int, value: TdApi.Object, extra: JsonPrimitive? = null) {
        val content = JsonTdClientFactory.json.encodeToJsonElement(TdApi.Object.serializer(), value).jsonObject
        answers += JsonObject(content + ("@client_id" to JsonPrimitive(clientId)) + listOfNotNull(extra?.let { "@extra" to it })).toString()
    }
}
