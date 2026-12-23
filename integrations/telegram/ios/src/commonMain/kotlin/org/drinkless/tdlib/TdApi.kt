package org.drinkless.tdlib

import kotlin.io.encoding.Base64
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonElement

/**
 * The part of TDLib's interface that Kuthuri uses, shaped like the Java classes TDLib generates for Android. That lets
 * iOS, where TDLib speaks JSON, run the same code. Names and order follow td_api.tl of the version in
 * gradle/libs.versions.toml. Fields that are not needed are left out, and skipped when read.
 */
object TdApi {
    @Serializable
    sealed class Object

    @Serializable
    sealed interface Request

    sealed class Function<R : Object> : Request

    /** Anything not listed here. */
    @Serializable @SerialName("other")
    class Other : Object()

    @Serializable @SerialName("error")
    class Error(var code: Int = 0, var message: String = "") : Object()

    @Serializable @SerialName("ok")
    class Ok : Object()

    @Serializable @SerialName("emailAddressAuthenticationCodeInfo")
    class EmailAddressAuthenticationCodeInfo(var emailAddressPattern: String = "", var length: Int = 0) : Object()

    @Serializable @SerialName("formattedText")
    class FormattedText(var text: String = "", var entities: Array<JsonElement> = emptyArray()) : Object()

    @Serializable @SerialName("localFile")
    class LocalFile(
        var path: String = "",
        var canBeDownloaded: Boolean = false,
        var canBeDeleted: Boolean = false,
        var isDownloadingActive: Boolean = false,
        var isDownloadingCompleted: Boolean = false,
        var downloadOffset: Long = 0,
        var downloadedPrefixSize: Long = 0,
        var downloadedSize: Long = 0,
    ) : Object()

    @Serializable @SerialName("remoteFile")
    class RemoteFile(
        var id: String = "",
        var uniqueId: String = "",
        var isUploadingActive: Boolean = false,
        var isUploadingCompleted: Boolean = false,
        var uploadedSize: Long = 0,
    ) : Object()

    @Serializable @SerialName("file")
    class File(
        var id: Int = 0,
        var size: Long = 0,
        var expectedSize: Long = 0,
        var local: LocalFile = LocalFile(),
        var remote: RemoteFile = RemoteFile(),
    ) : Object()

    @Serializable @SerialName("thumbnail")
    class Thumbnail(
        var format: JsonElement? = null,
        var width: Int = 0,
        var height: Int = 0,
        var file: File = File(),
    ) : Object()

    @Serializable @SerialName("document")
    class Document(
        var fileName: String = "",
        var mimeType: String = "",
        var minithumbnail: JsonElement? = null,
        var thumbnail: Thumbnail? = null,
        var document: File = File(),
    ) : Object()

    @Serializable @SerialName("usernames")
    class Usernames(var activeUsernames: Array<String> = emptyArray()) : Object()

    @Serializable @SerialName("user")
    class User(var id: Long = 0) : Object()

    @Serializable @SerialName("supergroup")
    class Supergroup(
        var id: Long = 0,
        var usernames: Usernames? = null,
        var status: ChatMemberStatus = OtherChatMemberStatus,
    ) : Object()

    @Serializable @SerialName("supergroupFullInfo")
    class SupergroupFullInfo(var description: String = "", var memberCount: Int = 0) : Object()

    @Serializable @SerialName("message")
    class Message(
        var id: Long = 0,
        var chatId: Long = 0,
        var sendingState: MessageSendingState? = null,
        var date: Int = 0,
        var content: MessageContent = OtherMessageContent,
    ) : Object()

    @Serializable @SerialName("messages")
    class Messages(var totalCount: Int = 0, var messages: Array<Message?> = emptyArray()) : Object()

    @Serializable @SerialName("chat")
    class Chat(var id: Long = 0, var type: ChatType = OtherChatType) : Object()

    @Serializable @SerialName("chats")
    class Chats(var totalCount: Int = 0, var chatIds: LongArray = LongArray(0)) : Object()

