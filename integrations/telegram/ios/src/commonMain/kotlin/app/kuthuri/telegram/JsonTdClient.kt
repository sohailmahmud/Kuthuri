package app.kuthuri.telegram

import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.concurrent.atomics.update
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.modules.SerializersModule
import org.drinkless.tdlib.TdApi

/** TDLib's C interface, td_json_client.h. The app passes in an implementation, so that nothing here links to TDLib. */
interface TdJson {
    fun createClient(): Int

    fun send(clientId: Int, request: String)

    /** Blocks for up to [timeoutSeconds]. Only ever called from one thread. */
    fun receive(timeoutSeconds: Double): String?

    fun execute(request: String): String?
}

@OptIn(ExperimentalAtomicApi::class)
internal class JsonTdClientFactory(private val library: TdJson) : TdClientFactory {
    private val clients = AtomicReference(emptyMap<Int, (TdApi.Object) -> Unit>())
    private val waiting = AtomicReference(emptyMap<Long, (TdApi.Object) -> Unit>())
    private val lastRequest = AtomicLong(0)

    init {
        // Errors only: more verbose TDLib logs can include message content.
        library.execute(encode(TdApi.SetLogVerbosityLevel(1)))
    }

    /** Passes on what TDLib says, for as long as [scope] lives. Call once per process: TDLib accepts one listener. */
    @OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
    fun listen(scope: CoroutineScope) {
        // It blocks, so it must not take a thread that others need.
        val thread = newSingleThreadContext("tdlib")
        scope.launch(thread) { while (true) library.receive(RECEIVE_SECONDS)?.let(::deliver) }
            .invokeOnCompletion { thread.close() }
    }

    override fun create(onUpdate: (TdApi.Object) -> Unit): TdClient {
        val clientId = library.createClient()
        clients.update { it + (clientId to onUpdate) }
        // TDLib starts a client at its first request.
        library.send(clientId, encode(TdApi.GetOption("version")))
        return TdClient { request, onResult ->
            val id = lastRequest.incrementAndFetch()
            waiting.update { it + (id to onResult) }
            library.send(clientId, encode(request, id))
        }
    }

    /** One reply or update. They come in the order TDLib made them. */
    internal fun deliver(message: String) {
        val content = json.parseToJsonElement(message).jsonObject
        val clientId = content["@client_id"]?.jsonPrimitive?.int ?: return
        val requestId = content["@extra"]?.jsonPrimitive?.long
        val value = decode(content)
        if (requestId != null) {
            val request = waiting.load()[requestId] ?: return
            waiting.update { it - requestId }
            request(value)
            return
        }
        clients.load()[clientId]?.invoke(value)
        if (value is TdApi.UpdateAuthorizationState && value.authorizationState is TdApi.AuthorizationStateClosed) {
            clients.update { it - clientId }
        }
    }

    internal companion object {
        const val RECEIVE_SECONDS = 10.0

        @OptIn(ExperimentalSerializationApi::class)
        val json = Json {
            classDiscriminator = "@type"
            namingStrategy = JsonNamingStrategy.SnakeCase
            ignoreUnknownKeys = true
            // TDLib leaves out what is empty, and newer versions add kinds of messages and chats.
            coerceInputValues = true
            serializersModule = SerializersModule {
                polymorphicDefaultDeserializer(TdApi.Object::class) { TdApi.Other.serializer() }
                polymorphicDefaultDeserializer(TdApi.AuthorizationState::class) { TdApi.OtherAuthorizationState.serializer() }
                polymorphicDefaultDeserializer(TdApi.ChatMemberStatus::class) { TdApi.OtherChatMemberStatus.serializer() }
                polymorphicDefaultDeserializer(TdApi.ChatType::class) { TdApi.OtherChatType.serializer() }
                polymorphicDefaultDeserializer(TdApi.MessageContent::class) { TdApi.OtherMessageContent.serializer() }
                polymorphicDefaultDeserializer(TdApi.MessageSendingState::class) { TdApi.OtherMessageSendingState.serializer() }
            }
        }

        fun encode(request: TdApi.Function<*>, id: Long? = null): String {
            val content = json.encodeToJsonElement(TdApi.Request.serializer(), request).jsonObject
            return if (id == null) content.toString() else JsonObject(content + ("@extra" to JsonPrimitive(id))).toString()
        }

        /** What cannot be read must not stop everything after it. */
        fun decode(content: JsonObject): TdApi.Object = try {
            json.decodeFromJsonElement(TdApi.Object.serializer(), content)
        } catch (e: SerializationException) {
            TdApi.Error(500, "TDLib's answer could not be read: ${content["@type"]}")
        }
    }
}

/** A session that speaks to TDLib through [library]. */
fun TelegramSession(config: TelegramConfig, library: TdJson, scope: CoroutineScope): TelegramSession =
    TelegramSession(config, JsonTdClientFactory(library).also { it.listen(scope) })
