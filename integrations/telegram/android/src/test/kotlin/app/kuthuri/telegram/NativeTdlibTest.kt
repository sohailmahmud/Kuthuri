package app.kuthuri.telegram

import app.kuthuri.domain.AuthException
import app.kuthuri.domain.AuthState
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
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
import okio.Path.Companion.toOkioPath
import org.drinkless.tdlib.TdApi
import org.junit.Assume.assumeTrue

/**
 * Runs the session against real TDLib, without an account. Skipped unless Gradle is given
 * `-Pkuthuri.tdlib.hostLibs=<directory with a desktop libtdjni.so>`.
 */
class NativeTdlibTest {
    private val clientsCreated = MutableStateFlow(0)
    private val directory = kotlin.io.path.createTempDirectory("tdlib").toFile()

    /** Starts a session, waits for sign-in to be offered, then closes the client so the directory is released. */
    private suspend fun runSession(key: ByteArray, atSignIn: suspend (TelegramSession) -> Unit = {}) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val closed = CompletableDeferred<Unit>()
        var client: TdClient? = null
        val factory = TdClientFactory { onUpdate ->
            NativeTdClientFactory.create { update ->
                onUpdate(update)
                val state = (update as? TdApi.UpdateAuthorizationState)?.authorizationState
                if (!scope.isActive && state is TdApi.AuthorizationStateClosed) closed.complete(Unit)
            }.also {
                client = it
                clientsCreated.value++
            }
        }
        val session = TelegramSession(
            TelegramConfig(1, "0".repeat(32), directory.toOkioPath(), "test", "1", "1", "en") { key },
            factory,
        )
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
        assumeTrue(System.getProperty("kuthuri.tdlib.host") == "true")
        try {
            runSession(ByteArray(32) { 1 }) { session ->
                assertFailsWith<AuthException> { session.submitCode("12345") }
                // Abandoning sign-in must lead to a new client and back to the first step.
                session.signOut()
                clientsCreated.first { it == 2 }
                assertEquals(AuthState.WaitPhoneNumber(), session.state.first { it is AuthState.WaitPhoneNumber })
            }
            val marker = File(directory, "db/survivor").apply { writeText("") }
            runSession(ByteArray(32) { 1 })
            assertTrue(marker.exists(), "The right key must reopen the existing database")
            runSession(ByteArray(32) { 2 })
            assertFalse(marker.exists(), "A wrong key must start over with an empty database")
        } finally {
            directory.deleteRecursively()
        }
        Unit
    }
}
