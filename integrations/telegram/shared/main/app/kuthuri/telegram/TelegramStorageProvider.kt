package app.kuthuri.telegram

import app.kuthuri.domain.RemoteRef
import app.kuthuri.storage.JournalRecord
import app.kuthuri.storage.Manifest
import app.kuthuri.storage.ManifestCodec
import app.kuthuri.storage.ManifestKind
import app.kuthuri.storage.ObjectManifest
import app.kuthuri.storage.RemoteEntry
import app.kuthuri.storage.StorageContainer
import app.kuthuri.storage.StorageException
import app.kuthuri.storage.StorageProvider
import app.kuthuri.storage.Tombstone
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Path
import okio.Path.Companion.toPath
import org.drinkless.tdlib.TdApi

/**
 * Stores objects as documents in a private channel owned by the signed-in user. Each message's text is its
 * [Manifest]. See docs/telegram/storage-format.md.
 */
class TelegramStorageProvider(private val session: TelegramSession) : StorageProvider {
    override val id = "telegram"

    /** Telegram's limit for accounts without Premium: 4000 parts of 512 KiB. */
    override val maxObjectBytes = 4000L * 512 * 1024

    override suspend fun connect(knownContainer: suspend (String) -> String?): StorageContainer {
        val td = session.connection()
        val accountKey = td.send(TdApi.GetMe()).id.toString()
        val known = knownContainer(accountKey)?.toLongOrNull()
        val chatId = known?.takeIf { isOwnChannel(td, it) } ?: findChannel(td) ?: createChannel(td)
        return StorageContainer(accountKey, chatId.toString())
    }

    private suspend fun isOwnChannel(td: TdConnection, chatId: Long): Boolean {
        val supergroupId = try {
            ownedChannelId(td, td.send(TdApi.GetChat(chatId)))
        } catch (_: StorageException.NotFound) {
            null
        } catch (_: StorageException.Rejected) {
            null // TDLib reports an unknown chat as a bad request.
        } ?: return false
        if (!isPrivate(td, supergroupId)) throw StorageException.Rejected(NOT_PRIVATE)
        return true
    }

    /** Whether only the user can read the channel. Anyone else in it could also have been given the right to post. */
    private suspend fun isPrivate(td: TdConnection, supergroupId: Long): Boolean =
        td.send(TdApi.GetSupergroup(supergroupId)).usernames?.activeUsernames.isNullOrEmpty() &&
            td.send(TdApi.GetSupergroupFullInfo(supergroupId)).memberCount <= 1

    /** Returns the supergroup id if the signed-in user owns [chat] and it is a channel. */
    private suspend fun ownedChannelId(td: TdConnection, chat: TdApi.Chat): Long? {
        val type = chat.type as? TdApi.ChatTypeSupergroup ?: return null
        if (!type.isChannel) return null
        val status = td.send(TdApi.GetSupergroup(type.supergroupId)).status
        return type.supergroupId.takeIf { status is TdApi.ChatMemberStatusCreator }
    }

    /**
     * Finds a channel made by another installation. It is recognised by the marker in its description, so renaming
     * it is harmless. If there are several, every device picks the same one: the oldest that nobody else can read.
     * Telegram lets people hand over a channel of their own making, and that must not become the user's storage.
     */
    private suspend fun findChannel(td: TdConnection): Long? {
        val matches = mutableListOf<Pair<Long, Long>>()
        var shared = false
        for (list in listOf(TdApi.ChatListMain(), TdApi.ChatListArchive())) {
            loadAllChats(td, list)
            for (chatId in td.send(TdApi.GetChats(list, Int.MAX_VALUE)).chatIds) {
                val supergroupId = ownedChannelId(td, td.send(TdApi.GetChat(chatId))) ?: continue
                val info = td.send(TdApi.GetSupergroupFullInfo(supergroupId))
                if (CHANNEL_MARKER !in info.description) continue
                if (isPrivate(td, supergroupId)) matches += supergroupId to chatId else shared = true
            }
        }
        if (matches.isEmpty() && shared) throw StorageException.Rejected(NOT_PRIVATE)
        return matches.minByOrNull { it.first }?.second
    }

    private suspend fun loadAllChats(td: TdConnection, list: TdApi.ChatList) {
        try {
            while (true) td.send(TdApi.LoadChats(list, 100))
        } catch (_: StorageException.NotFound) {
            // How TDLib says that every chat has been loaded.
        }
    }

    private suspend fun createChannel(td: TdConnection): Long = td.send(
        TdApi.CreateNewSupergroupChat().apply {
            title = "Kuthuri Storage"
            isChannel = true
            description = "Files stored by the Kuthuri app. Deleting messages here deletes your files. $CHANNEL_MARKER"
        },
    ).id

