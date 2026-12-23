package app.kuthuri.telegram

import app.kuthuri.domain.AuthException
import app.kuthuri.domain.AuthState
import app.kuthuri.domain.ContentHash
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.RemoteRef
import app.kuthuri.domain.VersionId
import app.kuthuri.storage.JournalRecord
import app.kuthuri.storage.ManifestKind
import app.kuthuri.storage.ObjectManifest
import app.kuthuri.storage.StorageException
import app.kuthuri.storage.Tombstone
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path
import org.drinkless.tdlib.TdApi

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TelegramTest {
    private val telegram = FakeTelegram()
    private val directory = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "tdlib-${Uuid.random()}").also(FileSystem.SYSTEM::createDirectories)
    private val session = TelegramSession(
        TelegramConfig(1, "hash", directory, "test", "1", "1", "en") { ByteArray(32) },
        wire(telegram),
    )
    private val provider = TelegramStorageProvider(session)
    private val content = write("photo.jpg", "content")

    private fun write(name: String, text: String): Path =
        (directory / name).also { FileSystem.SYSTEM.write(it) { writeUtf8(text) } }

    @AfterTest
    fun cleanUp() {
        FileSystem.SYSTEM.deleteRecursively(directory)
    }

    private fun manifest(kind: ManifestKind = ManifestKind.OBJECT) = ObjectManifest(
        kind,
        FileVersion(
            VersionId(Uuid.random().toString()), FileId(Uuid.random().toString()), "photo.jpg", "image/jpeg",
            ContentHash("0".repeat(64)), "content".length.toLong(), null, Instant.fromEpochMilliseconds(5),
            DeviceId(Uuid.random().toString()),
        ),
    )

    private suspend fun TestScope.signIn() {
        session.start(backgroundScope)
        session.state.first { it is AuthState.WaitPhoneNumber }
        session.submitPhoneNumber("+1")
        session.state.first { it is AuthState.WaitCode }
        session.submitCode("11111")
        session.state.first { it is AuthState.WaitPassword }
        session.submitPassword("rex")
        session.state.first { it is AuthState.Ready }
    }

    private suspend fun upload(manifest: ObjectManifest = manifest(), preview: Path? = null) =
        provider.upload(telegram.channels.first().chatId.toString(), content, manifest, preview) {}

    private suspend fun connect() = provider.connect { null }

    @Test
    fun reportsMessagesFromOtherDevicesOnly() = runTest {
        signIn()
        val container = connect()
        var changes = 0
        val watching = launch { provider.changes(container.ref).collect { changes++ } }
        runCurrent()
        val message = telegram.message(900, TdApi.MessageChatDeleteMember())
        telegram.push(TdApi.UpdateNewMessage(message))
        telegram.push(TdApi.UpdateNewMessage(telegram.message(901, message.content).apply { chatId = 5 }))
        telegram.push(TdApi.UpdateNewMessage(telegram.message(902, message.content).apply { sendingState = TdApi.MessageSendingStatePending() }))
        runCurrent()
        assertEquals(1, changes)
        watching.cancel()
    }

    @Test
    fun signsInAndExplainsAWrongCode() = runTest {
        session.start(backgroundScope)
        session.state.first { it is AuthState.WaitPhoneNumber }
        session.submitPhoneNumber("+1")
        assertEquals(AuthState.WaitCode("+1"), session.state.first { it is AuthState.WaitCode })
        val error = assertFailsWith<AuthException> { session.submitCode("9") }
        assertEquals("That code is not correct.", error.message)
        session.submitCode("11111")
        assertEquals(AuthState.WaitPassword("pet"), session.state.first { it is AuthState.WaitPassword })
        session.submitPassword("rex")
        session.state.first { it is AuthState.Ready }
    }

    @Test
    fun aRevokedSessionReturnsToSignInAndCanSignInAgain() = runTest {
        signIn()
        connect()
        telegram.endSession()
        assertEquals(
            AuthState.WaitPhoneNumber(sessionWasRevoked = true),
            session.state.first { it is AuthState.WaitPhoneNumber },
        )
        assertEquals(2, telegram.clientsCreated)
        assertFailsWith<StorageException.Unauthorized> { connect() }
        session.submitPhoneNumber("+1")
        session.state.first { it is AuthState.WaitCode }
        session.submitCode("11111")
        session.state.first { it is AuthState.WaitPassword }
        session.submitPassword("rex")
        session.state.first { it is AuthState.Ready }
        connect()
        assertEquals(1, telegram.channels.size)
    }

    @Test
    fun signingOutIsNotReportedAsRevocation() = runTest {
        signIn()
        session.signOut()
        assertEquals(
            AuthState.WaitPhoneNumber(sessionWasRevoked = false),
            session.state.first { it is AuthState.WaitPhoneNumber },
        )
    }

    @Test
    fun anUnreadableDatabaseIsReplaced() = runTest {
        telegram.databaseKeyRejected = true
        FileSystem.SYSTEM.createDirectories(directory / "db")
        session.start(backgroundScope)
        session.state.first { it is AuthState.WaitPhoneNumber }
        assertFalse(FileSystem.SYSTEM.exists(directory / "db"))
        assertEquals(2, telegram.clientsCreated)
    }

    @Test
    fun reusesOnlyTheOldestOwnedChannelWithTheMarker() = runTest {
        val marker = TelegramStorageProvider.CHANNEL_MARKER
        telegram.channels += FakeTelegram.Channel(5, "news", owned = true)
        telegram.channels += FakeTelegram.Channel(6, marker, owned = false)
        telegram.channels += FakeTelegram.Channel(9, marker, owned = true)
        telegram.channels += FakeTelegram.Channel(7, "renamed $marker", owned = true)
        signIn()
        assertEquals("-1000000000007", connect().ref)
        // A remembered channel wins, unless it no longer exists.
        assertEquals("-1000000000009", provider.connect { "-1000000000009" }.ref)
        assertEquals("-1000000000007", provider.connect { "-1000000000404" }.ref)
        assertEquals(4, telegram.channels.size)
    }

    @Test
    fun neverStoresWhereOthersCanRead() = runTest {
        val marker = TelegramStorageProvider.CHANNEL_MARKER
        // Handed over by a stranger, who is still in it. It is the oldest, but must not be chosen.
        telegram.channels += FakeTelegram.Channel(3, marker, owned = true, members = 2)
        telegram.channels += FakeTelegram.Channel(9, marker, owned = true)
        signIn()
        assertEquals("-1000000000009", connect().ref)

        telegram.channels.removeAll { it.id == 9L }
        assertTrue("not private" in assertFailsWith<StorageException.Rejected> { connect() }.message!!)
        telegram.channels[0] = FakeTelegram.Channel(3, marker, owned = true, publicName = "myfiles")
        assertFailsWith<StorageException.Rejected> { connect() }
        assertFailsWith<StorageException.Rejected> { provider.connect { "-1000000000003" } }
        // It must not be replaced by a new one either, which would look like losing every file.
        assertEquals(1, telegram.channels.size)
    }

    @Test
    fun readingALongHistorySurvivesInterruptions() = runTest {
        signIn()
        val container = connect()
        repeat(9) { provider.publish(container.ref, manifest(ManifestKind.REFERENCE)) }
        var requests = 0
        telegram.intercept = {
            when {
                it !is TdApi.GetChatHistory -> null
                ++requests % 3 == 2 -> TdApi.Error(429, "Too Many Requests: retry after 20")
                requests % 3 == 0 -> TdApi.Error(500, "Internal")
                else -> null
            }
        }
        assertEquals(9, provider.enumerate(container.ref).toList().size)
        telegram.intercept = { if (it is TdApi.GetChatHistory) TdApi.Error(429, "Too Many Requests: retry after 900") else null }
        assertFailsWith<StorageException.RateLimited> { provider.enumerate(container.ref).toList() }
        telegram.intercept = { if (it is TdApi.GetChatHistory) TdApi.Error(500, "Internal") else null }
        assertFailsWith<StorageException.Transient> { provider.enumerate(container.ref).toList() }
    }

    @Test
    fun aBrokenKeyStoreIsReportedInsteadOfCrashing() = runTest {
        val broken = TelegramSession(
            TelegramConfig(1, "hash", directory, "test", "1", "1", "en") { error("no key") }, wire(telegram),
        )
        broken.start(backgroundScope)
        assertTrue("no key" in (broken.state.first { it is AuthState.Failed } as AuthState.Failed).message)
    }

    @Test
    fun storesEnumeratesAndDownloads() = runTest {
        signIn()
        val container = connect()
        val first = manifest()
        val ref = upload(first)
        val reference = manifest(ManifestKind.REFERENCE)
        provider.publish(container.ref, reference)
        val foreign = TdApi.FormattedText("hi", emptyArray())
        telegram.messages += telegram.message(900, TdApi.MessageText(foreign, null, null))
        val third = manifest()
        upload(third, preview = write("small.jpg", "small"))
        val tombstone = Tombstone(first.version.fileId, setOf(first.version.id), Instant.fromEpochMilliseconds(9), first.version.deviceId)
        provider.publish(container.ref, tombstone)

        val device = first.version.deviceId
        val inline = JournalRecord(device, 1, JournalRecord.Body.Inline("small".encodeUtf8()))
        val inlineRef = provider.publish(container.ref, inline)
        val attached = JournalRecord(device, 2, JournalRecord.Body.Attached(ContentHash("0".repeat(64)), "content".length.toLong()))
        provider.upload(container.ref, content, attached, null) {}

        // Only what came after a given message, or everything if the message was in another channel.
        assertEquals(listOf(attached), provider.enumerate(container.ref, after = inlineRef).toList().map { it.manifest })
        assertEquals(6, provider.enumerate(container.ref, after = RemoteRef("7/${Long.MAX_VALUE}")).toList().size)

        // The fake serves two messages per page, so this also covers paging.
        val entries = provider.enumerate(container.ref).toList()
        assertEquals(setOf(attached, inline, tombstone, third, reference, first), entries.map { it.manifest }.toSet())
        assertEquals(content.toString(), provider.download(ref) {}.toString())
        assertNull(provider.preview(ref))
        val withPreview = entries.first { it.manifest == third }.ref
        assertEquals((directory / "small.jpg").toString(), provider.preview(withPreview).toString())
        assertTrue(provider.exists(ref))
        provider.delete(ref)
        assertFalse(provider.exists(ref))
        assertFailsWith<StorageException.NotFound> { provider.download(ref) {} }
    }

    @Test
    fun mapsSendFailures() = runTest {
        signIn()
        connect()
        fun failWith(code: Int, text: String) {
            telegram.onSend = { TdApi.UpdateMessageSendFailed(it, it.id, TdApi.Error(code, text)) }
        }
        failWith(429, "Too Many Requests: retry after 17")
        assertEquals(17.seconds, assertFailsWith<StorageException.RateLimited> { upload() }.retryAfter)
        failWith(420, "FLOOD_WAIT_8")
        assertEquals(8.seconds, assertFailsWith<StorageException.RateLimited> { upload() }.retryAfter)
        failWith(500, "Internal")
        assertFailsWith<StorageException.Transient> { upload() }
        failWith(400, "FILE_PARTS_INVALID")
        assertFailsWith<StorageException.Rejected> { upload() }
    }

    @Test
    fun discardsAnObjectWhoseMetadataWasAltered() = runTest {
        signIn()
        connect()
        val deliver = telegram.onSend
        telegram.onSend = {
            (it.content as TdApi.MessageDocument).caption.text = "trimmed"
            deliver(it)
        }
        assertFailsWith<StorageException.Rejected> { upload() }
        assertTrue(telegram.messages.isEmpty())
    }

    @Test
    fun revocationDuringAnUploadFailsItInsteadOfHanging() = runTest {
        signIn()
        connect()
        telegram.onSend = { null }
        val result = async { runCatching { upload() } }
        runCurrent()
        telegram.endSession()
        assertIs<StorageException.Unauthorized>(result.await().exceptionOrNull())
    }

    @Test
    fun cancellingAnUploadWithdrawsThePendingMessage() = runTest {
        signIn()
        connect()
        telegram.onSend = { null }
        val upload = launch { upload() }
        runCurrent()
        upload.cancel()
        upload.join()
        assertIs<TdApi.DeleteMessages>(telegram.requests.last())
    }
}
