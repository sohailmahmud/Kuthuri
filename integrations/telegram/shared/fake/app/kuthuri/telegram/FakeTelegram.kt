package app.kuthuri.telegram

import okio.FileSystem
import okio.Path.Companion.toPath
import org.drinkless.tdlib.TdApi

/** Scripted TDLib with just enough behaviour for one account: channels, messages and the sign-in state machine. */
internal class FakeTelegram : TdClientFactory {
    class Channel(
        val id: Long, val description: String, val owned: Boolean, val members: Int = 1, val publicName: String? = null,
    ) {
        val chatId get() = -1_000_000_000_000 - id
    }

    val channels = mutableListOf<Channel>()
    val messages = mutableListOf<TdApi.Message>()
    val requests = mutableListOf<TdApi.Function<*>>()
    var clientsCreated = 0
    var databaseKeyRejected = false

    /** Overrides the reply to a request when it returns non-null. */
    var intercept: (TdApi.Function<*>) -> TdApi.Object? = { null }

    /** What becomes of a sent message; null leaves it pending. */
    var onSend: (pending: TdApi.Message) -> TdApi.Object? = { pending ->
        val delivered = message(nextId++, pending.content)
        messages += delivered
        TdApi.UpdateMessageSendSucceeded(delivered, pending.id)
    }
    /** Where to find a sent file later. Whoever sent it may delete it. */
    var keep: (path: String) -> String = { it }
    private var nextId = 1L
    private var update: (TdApi.Object) -> Unit = {}

    override fun create(onUpdate: (TdApi.Object) -> Unit): TdClient {
        clientsCreated++
        update = onUpdate
        auth(TdApi.AuthorizationStateWaitTdlibParameters())
        return TdClient { request, onResult ->
            requests += request
            onResult(intercept(request) ?: reply(request))
        }
    }

    fun auth(state: TdApi.AuthorizationState) = update(TdApi.UpdateAuthorizationState(state))

    fun push(value: TdApi.Object) = update(value)

    fun endSession() {
        auth(TdApi.AuthorizationStateLoggingOut())
        auth(TdApi.AuthorizationStateClosed())
    }

    fun message(id: Long, content: TdApi.MessageContent) = TdApi.Message().apply {
        this.id = id
        chatId = channels.first().chatId
        date = 1_800_000_000 + id.toInt()
        this.content = content
    }

    private fun reply(request: TdApi.Function<*>): TdApi.Object = when (request) {
        is TdApi.SetTdlibParameters ->
            if (databaseKeyRejected) {
                databaseKeyRejected = false
                TdApi.Error(401, "Wrong database encryption key")
            } else {
                auth(TdApi.AuthorizationStateWaitPhoneNumber())
                TdApi.Ok()
            }
        is TdApi.Close -> TdApi.Ok().also { auth(TdApi.AuthorizationStateClosed()) }
        is TdApi.SetAuthenticationPhoneNumber ->
            TdApi.Ok().also { auth(TdApi.AuthorizationStateWaitCode(null)) }
        is TdApi.CheckAuthenticationCode ->
            if (request.code == "11111") {
                auth(TdApi.AuthorizationStateWaitPassword("pet", false, false, ""))
                TdApi.Ok()
            } else {
                TdApi.Error(400, "PHONE_CODE_INVALID")
            }
        is TdApi.CheckAuthenticationPassword -> TdApi.Ok().also { auth(TdApi.AuthorizationStateReady()) }
        is TdApi.LogOut -> TdApi.Ok().also { endSession() }
        is TdApi.GetMe -> TdApi.User().apply { id = 77 }
        is TdApi.LoadChats -> TdApi.Error(404, "Not Found")
        is TdApi.GetChats ->
            if (request.chatList is TdApi.ChatListMain) {
                TdApi.Chats(channels.size, channels.map { it.chatId }.toLongArray())
            } else {
                TdApi.Chats(0, LongArray(0))
            }
        is TdApi.GetChat -> channels.find { it.chatId == request.chatId }?.let { chat(it) }
            ?: TdApi.Error(400, "Chat not found")
        is TdApi.GetSupergroup -> TdApi.Supergroup().apply {
            usernames = channels.first { it.id == request.supergroupId }.publicName
                ?.let { TdApi.Usernames().apply { activeUsernames = arrayOf(it) } }
            status = if (channels.first { it.id == request.supergroupId }.owned) {
                TdApi.ChatMemberStatusCreator()
            } else {
                TdApi.ChatMemberStatusMember()
            }
        }
        is TdApi.GetSupergroupFullInfo -> TdApi.SupergroupFullInfo().apply {
            description = channels.first { it.id == request.supergroupId }.description
            memberCount = channels.first { it.id == request.supergroupId }.members
        }
        is TdApi.CreateNewSupergroupChat ->
            chat(Channel(500, request.description, owned = true).also { channels += it })
        is TdApi.SendMessage -> {
            val pending = message(-nextId++, stored(request.inputMessageContent))
            // The outcome arrives before the reply, which TDLib permits.
            onSend(pending)?.let(update)
            pending
        }
        is TdApi.GetMessage -> messages.find { it.id == request.messageId } ?: TdApi.Error(404, "Not Found")
        is TdApi.GetChatHistory -> {
            val older = messages.sortedByDescending { it.id }
                .filter { request.fromMessageId == 0L || it.id < request.fromMessageId }
            TdApi.Messages(messages.size, older.take(2).toTypedArray())
        }
        is TdApi.DeleteMessages -> TdApi.Ok().also { messages.removeAll { it.id in request.messageIds } }
        is TdApi.DownloadFile -> messages.firstNotNullOf { m ->
            val document = (m.content as? TdApi.MessageDocument)?.document
            listOfNotNull(document?.document, document?.thumbnail?.file).find { it.id == request.fileId }
        }.let { stored ->
            // The receiver may move what it gets, and download it again later.
            TdApi.File().apply {
                id = stored.id
                size = stored.size
                remote = stored.remote
                local = TdApi.LocalFile().apply {
                    path = if (stored.local.isDownloadingCompleted) keep(stored.local.path) else stored.local.path
                    isDownloadingCompleted = stored.local.isDownloadingCompleted
                }
            }
        }
        else -> TdApi.Ok()
    }

    private fun chat(channel: Channel) = TdApi.Chat().apply {
        id = channel.chatId
        type = TdApi.ChatTypeSupergroup(channel.id, true)
    }

    @Suppress("REDUNDANT_ELSE_IN_WHEN") // The Java classes are not sealed.
    private fun stored(input: TdApi.InputMessageContent): TdApi.MessageContent = when (input) {
        is TdApi.InputMessageDocument -> {
            val path = (input.document as TdApi.InputFileLocal).path
            val file = file(path)
            val thumbnail = input.thumbnail?.let {
                TdApi.Thumbnail(null, 0, 0, file((it.thumbnail as TdApi.InputFileLocal).path))
            }
            TdApi.MessageDocument(TdApi.Document(path.toPath().name, "", null, thumbnail, file), input.caption)
        }
        is TdApi.InputMessageText -> TdApi.MessageText(input.text, null, null)
        else -> error("Unexpected content")
    }

    private fun file(path: String) = TdApi.File().apply {
        id = nextId++.toInt()
        size = FileSystem.SYSTEM.metadata(path.toPath()).size!!
        local = TdApi.LocalFile().apply {
            this.path = keep(path)
            isDownloadingCompleted = true
        }
        remote = TdApi.RemoteFile()
    }
}
