package app.kuthuri.android

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import app.kuthuri.domain.FileCategory
import app.kuthuri.shared.Notice
import app.kuthuri.shared.VaultDocument
import app.kuthuri.shared.VaultModel
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.vault.VaultItem
import app.kuthuri.vault.VaultManager
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okio.buffer

class VaultViewModel(
    private val app: Application,
    coordinator: StorageCoordinator,
    vault: VaultManager,
    private val biometrics: BiometricUnlock,
    private val documents: DocumentReader,
) : VaultModel(coordinator, vault, { TransferWorker.enqueue(app) }) {
    val canUseBiometrics get() = biometrics.isSupported

    fun usesBiometrics(vaultId: String) = biometrics.isEnabled(vaultId)

    fun setBiometrics(activity: Context, vaultId: String, enabled: Boolean) {
        if (!enabled) return biometrics.disable()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        act { if (biometrics.enable(activity, vaultId, vault.exportKey())) say(Notice.BIOMETRICS_ON) }
    }

    fun unlockWithBiometrics(activity: Context, vaultId: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        act {
            val key = biometrics.unlock(activity, vaultId)
            if (key != null) vault.unlockWithKey(vaultId, key)
            else if (!biometrics.isEnabled(vaultId)) say(Notice.BIOMETRICS_RESET)
        }
    }

    fun add(uris: List<Uri>) = add(uris.asFlow().map(::read))

    private suspend fun read(uri: Uri): VaultDocument {
        val document = documents.describe(uri)
        val preview = if (FileCategory.of(document.mimeType) == FileCategory.IMAGE) {
            withContext(Dispatchers.IO) {
                decodeImage(PREVIEW_SIZE) { document.open().buffer().inputStream() }?.toPreviewJpeg(PREVIEW_SIZE)
            }
        } else {
            null
        }
        return VaultDocument(document.name, document.mimeType, document.modifiedAt, preview, document.open)
    }

    suspend fun preview(item: VaultItem): Bitmap? =
        vault.preview(item)?.let { withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(it, 0, it.size) } }

    /** Null, after saying why, if it cannot be shown. */
    suspend fun image(item: VaultItem): Bitmap? = open(item) { open ->
        decodeImage(VIEW_SIZE) { open().buffer().inputStream() }?.also {
            if (vault.preview(item) == null) vault.savePreview(item, it.toPreviewJpeg(PREVIEW_SIZE))
        }
    }

    /** Calls [show] with a link that lets one app read a temporary copy. */
    fun openInOtherApp(item: VaultItem, show: (Uri) -> Unit) = openElsewhere(item) { copy ->
        show(FileProvider.getUriForFile(app, "${app.packageName}.files", copy.toFile(), item.info.name))
    }

    fun save(item: VaultItem, target: Uri) = act {
        val saved = open(item) { open ->
            val out = try {
                app.contentResolver.openOutputStream(target, "wt")
            } catch (_: SecurityException) {
                null
            } ?: throw IOException()
            out.use { open().buffer().use { source -> source.inputStream().copyTo(it) } }
        }
        if (saved != null) say(Notice.SAVED)
    }

    private companion object {
        const val PREVIEW_SIZE = 320
        const val VIEW_SIZE = 1_600
    }
}
