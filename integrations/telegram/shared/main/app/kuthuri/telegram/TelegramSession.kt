package app.kuthuri.telegram

import app.kuthuri.domain.AuthException
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.AuthState
import app.kuthuri.storage.StorageException
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path
import org.drinkless.tdlib.TdApi

class TelegramConfig(
    val apiId: Int,
    val apiHash: String,
    /** App-private directory owned entirely by TDLib. */
    val directory: Path,
    val deviceModel: String,
    val systemVersion: String,
    val appVersion: String,
    val languageCode: String,
    /** Key that encrypts TDLib's local database, including the session. */
    val databaseKey: suspend () -> ByteArray,
)

/**
 * Owns the TDLib client. A client is finished once its session ends for any reason, so a new one is created each time,
 * which returns the app to the sign-in step.
 */
class TelegramSession internal constructor(
    private val config: TelegramConfig,
    private val factory: TdClientFactory,
) : AuthGateway {
    private val mutableState = MutableStateFlow<AuthState>(AuthState.Initializing)
    override val state: StateFlow<AuthState> = mutableState

    @Volatile
    private var current: TdConnection? = null
    private var phoneNumber = ""
    private var signOutRequested = false
    private var sessionWasRevoked = false
    private var databaseUnreadable = false

    /** Call once per process: TDLib allows only one client per directory. */
    fun start(scope: CoroutineScope) {
        scope.launch {
            while (true) runClient()
        }
    }

    internal fun connection(): TdConnection =
        current?.takeIf { mutableState.value is AuthState.Ready } ?: throw StorageException.Unauthorized()

    private suspend fun runClient() {
        val states = Channel<TdApi.AuthorizationState>(Channel.UNLIMITED)
        val connection = TdConnection(factory) { states.trySend(it) }
        current = connection
        try {
            for (state in states) {
                handle(connection, state)
                if (state is TdApi.AuthorizationStateClosed) return
            }
        } finally {
            current = null
            connection.markClosed()
        }
    }

    private suspend fun handle(connection: TdConnection, state: TdApi.AuthorizationState) {
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> configure(connection)
            is TdApi.AuthorizationStateWaitPhoneNumber ->
                mutableState.value = AuthState.WaitPhoneNumber(sessionWasRevoked)
            is TdApi.AuthorizationStateWaitCode -> mutableState.value = AuthState.WaitCode(phoneNumber)
            is TdApi.AuthorizationStateWaitPassword ->
                mutableState.value = AuthState.WaitPassword(state.passwordHint.orEmpty())
            is TdApi.AuthorizationStateWaitEmailAddress -> mutableState.value = AuthState.WaitEmailAddress
            is TdApi.AuthorizationStateWaitEmailCode ->
                mutableState.value = AuthState.WaitEmailCode(state.codeInfo?.emailAddressPattern.orEmpty())
            is TdApi.AuthorizationStateWaitOtherDeviceConfirmation ->
                mutableState.value = AuthState.WaitQrScan(state.link)
            is TdApi.AuthorizationStateWaitRegistration -> mutableState.value =
                AuthState.Failed("This number has no Telegram account. Create one in the Telegram app first.")
            is TdApi.AuthorizationStateWaitPremiumPurchase -> mutableState.value =
                AuthState.Failed("Telegram requires a purchase to sign in with this number. Use the Telegram app first.")
            is TdApi.AuthorizationStateReady -> {
                sessionWasRevoked = false
                signOutRequested = false
                mutableState.value = AuthState.Ready
                // Clears downloads that a crash left in TDLib's cache.
                connection.request(TdApi.SetOption("use_storage_optimizer", TdApi.OptionValueBoolean(true)))
            }
            is TdApi.AuthorizationStateLoggingOut -> {
                sessionWasRevoked = !signOutRequested
                signOutRequested = false
                mutableState.value = AuthState.SigningOut
            }
            is TdApi.AuthorizationStateClosing -> mutableState.value = AuthState.SigningOut
            is TdApi.AuthorizationStateClosed -> {
                mutableState.value = AuthState.Initializing
                if (databaseUnreadable) {
                    databaseUnreadable = false
                    FileSystem.SYSTEM.deleteRecursively(config.directory)
                }
            }
            else -> Unit
        }
    }

    private suspend fun configure(connection: TdConnection) {
        val key = try {
            config.databaseKey()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            mutableState.value = AuthState.Failed("This device's key store does not work: ${e.message}")
            return
        }
        val parameters = TdApi.SetTdlibParameters().apply {
            databaseDirectory = (config.directory / "db").toString()
            filesDirectory = (config.directory / "files").toString()
            databaseEncryptionKey = key
            // Remembers partial transfers across restarts.
            useFileDatabase = true
            useChatInfoDatabase = true
            // With this on, TDLib would resend unfinished messages by itself after a restart, and the transfer
            // engine, which also retries them, would store the file twice.
            useMessageDatabase = false
            useSecretChats = false
            apiId = config.apiId
            apiHash = config.apiHash
            systemLanguageCode = config.languageCode
            deviceModel = config.deviceModel
            systemVersion = config.systemVersion
            applicationVersion = config.appVersion
        }
        try {
            connection.send(parameters)
        } catch (_: StorageException.Unauthorized) {
            // The key no longer opens the database, so the old session cannot be recovered. Start clean and sign in.
            databaseUnreadable = true
            connection.send(TdApi.Close())
        } catch (e: StorageException) {
            mutableState.value = AuthState.Failed("Telegram could not start: ${e.message}")
        }
    }

    override suspend fun submitPhoneNumber(phoneNumber: String) {
        this.phoneNumber = phoneNumber
        step(TdApi.SetAuthenticationPhoneNumber(phoneNumber, null))
    }

    override suspend fun submitCode(code: String) = step(TdApi.CheckAuthenticationCode(code))

    override suspend fun submitPassword(password: String) = step(TdApi.CheckAuthenticationPassword(password))

    override suspend fun submitEmailAddress(address: String) = step(TdApi.SetAuthenticationEmailAddress(address))

    override suspend fun submitEmailCode(code: String) =
        step(TdApi.CheckAuthenticationEmailCode(TdApi.EmailAddressAuthenticationCode(code)))

    override suspend fun requestQrSignIn() = step(TdApi.RequestQrCodeAuthentication(LongArray(0)))

    override suspend fun signOut() {
        signOutRequested = true
        try {
            step(TdApi.LogOut())
        } catch (e: AuthException) {
            signOutRequested = false
            throw e
        }
    }

    private suspend fun step(request: TdApi.Function<TdApi.Ok>) {
        val connection = current ?: throw AuthException("Telegram is restarting. Try again in a moment.")
        try {
            connection.send(request)
        } catch (e: StorageException.RateLimited) {
            throw AuthException("Too many attempts. Try again in ${e.retryAfter}.")
        } catch (e: StorageException) {
            throw AuthException(describe(e.message.orEmpty()))
        }
    }

    private fun describe(code: String): String = when (code) {
        "PHONE_NUMBER_INVALID" -> "That phone number is not valid. Include the country code."
        "PHONE_NUMBER_BANNED" -> "Telegram has banned this phone number."
        "PHONE_CODE_INVALID", "CODE_INVALID", "EMAIL_CODE_INVALID" -> "That code is not correct."
        "PHONE_CODE_EXPIRED" -> "That code has expired. Request a new one."
        "PASSWORD_HASH_INVALID" -> "That password is not correct."
        "API_ID_INVALID", "API_ID_PUBLISHED_FLOOD" -> "This build's Telegram API credentials were rejected."
        else -> code
    }
}