    override suspend fun upload(
        containerRef: String,
        file: Path,
        manifest: Manifest,
        preview: Path?,
        onProgress: suspend (Long) -> Unit,
    ): RemoteRef {
        val content = TdApi.InputMessageDocument(
            TdApi.InputFileLocal(file.toString()),
            // Zero means that the size is not known, which Telegram accepts.
            preview?.let { TdApi.InputThumbnail(TdApi.InputFileLocal(it.toString()), 0, 0) },
            // Otherwise Telegram may turn media into a video or animation message.
            true,
            TdApi.FormattedText(ManifestCodec.encode(manifest), emptyArray()),
        )
        return store(containerRef, manifest, content, onProgress)
    }

    override suspend fun publish(containerRef: String, manifest: Manifest): RemoteRef {
        val content = TdApi.InputMessageText(
            TdApi.FormattedText(ManifestCodec.encode(manifest), emptyArray()),
            TdApi.LinkPreviewOptions().apply { isDisabled = true },
            false,
        )
        return store(containerRef, manifest, content) {}
    }

    private suspend fun store(
        containerRef: String,
        manifest: Manifest,
        content: TdApi.InputMessageContent,
        onProgress: suspend (Long) -> Unit,
    ): RemoteRef {
        val td = session.connection()
        val chatId = containerRef.toLong()
        val sent = td.withUpdates { updates ->
            // Not cancellable: if the reply were lost, the pending message could no longer be withdrawn.
            val pending = withContext(NonCancellable) {
                td.send(TdApi.SendMessage().apply {
                    this.chatId = chatId
                    options = TdApi.MessageSendOptions().apply { disableNotification = true }
                    inputMessageContent = content
                })
            }
            try {
                awaitSent(updates, pending, onProgress)
            } catch (e: CancellationException) {
                withContext(NonCancellable) { deleteQuietly(td, chatId, pending.id) }
                throw e
            }
        }
        val stored = sent.toEntry()
        if (stored?.manifest != manifest) {
            deleteQuietly(td, chatId, sent.id)
            throw StorageException.Rejected("Telegram altered the stored object, so it was discarded")
        }
        return stored.ref
    }

    private suspend fun awaitSent(
        updates: ReceiveChannel<TdApi.Object>,
        pending: TdApi.Message,
        onProgress: suspend (Long) -> Unit,
    ): TdApi.Message {
        val fileId = (pending.content as? TdApi.MessageDocument)?.document?.document?.id
        for (update in updates) {
            when (update) {
                is TdApi.UpdateFile -> if (update.file.id == fileId) onProgress(update.file.remote.uploadedSize)
                is TdApi.UpdateMessageSendSucceeded ->
                    if (update.oldMessageId == pending.id && update.message.chatId == pending.chatId) {
                        return update.message
                    }
                is TdApi.UpdateMessageSendFailed ->
                    if (update.oldMessageId == pending.id && update.message.chatId == pending.chatId) {
                        throw update.error.toStorageException()
                    }
                else -> Unit
            }
        }
        throw StorageException.Unauthorized()
    }

    private suspend fun deleteQuietly(td: TdConnection, chatId: Long, messageId: Long) {
        try {
            td.send(TdApi.DeleteMessages(chatId, longArrayOf(messageId), true))
        } catch (_: StorageException) {
            // At worst an extra object remains, which the next full scan will index.
        }
    }

    override suspend fun download(ref: RemoteRef, onProgress: suspend (Long) -> Unit): Path {
        val td = session.connection()
        // Fetched anew each time because Telegram's file references expire.
        val fileId = document(td, ref).document.id
        return td.withUpdates { updates ->
            coroutineScope {
                val progress = launch {
                    for (update in updates) {
                        if (update is TdApi.UpdateFile && update.file.id == fileId) {
                            onProgress(update.file.local.downloadedSize)
                        }
                    }
                }
                val download = async { td.send(TdApi.DownloadFile(fileId, 16, 0, 0, true)) }
                val file = try {
                    download.await()
                } catch (e: CancellationException) {
                    withContext(NonCancellable) {
                        try {
                            td.send(TdApi.CancelDownloadFile(fileId, false))
                        } catch (_: StorageException) {
                            // Already finished or closed.
                        }
                    }
                    throw e
                }
                progress.cancel()
                if (!file.local.isDownloadingCompleted) throw StorageException.Transient("Download was interrupted")
                file.local.path.toPath()
            }
        }
    }

    override suspend fun releaseDownload(ref: RemoteRef) {
        val td = session.connection()
        try {
            td.send(TdApi.DeleteFile(document(td, ref).document.id))
        } catch (_: StorageException.NotFound) {
            // Nothing cached for a message that no longer exists.
        }
    }

