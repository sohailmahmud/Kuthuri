package app.kuthuri.android

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.kuthuri.domain.Account
import app.kuthuri.domain.FileCategory
import app.kuthuri.security.DecryptionException
import app.kuthuri.storage.StorageException
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.vault.VaultContents
import app.kuthuri.vault.VaultExistsException
import app.kuthuri.vault.VaultItem
import app.kuthuri.vault.VaultManager
import app.kuthuri.vault.VaultStatus
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import okio.buffer

@OptIn(ExperimentalCoroutinesApi::class)
class VaultViewModel(
    private val app: Application,
    private val coordinator: StorageCoordinator,
    private val vault: VaultManager,
    private val biometrics: BiometricUnlock,
    private val documents: DocumentReader,
) : ViewModel() {
    private val account: Account? get() = coordinator.status.value.account
    private val messageQueue = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageQueue.receiveAsFlow()

    val status: StateFlow<VaultStatus?> = forAccount(vault::status)
    val contents: StateFlow<VaultContents?> = forAccount(vault::contents)

    private fun <T> forAccount(source: (Account) -> Flow<T>): StateFlow<T?> = coordinator.status
        .flatMapLatest { it.account?.let(source) ?: emptyFlow() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** While a password is being checked, or a file fetched. */
    val isBusy: StateFlow<Boolean> field = MutableStateFlow(false)

    /** Shown once, until the user confirms having kept it. */
    val newRecoveryKey: StateFlow<String?> field = MutableStateFlow(null)

    /** After opening the vault with the recovery key, because the password was presumably forgotten. */
    val needsNewPassword: StateFlow<Boolean> field = MutableStateFlow(false)

    fun create(password: String) = act { newRecoveryKey.value = vault.create(it, password) }

    fun recoveryKeyKept() {
        newRecoveryKey.value = null
    }

    fun unlock(password: String) = act { if (!vault.unlock(it, password)) say(R.string.wrong_password) }

    fun recover(key: String) = act {
        if (vault.recover(it, key)) needsNewPassword.value = true else say(R.string.wrong_recovery_key)
    }

    fun changePassword(password: String) = act {
        vault.changePassword(it, password)
        needsNewPassword.value = false
        say(R.string.password_changed)
    }

    fun replaceRecoveryKey() = act { newRecoveryKey.value = vault.replaceRecoveryKey(it) }

    fun lock() {
        viewModelScope.launch { vault.lock() }
    }

    val canUseBiometrics get() = biometrics.isSupported

    fun usesBiometrics(vaultId: String) = biometrics.isEnabled(vaultId)

    fun setBiometrics(activity: Context, vaultId: String, enabled: Boolean) {
        if (!enabled) return biometrics.disable()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        act { if (biometrics.enable(activity, vaultId, vault.exportKey())) say(R.string.biometrics_on) }
    }

    fun unlockWithBiometrics(activity: Context, vaultId: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        act {
            val key = biometrics.unlock(activity, vaultId)
            if (key != null) vault.unlockWithKey(vaultId, key)
            else if (!biometrics.isEnabled(vaultId)) say(R.string.biometrics_reset)
        }
    }

    fun add(uris: List<Uri>) = act { account ->
        for (uri in uris) {
            val document = documents.describe(uri)
            val preview = if (FileCategory.of(document.mimeType) == FileCategory.IMAGE) {
                withContext(Dispatchers.IO) {
                    decodeImage(PREVIEW_SIZE) { document.open().buffer().inputStream() }?.toPreviewJpeg(PREVIEW_SIZE)
                }
            } else {
                null
            }
            vault.add(account, document.name, document.mimeType, document.modifiedAt?.toEpochMilliseconds(), preview, document.open)
            TransferWorker.enqueue(app)
        }
        say(R.string.vault_added)
    }

    suspend fun preview(item: VaultItem): Bitmap? =
        vault.preview(item)?.let { withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(it, 0, it.size) } }

    /** Null, after saying why, if it cannot be shown. */
    suspend fun image(item: VaultItem): Bitmap? {
        val account = account ?: return null
        return guarded {
            val file = vault.fetch(account, item) { TransferWorker.enqueue(app) }
            val image = withContext(Dispatchers.IO) { decodeImage(VIEW_SIZE) { vault.decrypt(file, item).buffer().inputStream() } }
            if (image != null && vault.preview(item) == null) vault.savePreview(item, image.toPreviewJpeg(PREVIEW_SIZE))
            image
        }
    }

    /** Calls [show] with a link that lets one app read a temporary copy. */
    fun openElsewhere(item: VaultItem, show: (Uri) -> Unit) = act { account ->
        val file = vault.fetch(account, item) { TransferWorker.enqueue(app) }
        val copy = vault.decryptTemporarily(file, item)
        show(FileProvider.getUriForFile(app, "${app.packageName}.files", copy.toFile(), item.info.name))
    }

    fun save(item: VaultItem, target: Uri) = act { account ->
        val file = vault.fetch(account, item) { TransferWorker.enqueue(app) }
        withContext(Dispatchers.IO) {
            val out = app.contentResolver.openOutputStream(target, "wt") ?: throw IOException()
            out.use { vault.decrypt(file, item).buffer().use { source -> source.inputStream().copyTo(it) } }
        }
        say(R.string.saved)
    }

    fun delete(item: VaultItem) = act {
        vault.delete(it, listOf(item))
        TransferWorker.enqueue(app)
    }

    fun report(message: Int) {
        messageQueue.trySend(app.getString(message))
    }

    private suspend fun say(message: Int) = messageQueue.send(app.getString(message))

    private fun act(block: suspend CoroutineScope.(Account) -> Unit) {
        val account = account ?: return
        viewModelScope.launch { guarded { block(account) } }
    }

    private suspend fun <T> guarded(block: suspend () -> T): T? {
        isBusy.value = true
        try {
            return block()
        } catch (_: VaultExistsException) {
            say(R.string.vault_exists)
        } catch (_: DecryptionException) {
            say(R.string.vault_damaged)
        } catch (e: StorageException) {
            messageQueue.send(e.message.orEmpty())
        } catch (_: IOException) {
            say(R.string.unreadable_file)
        } catch (_: SecurityException) {
            say(R.string.unreadable_file)
        } catch (_: IllegalStateException) {
            say(R.string.vault_locked_meanwhile)
        } finally {
            isBusy.value = false
        }
        return null
    }

    private companion object {
        const val PREVIEW_SIZE = 320
        const val VIEW_SIZE = 1_600
    }
}
