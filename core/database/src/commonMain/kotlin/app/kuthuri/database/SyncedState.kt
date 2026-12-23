package app.kuthuri.database

import app.kuthuri.domain.AccountId
import app.kuthuri.domain.Change
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FolderId
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** The settings that are exchanged between devices. An empty value is the same as never having been set. */
internal object Property {
    const val FILE_FOLDER = "f.folder"
    const val FILE_NAME = "f.name"
    const val FILE_FAVORITE = "f.favorite"
    const val FILE_TRASHED = "f.trash"

    /** Followed by the lower-cased tag; the value is the tag as written. */
    const val FILE_TAG = "f.tag."
    const val FOLDER_PARENT = "d.parent"
    const val FOLDER_NAME = "d.name"
    const val FOLDER_TRASHED = "d.trash"

    /** Deleted for good. Never undone. */
    const val FOLDER_DELETED = "d.deleted"
    const val DEVICE_NAME = "v.name"
    /** The vault's key, encrypted under the password and under the recovery key. */
    const val VAULT_PASSWORD = "k.password"
    const val VAULT_RECOVERY = "k.recovery"
    const val YES = "1"
}

/**
 * Settings, and the folders, tags and file columns computed from them. Nothing else writes those, and the result
 * depends only on the settings, so devices holding the same settings show the same library. Call inside a transaction.
 */
internal class SyncedState(db: KuthuriDatabase) {
    private val sync = db.syncQueries
    private val index = db.indexQueries
    private val library = db.libraryQueries

    fun localDevice(name: String, now: Instant): DeviceId = DeviceId(
        index.selectLocalDevice().executeAsOneOrNull()
            ?: Uuid.random().toString().also { index.insertDevice(it, name, 1, now.toEpochMilliseconds()) },
    )

    /** Records a change made on this device. [project] has to follow. */
    fun set(account: AccountId, entityId: String, property: String, value: String, now: Instant) {
        val current = sync.selectSetting(account.value, entityId, property).executeAsOneOrNull()
        if (current?.value_.orEmpty() == value) return
        val clock = sync.selectBookkeeping(account.value).executeAsOne().clock
        val stamp = maxOf(now.toEpochMilliseconds(), clock + 1)
        sync.setClock(stamp, account.value)
        sync.putSetting(Sync_state(account.value, entityId, property, value, stamp, localDevice("", now).value, null))
    }

    fun merge(account: AccountId, changes: List<Change>) {
        val won = changes.filter { put(account, it) }
        if (won.isEmpty()) return
        sync.setClock(maxOf(sync.selectBookkeeping(account.value).executeAsOne().clock, won.maxOf { it.stamp }), account.value)
        val files = won.filter { it.property.startsWith("f.") }
        // The other device was still using these when this one asked to delete them for good.
        files.filterNot { it.property == Property.FILE_TRASHED && it.value == Property.YES }
            .mapTo(mutableSetOf()) { it.entityId }
            .forEach { library.setPurging(0, account.value, it) }
        val folders = won.filter { it.property.startsWith("d.") }
        keepFilesOfChangedFolders(account, folders)
        project(account, files.mapTo(mutableSetOf()) { FileId(it.entityId) }, foldersChanged = folders.isNotEmpty())
    }

    private fun put(account: AccountId, change: Change): Boolean {
        val current = sync.selectSetting(account.value, change.entityId, change.property).executeAsOneOrNull()
        val wins = current == null || change.stamp > current.stamp ||
            (change.stamp == current.stamp && change.deviceId.value > current.device_id)
        if (wins) {
            sync.putSetting(
                Sync_state(
                    account.value, change.entityId, change.property, change.value, change.stamp, change.deviceId.value, 0,
                ),
            )
        }
        return wins
    }