    override suspend fun preview(ref: RemoteRef): Path? {
        val td = session.connection()
        val file = document(td, ref).thumbnail?.file ?: return null
        val local = td.send(TdApi.DownloadFile(file.id, 1, 0, 0, true)).local
        return local.takeIf { it.isDownloadingCompleted }?.path?.toPath()
    }

    private suspend fun document(td: TdConnection, ref: RemoteRef): TdApi.Document {
        val (chatId, messageId) = parse(ref)
        val content = td.send(TdApi.GetMessage(chatId, messageId)).content
        return (content as? TdApi.MessageDocument)?.document
            ?: throw StorageException.NotFound("The stored message no longer holds a file")
    }

    override suspend fun exists(ref: RemoteRef): Boolean = try {
        document(session.connection(), ref)
        true
    } catch (_: StorageException.NotFound) {
        false
    }

    override suspend fun delete(ref: RemoteRef) {
        val (chatId, messageId) = parse(ref)
        session.connection().send(TdApi.DeleteMessages(chatId, longArrayOf(messageId), true))
    }

    override fun changes(containerRef: String): Flow<Unit> = flow {
        val chatId = containerRef.toLong()
        session.connection().withUpdates { updates ->
            for (update in updates) {
                // Messages this device is still sending have a sending state.
                if (update is TdApi.UpdateNewMessage && update.message.chatId == chatId && update.message.sendingState == null) {
                    emit(Unit)
                }
            }
        }
    }

    override fun enumerate(containerRef: String, after: RemoteRef?): Flow<RemoteEntry> = flow {
        val td = session.connection()
        // Message ids increase within a channel. A cursor from another channel means nothing here.
        val last = after?.let(::parse)?.takeIf { it.first == containerRef.toLong() }?.second ?: 0
        var from = 0L
        while (true) {
            // TDLib may return fewer messages than asked for; only an empty page marks the end.
            val page = history(td, containerRef.toLong(), from)
            if (page.isEmpty()) break
            for (message in page.filterNotNull()) {
                if (message.id <= last) return@flow
                message.toEntry()?.let { emit(it) }
            }
            from = page.last { it != null }!!.id
        }
    }

    /** Waits out short interruptions, because the caller would have to read everything from the start again. */
    private suspend fun history(td: TdConnection, chatId: Long, from: Long): Array<TdApi.Message?> {
        repeat(PAGE_RETRIES) { attempt ->
            try {
                return td.send(TdApi.GetChatHistory(chatId, from, 0, 100, false)).messages
            } catch (e: StorageException.RateLimited) {
                if (e.retryAfter > MAX_PAGE_WAIT) throw e
                delay(e.retryAfter)
            } catch (_: StorageException.Transient) {
                delay(2.seconds * (attempt + 1))
            }
        }
        return td.send(TdApi.GetChatHistory(chatId, from, 0, 100, false)).messages
    }

    private fun TdApi.Message.toEntry(): RemoteEntry? {
        if (sendingState != null) return null
        val body = content
        val manifest = when (body) {
            is TdApi.MessageDocument -> ManifestCodec.decode(body.caption.text)
                ?.takeIf { it.describes(body.document.document.size) }
            is TdApi.MessageText -> ManifestCodec.decode(body.text.text)
                ?.takeIf { it.isComplete() }
            else -> null
        } ?: return null
        return RemoteEntry(RemoteRef("$chatId/$id"), manifest, Instant.fromEpochSeconds(date.toLong()))
    }

    private fun Manifest.describes(size: Long) = when (this) {
        is ObjectManifest -> kind == ManifestKind.OBJECT && version.sizeBytes == size
        is JournalRecord -> (body as? JournalRecord.Body.Attached)?.sizeBytes == size
        is Tombstone -> false
    }

    /** True for a record that needs no content of its own. */
    private fun Manifest.isComplete() = when (this) {
        is ObjectManifest -> kind == ManifestKind.REFERENCE
        is JournalRecord -> body is JournalRecord.Body.Inline
        is Tombstone -> true
    }

    private fun parse(ref: RemoteRef): Pair<Long, Long> {
        val parts = ref.value.split('/').mapNotNull { it.toLongOrNull() }
        if (parts.size != 2) throw StorageException.Rejected("Not a Telegram reference")
        return parts[0] to parts[1]
    }

    internal companion object {
        const val CHANNEL_MARKER = "kuthuri-storage-v1"
        const val NOT_PRIVATE = "Your storage channel in Telegram is not private: it has a public link or other " +
            "members. In the Telegram app, open the channel, remove them, and then try again."
        const val PAGE_RETRIES = 4
        val MAX_PAGE_WAIT = 1.minutes
    }
}