    @Serializable @SerialName("linkPreviewOptions")
    class LinkPreviewOptions(
        var isDisabled: Boolean = false,
        var url: String = "",
        var forceSmallMedia: Boolean = false,
        var forceLargeMedia: Boolean = false,
        var showAboveText: Boolean = false,
    ) : Object()

    @Serializable @SerialName("inputThumbnail")
    class InputThumbnail(
        var thumbnail: InputFile = InputFileLocal(),
        var width: Int = 0,
        var height: Int = 0,
    ) : Object()

    @Serializable @SerialName("messageSendOptions")
    class MessageSendOptions(var disableNotification: Boolean = false) : Object()

    @Serializable
    sealed class EmailAddressAuthentication : Object()

    @Serializable @SerialName("emailAddressAuthenticationCode")
    class EmailAddressAuthenticationCode(var code: String = "") : EmailAddressAuthentication()

    @Serializable
    sealed class AuthorizationState : Object()

    @Serializable @SerialName("otherAuthorizationState")
    data object OtherAuthorizationState : AuthorizationState()

    @Serializable @SerialName("authorizationStateWaitTdlibParameters")
    class AuthorizationStateWaitTdlibParameters : AuthorizationState()

    @Serializable @SerialName("authorizationStateWaitPhoneNumber")
    class AuthorizationStateWaitPhoneNumber : AuthorizationState()

    @Serializable @SerialName("authorizationStateWaitPremiumPurchase")
    class AuthorizationStateWaitPremiumPurchase : AuthorizationState()

    @Serializable @SerialName("authorizationStateWaitEmailAddress")
    class AuthorizationStateWaitEmailAddress : AuthorizationState()

    @Serializable @SerialName("authorizationStateWaitEmailCode")
    class AuthorizationStateWaitEmailCode(var codeInfo: EmailAddressAuthenticationCodeInfo? = null) : AuthorizationState()

    @Serializable @SerialName("authorizationStateWaitCode")
    class AuthorizationStateWaitCode(var codeInfo: JsonElement? = null) : AuthorizationState()

    @Serializable @SerialName("authorizationStateWaitOtherDeviceConfirmation")
    class AuthorizationStateWaitOtherDeviceConfirmation(var link: String = "") : AuthorizationState()

    @Serializable @SerialName("authorizationStateWaitRegistration")
    class AuthorizationStateWaitRegistration : AuthorizationState()

    @Serializable @SerialName("authorizationStateWaitPassword")
    class AuthorizationStateWaitPassword(
        var passwordHint: String = "",
        var hasRecoveryEmailAddress: Boolean = false,
        var hasPassportData: Boolean = false,
        var recoveryEmailAddressPattern: String = "",
    ) : AuthorizationState()

    @Serializable @SerialName("authorizationStateReady")
    class AuthorizationStateReady : AuthorizationState()

    @Serializable @SerialName("authorizationStateLoggingOut")
    class AuthorizationStateLoggingOut : AuthorizationState()

    @Serializable @SerialName("authorizationStateClosing")
    class AuthorizationStateClosing : AuthorizationState()

    @Serializable @SerialName("authorizationStateClosed")
    class AuthorizationStateClosed : AuthorizationState()

    @Serializable
    sealed class InputFile : Object()

    @Serializable @SerialName("inputFileLocal")
    class InputFileLocal(var path: String = "") : InputFile()

    @Serializable
    sealed class ChatMemberStatus : Object()

    @Serializable @SerialName("otherChatMemberStatus")
    data object OtherChatMemberStatus : ChatMemberStatus()

    @Serializable @SerialName("chatMemberStatusCreator")
    class ChatMemberStatusCreator : ChatMemberStatus()

    @Serializable @SerialName("chatMemberStatusMember")
    class ChatMemberStatusMember : ChatMemberStatus()

    @Serializable
    sealed class MessageSendingState : Object()

    @Serializable @SerialName("otherMessageSendingState")
    data object OtherMessageSendingState : MessageSendingState()

    @Serializable @SerialName("messageSendingStatePending")
    class MessageSendingStatePending(var sendingId: Int = 0) : MessageSendingState()

    @Serializable
    sealed class ChatType : Object()

    @Serializable @SerialName("otherChatType")
    data object OtherChatType : ChatType()