    /** As for files: a folder deleted here but restored, moved or renamed elsewhere must not take its files with it. */
    private fun keepFilesOfChangedFolders(account: AccountId, changes: List<Change>) {
        val kept = changes.filter { it.value != Property.YES || it.property.let { p -> p == Property.FOLDER_NAME || p == Property.FOLDER_PARENT } }
        if (kept.isEmpty()) return
        val settings = sync.selectFolderSettings(account.value).executeAsList()
        val deleted = settings.filter { it.property_ == Property.FOLDER_DELETED && it.value_ == Property.YES }
            .mapTo(mutableSetOf()) { it.entity_id }
        val children = settings.filter { it.property_ == Property.FOLDER_PARENT }.groupBy({ it.value_ }, { it.entity_id })
        val pending = ArrayDeque(kept.map { it.entityId }.filter { it in deleted })
        val visited = mutableSetOf<String>()
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            if (!visited.add(id)) continue
            sync.selectFilesPlacedIn(account.value, id).executeAsList().forEach { library.setPurging(0, account.value, it) }
            pending += children[id].orEmpty()
        }
    }

    /** Brings the view up to date with the settings of [files] and, if [foldersChanged], of every folder. */
    fun project(account: AccountId, files: Set<FileId>, foldersChanged: Boolean) {
        val affected = files.mapTo(mutableSetOf()) { it.value }
        if (foldersChanged) {
            for (folder in projectFolders(account)) {
                affected += sync.selectFilesPlacedIn(account.value, folder).executeAsList()
            }
        }
        affected.forEach { projectFile(account, FileId(it)) }
        if (affected.isNotEmpty()) library.deleteUnusedTags(account.value)
    }

    private class FolderSettings {
        var name: String? = null
        var parent: String? = null
        var parentStamp = 0L
        var trashed = false
        var deleted = false
    }

    /** Returns the folders whose contents are affected. */
    private fun projectFolders(account: AccountId): Set<String> {
        val folders = mutableMapOf<String, FolderSettings>()
        for (row in sync.selectFolderSettings(account.value).executeAsList()) {
            val folder = folders.getOrPut(row.entity_id) { FolderSettings() }
            when (row.property_) {
                Property.FOLDER_NAME -> folder.name = row.value_
                Property.FOLDER_PARENT -> {
                    folder.parent = row.value_
                    folder.parentStamp = row.stamp
                }
                Property.FOLDER_TRASHED -> folder.trashed = row.value_ == Property.YES
                Property.FOLDER_DELETED -> folder.deleted = row.value_ == Property.YES
            }
        }
        folders.values.removeAll { it.deleted || it.name.isNullOrEmpty() }
        // A folder whose parent is gone moves to the top level.
        folders.values.forEach { if (it.parent !in folders) it.parent = null }
        breakLoops(folders)

        val trashRoots = mutableMapOf<String, String?>()
        for (start in folders.keys) {
            val path = mutableListOf<String>()
            var next: String? = start
            while (next != null && next !in trashRoots) {
                path += next
                next = folders.getValue(next).parent
            }
            var root = next?.let { trashRoots[it] }
            for (id in path.asReversed()) {
                if (folders.getValue(id).trashed) root = id
                trashRoots[id] = root
            }
        }

        val affected = mutableSetOf<String>()
        val shown = library.selectAllFolders(account.value).executeAsList().associateBy { it.id }
        for ((id, folder) in folders) {
            val old = shown[id]
            val name = folder.name!!
            val root = trashRoots[id]
            if (old == null) {
                library.insertFolder(id, account.value, folder.parent, name, 0, root)
            } else if (old.parent_id != folder.parent || old.name != name || old.trash_root != root) {
                library.updateFolder(folder.parent, name, root, account.value, id)
            }
            if (old == null || old.trash_root != root) affected += id
        }
        for (id in shown.keys - folders.keys) {
            library.deleteFolder(account.value, id)
            affected += id
        }
        return affected
    }

    /**
     * Two devices can each move a folder into the other's, leaving a loop that nothing leads to. The most recently
     * moved folder of a loop goes to the top level, which every device works out alike.
     */
    private fun breakLoops(folders: Map<String, FolderSettings>) {
        val done = mutableSetOf<String>()
        for (start in folders.keys) {
            val path = LinkedHashSet<String>()
            var next: String? = start
            while (next != null && next !in done && path.add(next)) next = folders.getValue(next).parent
            if (next != null && next in path) {
                val loop = path.dropWhile { it != next }
                val latest = loop.maxWith(compareBy<String> { folders.getValue(it).parentStamp }.thenBy { it })
                folders.getValue(latest).parent = null
            }
            done += path
        }
    }

    fun projectFile(account: AccountId, id: FileId) {
        val file = library.selectFile(account.value, id.value).executeAsOneOrNull() ?: return
        val settings = sync.selectSettings(account.value, id.value).executeAsList().associate { it.property_ to it.value_ }
        val folder = settings[Property.FILE_FOLDER]?.takeIf { it.isNotEmpty() }
            ?.let { library.selectFolder(account.value, it).executeAsOneOrNull() }
        val name = settings[Property.FILE_NAME]?.takeIf { it.isNotEmpty() }
            ?: index.selectVersion(account.value, file.current_version_id).executeAsOne().name
        val trashRoot = if (settings[Property.FILE_TRASHED] == Property.YES) id.value else folder?.trash_root
        val tags = settings.filter { it.key.startsWith(Property.FILE_TAG) && it.value.isNotEmpty() }.values.sorted()
        projectTags(account, id, tags)
        library.organiseFile(
            folder?.id, name, if (settings[Property.FILE_FAVORITE] == Property.YES) 1 else 0, trashRoot,
            // Lower-cased here because SQLite only folds ASCII.
            (listOf(name) + tags).joinToString("\n").lowercase(), account.value, id.value,
        )
    }

    private fun projectTags(account: AccountId, file: FileId, names: List<String>) {
        val shown = library.selectTagsOfFile(account.value, file.value).executeAsList()
        val wanted = names.associateBy { it.lowercase() }
        shown.filter { it.name.lowercase() !in wanted }.forEach { library.untagFile(account.value, file.value, it.id) }
        val missing = wanted - shown.map { it.name.lowercase() }.toSet()
        if (missing.isEmpty()) return
        val existing = library.selectTags(account.value).executeAsList().associateBy { it.name.lowercase() }
        for ((key, name) in missing) {
            val tag = existing[key]?.id ?: Uuid.random().toString().also { library.insertTag(it, account.value, name) }
            library.tagFile(account.value, file.value, tag)
        }
    }

    fun tagSettings(account: AccountId, file: FileId, tag: String): List<String> =
        sync.selectSettings(account.value, file.value).executeAsList()
            .filter { it.property_.startsWith(Property.FILE_TAG) && it.value_.equals(tag, ignoreCase = true) }
            .map { it.property_ }

    fun forget(account: AccountId, file: FileId) = sync.deleteSettings(account.value, file.value)

    fun isLiveFolder(account: AccountId, id: FolderId): Boolean =
        library.selectFolder(account.value, id.value).executeAsOneOrNull()?.let { it.trash_root == null } ?: false
}
