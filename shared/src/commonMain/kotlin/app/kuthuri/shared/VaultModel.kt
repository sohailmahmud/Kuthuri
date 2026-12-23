package app.kuthuri.shared

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.kuthuri.domain.Account
import app.kuthuri.domain.FileCategory
import app.kuthuri.security.DecryptionException
import app.kuthuri.storage.StorageException
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.account
import app.kuthuri.vault.VaultContents
import app.kuthuri.vault.VaultExistsException
import app.kuthuri.vault.VaultItem
import app.kuthuri.vault.VaultManager
import app.kuthuri.vault.VaultStatus
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.IOException
import okio.Path
import okio.Source

/** A file to encrypt. [preview] is a small JPEG, if there can be one. */
class VaultDocument(
    val name: String,
    val mimeType: String,
    val modifiedAt: Instant?,
    val preview: ByteArray?,
    val open: () -> Source,
)

/** What the vault screens show and do. Reading and showing images, and biometric unlocking, are up to each app. */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class VaultModel(
    private val coordinator: StorageCoordinator,
    protected val vault: VaultManager,
    private val requestTransfers: () -> Unit,
) : ViewModel() {
    private val account: Account? get() = coordinator.status.value.account
    private val messageQueue = Channel<Message>(Channel.BUFFERED)
    val messages: Flow<Message> = messageQueue.receiveAsFlow()

    val status: StateFlow<VaultStatus?> = forAccount(vault::status)
    val contents: StateFlow<VaultContents?> = forAccount(vault::contents)

    private fun <T> forAccount(source: (Account) -> Flow<T>): StateFlow<T?> = coordinator.status
        .flatMapLatest { it.account?.let(source) ?: emptyFlow() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** While a password is being checked, or a file fetched. */
    val isBusy: StateFlow<Boolean> field = MutableStateFlow(false)

    /** Shown once, until the user confirms having kept it. */
    val recoveryKey: StateFlow<String?> field = MutableStateFlow(null)

    /** After opening the vault with the recovery key, because the password was presumably forgotten. */
    val needsNewPassword: StateFlow<Boolean> field = MutableStateFlow(false)

    fun create(password: String) = act { recoveryKey.value = vault.create(it, password) }

    fun recoveryKeyKept() {
        recoveryKey.value = null
    }

    fun unlock(password: String) = act { if (!vault.unlock(it, password)) say(Notice.WRONG_PASSWORD) }

    fun recover(key: String) = act {
        if (vault.recover(it, key)) needsNewPassword.value = true else say(Notice.WRONG_RECOVERY_KEY)
    }

    fun changePassword(password: String) = act {
        vault.changePassword(it, password)
        needsNewPassword.value = false
        say(Notice.PASSWORD_CHANGED)
    }

    fun replaceRecoveryKey() = act { recoveryKey.value = vault.replaceRecoveryKey(it) }

    fun lock() {
        viewModelScope.launch { vault.lock() }
    }

    /** Collects the next document only once the one before it has been read. */
    fun add(documents: Flow<VaultDocument>) = act { account ->
        documents.collect {
            vault.add(account, it.name, it.mimeType, it.modifiedAt?.toEpochMilliseconds(), it.preview, it.open)
            requestTransfers()
        }
        say(Notice.VAULT_ADDED)
    }

    /** Fetches a file if necessary, for [use] to read. Null, after saying why, if that fails. */
    protected suspend fun <T : Any> open(item: VaultItem, use: suspend (open: () -> Source) -> T?): T? {
        val account = account ?: return null
        return guarded {
            val file = vault.fetch(account, item, requestTransfers)
            withContext(Dispatchers.IO) { use { vault.decrypt(file, item) } }
        }
    }

    /** Calls [show] with a temporary copy that is not encrypted. It lasts until the vault is locked. */
    fun openElsewhere(item: VaultItem, show: (Path) -> Unit) = act { account ->
        show(vault.decryptTemporarily(vault.fetch(account, item, requestTransfers), item))
    }

    fun delete(item: VaultItem) = act {
        vault.delete(it, listOf(item))
        requestTransfers()
    }

    fun report(notice: Notice) {
        messageQueue.trySend(Message.Simple(notice))
    }

    protected suspend fun say(notice: Notice) = messageQueue.send(Message.Simple(notice))

    protected fun act(block: suspend CoroutineScope.(Account) -> Unit) {
        val account = account ?: return
        viewModelScope.launch { guarded { block(account) } }
    }

    private suspend fun <T> guarded(block: suspend () -> T): T? {
        isBusy.value = true
        try {
            return block()
        } catch (_: VaultExistsException) {
            say(Notice.VAULT_EXISTS)
        } catch (_: DecryptionException) {
            say(Notice.VAULT_DAMAGED)
        } catch (e: StorageException) {
            messageQueue.send(Message.Text(e.message.orEmpty()))
        } catch (_: IOException) {
            say(Notice.UNREADABLE_FILE)
        } catch (_: IllegalStateException) {
            say(Notice.VAULT_LOCKED_MEANWHILE)
        } finally {
            isBusy.value = false
        }
        return null
    }
}