    @Serializable @SerialName("chatTypeSupergroup")
    class ChatTypeSupergroup(var supergroupId: Long = 0, var isChannel: Boolean = false) : ChatType()

    @Serializable
    sealed class ChatList : Object()

    @Serializable @SerialName("chatListMain")
    class ChatListMain : ChatList()

    @Serializable @SerialName("chatListArchive")
    class ChatListArchive : ChatList()

    @Serializable
    sealed class MessageContent : Object()

    @Serializable @SerialName("otherMessageContent")
    data object OtherMessageContent : MessageContent()

    @Serializable @SerialName("messageText")
    class MessageText(
        var text: FormattedText = FormattedText(),
        var linkPreview: JsonElement? = null,
        var linkPreviewOptions: LinkPreviewOptions? = null,
    ) : MessageContent()

    @Serializable @SerialName("messageDocument")
    class MessageDocument(
        var document: Document = Document(),
        var caption: FormattedText = FormattedText(),
    ) : MessageContent()

    @Serializable @SerialName("messageChatDeleteMember")
    class MessageChatDeleteMember(var userId: Long = 0) : MessageContent()

    @Serializable
    sealed class InputMessageContent : Object()

    @Serializable @SerialName("inputMessageText")
    class InputMessageText(
        var text: FormattedText = FormattedText(),
        var linkPreviewOptions: LinkPreviewOptions = LinkPreviewOptions(),
        var clearDraft: Boolean = false,
    ) : InputMessageContent()

    @Serializable @SerialName("inputMessageDocument")
    class InputMessageDocument(
        var document: InputFile = InputFileLocal(),
        var thumbnail: InputThumbnail? = null,
        var disableContentTypeDetection: Boolean = false,
        var caption: FormattedText = FormattedText(),
    ) : InputMessageContent()

    @Serializable
    sealed class OptionValue : Object()

    @Serializable @SerialName("optionValueBoolean")
    class OptionValueBoolean(var value: Boolean = false) : OptionValue()

    @Serializable @SerialName("optionValueEmpty")
    class OptionValueEmpty : OptionValue()

    @Serializable
    sealed class Update : Object()

    @Serializable @SerialName("updateAuthorizationState")
    class UpdateAuthorizationState(var authorizationState: AuthorizationState = OtherAuthorizationState) : Update()

    @Serializable @SerialName("updateNewMessage")
    class UpdateNewMessage(var message: Message = Message()) : Update()

    @Serializable @SerialName("updateMessageSendSucceeded")
    class UpdateMessageSendSucceeded(var message: Message = Message(), var oldMessageId: Long = 0) : Update()

    @Serializable @SerialName("updateMessageSendFailed")
    class UpdateMessageSendFailed(
        var message: Message = Message(),
        var oldMessageId: Long = 0,
        var error: Error = Error(),
    ) : Update()

    @Serializable @SerialName("updateFile")
    class UpdateFile(var file: File = File()) : Update()

    @Serializable @SerialName("setTdlibParameters")
    class SetTdlibParameters(
        var useTestDc: Boolean = false,
        var databaseDirectory: String = "",
        var filesDirectory: String = "",
        @Serializable(Base64Bytes::class) var databaseEncryptionKey: ByteArray = ByteArray(0),
        var useFileDatabase: Boolean = false,
        var useChatInfoDatabase: Boolean = false,
        var useMessageDatabase: Boolean = false,
        var useSecretChats: Boolean = false,
        var apiId: Int = 0,
        var apiHash: String = "",
        var systemLanguageCode: String = "",
        var deviceModel: String = "",
        var systemVersion: String = "",
        var applicationVersion: String = "",
    ) : Function<Ok>()

    @Serializable @SerialName("setAuthenticationPhoneNumber")
    class SetAuthenticationPhoneNumber(var phoneNumber: String = "", var settings: JsonElement? = null) : Function<Ok>()

    @Serializable @SerialName("setAuthenticationEmailAddress")
    class SetAuthenticationEmailAddress(var emailAddress: String = "") : Function<Ok>()

