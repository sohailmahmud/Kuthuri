package app.kuthuri.vault

import app.kuthuri.domain.Account
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.FileLibrary
import app.kuthuri.domain.FileQuery
import app.kuthuri.domain.FileScope
import app.kuthuri.domain.FileSort
import app.kuthuri.domain.JobId
import app.kuthuri.domain.Selection
import app.kuthuri.domain.TransferDirection
import app.kuthuri.domain.TransferState
import app.kuthuri.domain.TransferStore
import app.kuthuri.domain.VaultRecord
import app.kuthuri.domain.VaultStore
import app.kuthuri.security.DecryptionException
import app.kuthuri.security.SealedInfo
import app.kuthuri.security.UnlockedVault
import app.kuthuri.security.VaultCrypto
import app.kuthuri.security.VaultKeys
import app.kuthuri.storage.StorageException
import app.kuthuri.transfers.SyncEngine
import app.kuthuri.transfers.TransferEngine
import app.kuthuri.transfers.UploadSource
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Source
import okio.buffer
import okio.use

sealed interface VaultStatus {
    data object NotSetUp : VaultStatus

    data class Locked(val vaultId: String) : VaultStatus

    data class Unlocked(val vaultId: String) : VaultStatus
}

class VaultItem(val entry: FileEntry, val info: SealedInfo) {
    val sizeBytes get() = UnlockedVault.plainSize(entry.version.sizeBytes)
}

/** [unreadable] files are damaged or belong to another vault. */
data class VaultContents(val items: List<VaultItem>, val unreadable: Int)

class VaultExistsException : Exception("There is already a vault")

