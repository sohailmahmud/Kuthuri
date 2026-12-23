@file:OptIn(ExperimentalForeignApi::class)

package app.kuthuri.shared

import app.kuthuri.domain.FileCategory
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.vault.VaultItem
import app.kuthuri.vault.VaultManager
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okio.buffer
import okio.use
import platform.Foundation.NSData
import platform.Foundation.NSURL

/** Adds images, files as URLs, and unlocking with Face ID or Touch ID. */
class AppleVault internal constructor(
    coordinator: StorageCoordinator,
    vault: VaultManager,
    requestTransfers: () -> Unit,
) : VaultModel(coordinator, vault, requestTransfers) {
    private val biometrics = BiometricKey()

    fun addFiles(files: List<NSURL>, areCopies: Boolean) = add(
        picked(files, areCopies).map { file ->
            val preview = if (FileCategory.of(file.mimeType) == FileCategory.IMAGE) {
                withContext(Dispatchers.IO) {
                    smallJpeg(file.open().buffer().use { it.readByteArray() }.toNSData(), PREVIEW_SIZE)?.toByteArray()
                }
            } else {
                null
            }
            VaultDocument(file.name, file.mimeType, file.modifiedAt, preview, file.open)
        },
    )

    /** A small JPEG, or null if there is none yet. */
    @Throws(CancellationException::class)
    suspend fun smallImage(item: VaultItem): NSData? = vault.preview(item)?.toNSData()

    /** A JPEG that fits a screen. Null, after saying why, if it cannot be shown. */
    @Throws(CancellationException::class)
    suspend fun image(item: VaultItem): NSData? = open(item) { open ->
        val content = open().buffer().use { it.readByteArray() }.toNSData()
        smallJpeg(content, VIEW_SIZE)?.also { image ->
            if (vault.preview(item) == null) smallJpeg(image, PREVIEW_SIZE)?.let { vault.savePreview(item, it.toByteArray()) }
        }
    }

    /** Calls [show] with a temporary copy that is not encrypted. It lasts until the vault is locked. */
    fun openCopy(item: VaultItem, show: (NSURL) -> Unit) = openElsewhere(item) { show(it.toUrl()) }

    val canUseBiometrics get() = biometrics.isSupported

    fun usesBiometrics(vaultId: String) = biometrics.isEnabled(vaultId)

    fun setBiometrics(vaultId: String, enabled: Boolean) {
        if (!enabled) return biometrics.disable()
        act {
            val key = vault.exportKey()
            try {
                if (withContext(Dispatchers.IO) { biometrics.store(vaultId, key) }) say(Notice.BIOMETRICS_ON)
            } finally {
                key.fill(0)
            }
        }
    }

    /** [reason] is shown in the system's dialog. */
    fun unlockWithBiometrics(vaultId: String, reason: String) = act {
        // Waits for the user, so never on the main thread.
        val key = withContext(Dispatchers.IO) { biometrics.load(vaultId, reason) }
        if (key != null) vault.unlockWithKey(vaultId, key) else if (!biometrics.isEnabled(vaultId)) say(Notice.BIOMETRICS_RESET)
    }

    private companion object {
        const val PREVIEW_SIZE = 320
        const val VIEW_SIZE = 1_600
    }
}