    @Serializable @SerialName("checkAuthenticationEmailCode")
    class CheckAuthenticationEmailCode(
        var code: EmailAddressAuthentication = EmailAddressAuthenticationCode(),
    ) : Function<Ok>()

    @Serializable @SerialName("checkAuthenticationCode")
    class CheckAuthenticationCode(var code: String = "") : Function<Ok>()

    @Serializable @SerialName("requestQrCodeAuthentication")
    class RequestQrCodeAuthentication(var otherUserIds: LongArray = LongArray(0)) : Function<Ok>()

    @Serializable @SerialName("checkAuthenticationPassword")
    class CheckAuthenticationPassword(var password: String = "") : Function<Ok>()

    @Serializable @SerialName("logOut")
    class LogOut : Function<Ok>()

    @Serializable @SerialName("close")
    class Close : Function<Ok>()

    @Serializable @SerialName("getMe")
    class GetMe : Function<User>()

    @Serializable @SerialName("getSupergroup")
    class GetSupergroup(var supergroupId: Long = 0) : Function<Supergroup>()

    @Serializable @SerialName("getSupergroupFullInfo")
    class GetSupergroupFullInfo(var supergroupId: Long = 0) : Function<SupergroupFullInfo>()

    @Serializable @SerialName("getChat")
    class GetChat(var chatId: Long = 0) : Function<Chat>()

    @Serializable @SerialName("getMessage")
    class GetMessage(var chatId: Long = 0, var messageId: Long = 0) : Function<Message>()

    @Serializable @SerialName("loadChats")
    class LoadChats(var chatList: ChatList = ChatListMain(), var limit: Int = 0) : Function<Ok>()

    @Serializable @SerialName("getChats")
    class GetChats(var chatList: ChatList = ChatListMain(), var limit: Int = 0) : Function<Chats>()

    @Serializable @SerialName("getChatHistory")
    class GetChatHistory(
        var chatId: Long = 0,
        var fromMessageId: Long = 0,
        var offset: Int = 0,
        var limit: Int = 0,
        var onlyLocal: Boolean = false,
    ) : Function<Messages>()

    @Serializable @SerialName("sendMessage")
    class SendMessage(
        var chatId: Long = 0,
        var options: MessageSendOptions = MessageSendOptions(),
        var inputMessageContent: InputMessageContent = InputMessageText(),
    ) : Function<Message>()

    @Serializable @SerialName("deleteMessages")
    class DeleteMessages(
        var chatId: Long = 0,
        var messageIds: LongArray = LongArray(0),
        var revoke: Boolean = false,
    ) : Function<Ok>()

    @Serializable @SerialName("createNewSupergroupChat")
    class CreateNewSupergroupChat(
        var title: String = "",
        var isChannel: Boolean = false,
        var description: String = "",
    ) : Function<Chat>()

    @Serializable @SerialName("downloadFile")
    class DownloadFile(
        var fileId: Int = 0,
        var priority: Int = 0,
        var offset: Long = 0,
        var limit: Long = 0,
        var synchronous: Boolean = false,
    ) : Function<File>()

    @Serializable @SerialName("cancelDownloadFile")
    class CancelDownloadFile(var fileId: Int = 0, var onlyIfPending: Boolean = false) : Function<Ok>()

    @Serializable @SerialName("deleteFile")
    class DeleteFile(var fileId: Int = 0) : Function<Ok>()

    @Serializable @SerialName("getOption")
    class GetOption(var name: String = "") : Function<Object>()

    @Serializable @SerialName("setOption")
    class SetOption(var name: String = "", var value: OptionValue = OptionValueEmpty()) : Function<Ok>()

    @Serializable @SerialName("setLogVerbosityLevel")
    class SetLogVerbosityLevel(var newVerbosityLevel: Int = 0) : Function<Ok>()

    internal object Base64Bytes : KSerializer<ByteArray> {
        override val descriptor = PrimitiveSerialDescriptor("bytes", PrimitiveKind.STRING)
        override fun serialize(encoder: Encoder, value: ByteArray) = encoder.encodeString(Base64.encode(value))
        override fun deserialize(decoder: Decoder) = Base64.decode(decoder.decodeString())
    }
}