/**
 * Files that are encrypted before they leave the device. Their content, names and types are hidden from the storage
 * provider, which still sees how many there are, how large, and when they were added.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class VaultManager(
    private val crypto: VaultCrypto,
    private val store: VaultStore,
    private val library: FileLibrary,
    private val transfers: TransferStore,
    private val engine: TransferEngine,
    private val sync: SyncEngine,
    private val fileSystem: FileSystem,
    /** Encrypted previews. */
    private val previewDir: Path,
    /** Decrypted files that another app is showing. Emptied by [lock] and [wipeTemporaryFiles]. */
    val temporaryDir: Path,
    private val io: CoroutineDispatcher,
    /** For password derivation, which takes about a second and 64 MB. */
    private val cpu: CoroutineDispatcher,
) {
    private val unlocked = MutableStateFlow<UnlockedVault?>(null)

    /** If two devices set up a vault at the same moment, all devices settle on the same one. */
    private fun observeRecord(account: Account): Flow<VaultRecord?> = store.observeVaults(account.id).map { it.firstOrNull() }

    fun status(account: Account): Flow<VaultStatus> = combine(observeRecord(account), unlocked) { record, open ->
        when {
            record == null -> VaultStatus.NotSetUp
            open?.id == record.vaultId -> VaultStatus.Unlocked(record.vaultId)
            else -> VaultStatus.Locked(record.vaultId)
        }
    }.distinctUntilChanged()

    /**
     * Sets up a vault and opens it. Needs a connection, to be sure that no other device has one. Returns the
     * recovery key, which is not kept anywhere and cannot be shown again.
     *
     * @throws VaultExistsException if there is a vault already.
     */
    suspend fun create(account: Account, password: String): String {
        sync.sync(account)
        if (observeRecord(account).first() != null) throw VaultExistsException()
        val new = withContext(cpu) { crypto.create(password) }
        store.save(account.id, new.keys.toRecord())
        try {
            sync.sync(account)
        } catch (_: StorageException) {
            // It reaches the other devices with the next sync.
        }
        if (observeRecord(account).first()?.vaultId != new.keys.vaultId) {
            // Another device was a moment faster. Nothing is in this one yet.
            store.save(account.id, VaultRecord(new.keys.vaultId, "", ""))
            new.vault.lock()
            throw VaultExistsException()
        }
        unlocked.value = new.vault
        return new.recoveryKey
    }

    /** Returns false if the password is wrong. */
    suspend fun unlock(account: Account, password: String): Boolean = open(account) { crypto.unlock(it, password) }

    /** Returns false if the recovery key is wrong. */
    suspend fun recover(account: Account, recoveryKey: String): Boolean = open(account) { crypto.recover(it, recoveryKey) }

    private suspend fun open(account: Account, open: (VaultKeys) -> UnlockedVault?): Boolean {
        val record = observeRecord(account).first() ?: return false
        val vault = withContext(cpu) { open(record.toKeys()) } ?: return false
        unlocked.value = vault
        return true
    }

    /** With a key from [exportKey] that the device's own key store protected. */
    fun unlockWithKey(vaultId: String, key: ByteArray) {
        unlocked.value = crypto.restore(vaultId, key)
    }

    /** A copy for the device's own key store. The caller wipes it. */
    fun exportKey(): ByteArray = open().exportKey()

    private fun open(): UnlockedVault = unlocked.value ?: throw IllegalStateException("The vault is locked")

    suspend fun changePassword(account: Account, password: String) {
        val vault = open()
        val record = observeRecord(account).first() ?: return
        store.save(account.id, record.copy(byPassword = withContext(cpu) { crypto.wrapWithPassword(vault, password) }))
    }

    /** The old recovery key stops working. Returns the new one. */
    suspend fun replaceRecoveryKey(account: Account): String {
        val vault = open()
        val record = observeRecord(account).first() ?: throw IllegalStateException("There is no vault")
        val (key, wrapped) = crypto.newRecoveryKey(vault)
        store.save(account.id, record.copy(byRecovery = wrapped))
        return key
    }

    /** Forgets the key and removes everything decrypted. Files on their way in or out carry on. */
    suspend fun lock() {
        unlocked.value?.lock()
        unlocked.value = null
        wipeTemporaryFiles()
    }

    /** Also for the start of the app, in case the last run was cut off. */
    suspend fun wipeTemporaryFiles() = withContext(io) {
        try {
            fileSystem.deleteRecursively(temporaryDir)
        } catch (_: IOException) {
            // Tried again at the next lock and start.
        }
    }

    /** Null while locked. Newest first. */
    fun contents(account: Account): Flow<VaultContents?> = unlocked.flatMapLatest { vault ->
        if (vault == null) return@flatMapLatest flowOf(null)
        val query = FileQuery(FileScope.Vault, sort = FileSort.ADDED, descending = true, limit = Int.MAX_VALUE)
        library.observeFiles(account.id, query).map { files ->
            if (vault.isLocked) return@map null
            val items = files.mapNotNull { file ->
                file.version.sealed?.let(vault::openInfo)?.let { VaultItem(file, it) }
            }
            VaultContents(items, files.size - items.size)
        }.flowOn(cpu)
    }

    /** Encrypts a file and queues it. What is written to this device's storage is already encrypted. */
    suspend fun add(
        account: Account,
        name: String,
        mimeType: String,
        modifiedAt: Long?,
        preview: ByteArray?,
        content: () -> Source,
    ): JobId {
        val vault = open()
        val info = vault.newInfo(name, mimeType, modifiedAt)
        val source = UploadSource("", OPAQUE_TYPE, null, vault.sealInfo(info)) { vault.encrypt(content(), info) }
        val job = engine.enqueueUpload(account.id, source)
        val version = transfers.find(job)?.version
        if (preview != null && version != null && !vault.isLocked) savePreview(version.id.value, preview)
        return job
    }

    private fun previewFile(versionId: String) = previewDir / versionId

    private suspend fun savePreview(versionId: String, jpeg: ByteArray) = withContext(io) {
        val sealed = open().encryptSmall(jpeg, versionId)
        fileSystem.createDirectories(previewDir)
        fileSystem.write(previewFile(versionId)) { write(sealed) }
        Unit
    }

    /** Devices other than the one that added a file have no preview until it is opened there. */
    suspend fun savePreview(item: VaultItem, jpeg: ByteArray) = savePreview(item.entry.version.id.value, jpeg)

    suspend fun preview(item: VaultItem): ByteArray? = withContext(io) {
        val id = item.entry.version.id.value
        try {
            val sealed = fileSystem.read(previewFile(id)) { readByteArray() }
            unlocked.value?.takeUnless { it.isLocked }?.decryptSmall(sealed, id)
        } catch (_: IOException) {
            null
        }
    }

    /**
     * Downloads a file, still encrypted, unless that was done before. [onQueued] has to see to it that transfers run.
     */
    suspend fun fetch(account: Account, item: VaultItem, onQueued: () -> Unit): Path {
        val version = item.entry.version
        transfers.observeJobs(account.id).first()
            .find { it.direction == TransferDirection.RESTORE && it.state == TransferState.COMPLETED && it.version.id == version.id }
            ?.localPath?.toPath()?.takeIf { withContext(io) { fileSystem.exists(it) } }?.let { return it }
        val id = engine.enqueueRestore(account.id, version.id)
        onQueued()
        val job = transfers.observeJobs(account.id).map { jobs -> jobs.find { it.id == id } }.first { job ->
            job == null || job.state in FINAL_STATES
        }
        if (job?.state != TransferState.COMPLETED) {
            throw StorageException.NotFound(job?.lastError ?: "The download was cancelled")
        }
        return job.localPath.toPath()
    }

    /** Reads a [fetch]ed file. Damaged or altered content fails with [DecryptionException] before it is returned. */
    fun decrypt(fetched: Path, item: VaultItem): Source = open().decrypt(fileSystem.source(fetched), item.info)

    /** Writes a decrypted copy that lasts until the vault is locked, for showing in another app. */
    suspend fun decryptTemporarily(fetched: Path, item: VaultItem): Path = withContext(io) {
        val dir = temporaryDir / Uuid.random().toString()
        fileSystem.createDirectories(dir)
        val name = item.info.name.map { if (it == '/' || it == '\\' || it.code < 32) '_' else it }.joinToString("")
        val target = dir / name.takeUnless { it.isBlank() || it == "." || it == ".." }.orEmpty().ifEmpty { "file" }
        try {
            decrypt(fetched, item).buffer().use { source -> fileSystem.write(target) { writeAll(source) } }
        } catch (e: IOException) {
            fileSystem.deleteRecursively(dir)
            throw e
        }
        target
    }

    /** Deletes for good; there is no trash for the vault. Transfers have to run for the remote copy to go. */
    suspend fun delete(account: Account, items: List<VaultItem>) {
        val selection = Selection(items.map { it.entry.id }.toSet())
        library.trash(account.id, selection)
        library.requestPurge(account.id, selection)
        withContext(io) { items.forEach { fileSystem.delete(previewFile(it.entry.version.id.value)) } }
    }

    private fun VaultKeys.toRecord() = VaultRecord(vaultId, byPassword, byRecovery)

    private fun VaultRecord.toKeys() = VaultKeys(vaultId, byPassword, byRecovery)

    private companion object {
        const val OPAQUE_TYPE = "application/octet-stream"
        val FINAL_STATES = setOf(TransferState.COMPLETED, TransferState.FAILED, TransferState.CANCELLED)
    }
}
