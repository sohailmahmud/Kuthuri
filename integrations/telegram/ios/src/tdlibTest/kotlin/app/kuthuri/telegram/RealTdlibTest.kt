@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.kuthuri.telegram

import app.kuthuri.domain.AuthException
import app.kuthuri.domain.AuthState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import kotlinx.cinterop.toKString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import org.drinkless.tdlib.TdApi

private object Library : TdJson {
    override fun createClient() = tdjson.td_create_client_id()
    override fun send(clientId: Int, request: String) = tdjson.td_send(clientId, request)
    override fun receive(timeoutSeconds: Double): String? = tdjson.td_receive(timeoutSeconds)?.toKString()
    override fun execute(request: String): String? = tdjson.td_execute(request)?.toKString()
}

/** Speaks JSON to the real TDLib, without an account. Its Android counterpart is NativeTdlibTest. */
class RealTdlibTest {
    private val clientsCreated = MutableStateFlow(0)
    private val directory = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "tdlib-${Uuid.random()}").also(FileSystem.SYSTEM::createDirectories)
    private val listening = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** One per process: TDLib accepts only one listener. */
    private val clients by lazy { JsonTdClientFactory(Library).also { it.listen(listening) } }

    /** Starts a session, waits for sign-in to be offered, then closes the client so the directory is released. */
    private suspend fun runSession(key: ByteArray, atSignIn: suspend (TelegramSession) -> Unit = {}) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val closed = CompletableDeferred<Unit>()
        var client: TdClient? = null
        val factory = TdClientFactory { onUpdate ->
            clients.create { update ->
                onUpdate(update)
                val state = (update as? TdApi.UpdateAuthorizationState)?.authorizationState
                if (!scope.isActive && state is TdApi.AuthorizationStateClosed) closed.complete(Unit)
            }.also {
                client = it
                clientsCreated.value++
            }
        }
        val session = TelegramSession(TelegramConfig(1, "0".repeat(32), directory, "test", "1", "1", "en") { key }, factory)
        session.start(scope)
        withTimeout(20.seconds) {
            session.state.first { it is AuthState.WaitPhoneNumber }
            atSignIn(session)
            scope.cancel() // Stops the session from opening a replacement client.
            client!!.send(TdApi.Close()) {}
            closed.await()
        }
    }

    @Test
    fun reachesSignInAndRecoversFromALostDatabaseKey() = runBlocking {
        try {
            runSession(ByteArray(32) { 1 }) { session ->
                assertFailsWith<AuthException> { session.submitCode("12345") }
                // Abandoning sign-in must lead to a new client and back to the first step.
                session.signOut()
                clientsCreated.first { it == 2 }
                assertEquals(AuthState.WaitPhoneNumber(), session.state.first { it is AuthState.WaitPhoneNumber })
            }
            val marker = directory / "db" / "survivor"
            FileSystem.SYSTEM.write(marker) { writeUtf8("") }
            runSession(ByteArray(32) { 1 })
            assertTrue(FileSystem.SYSTEM.exists(marker), "The right key must reopen the existing database")
            runSession(ByteArray(32) { 2 })
            assertFalse(FileSystem.SYSTEM.exists(marker), "A wrong key must start over with an empty database")
        } finally {
            listening.cancel()
            FileSystem.SYSTEM.deleteRecursively(directory)
        }
    }

    /** TDLib names what it cannot read: an unknown kind, or a value of the wrong type. It says nothing of unknown fields. */
    @Test
    fun understandsEveryRequest() {
        val refused = mutableListOf<String>()
        for (request in listOf(
            TdApi.SendMessage(5, TdApi.MessageSendOptions(true), TdApi.InputMessageDocument(TdApi.InputFileLocal("/a"), TdApi.InputThumbnail(TdApi.InputFileLocal("/b"), 0, 0), true, TdApi.FormattedText("t", emptyArray()))),
            TdApi.SendMessage(5, TdApi.MessageSendOptions(true), TdApi.InputMessageText(TdApi.FormattedText("t", emptyArray()), TdApi.LinkPreviewOptions(true), false)),
            TdApi.GetChatHistory(5, 0, 0, 100, false), TdApi.DeleteMessages(5, longArrayOf(1), true), TdApi.LoadChats(TdApi.ChatListArchive(), 100),
            TdApi.GetChats(TdApi.ChatListMain(), 9), TdApi.CreateNewSupergroupChat("t", true, "d"), TdApi.DownloadFile(1, 16, 0, 0, true),
            TdApi.SetOption("use_storage_optimizer", TdApi.OptionValueBoolean(true)), TdApi.RequestQrCodeAuthentication(LongArray(0)),
            TdApi.CheckAuthenticationEmailCode(TdApi.EmailAddressAuthenticationCode("1")), TdApi.SetAuthenticationPhoneNumber("+1", null),
            TdApi.SetTdlibParameters(databaseDirectory = "/x", databaseEncryptionKey = ByteArray(32)),
        )) {
            // Not a request TDLib runs without a client, but it has to understand it to say so.
            val answer = Library.execute(JsonTdClientFactory.encode(request)).orEmpty()
            if ("can't be executed synchronously" !in answer) refused += "${JsonTdClientFactory.encode(request)}: $answer"
        }
        assertEquals(emptyList(), refused)
    }
}
