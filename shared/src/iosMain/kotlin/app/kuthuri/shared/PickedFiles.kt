@file:OptIn(ExperimentalForeignApi::class)

package app.kuthuri.shared

import app.kuthuri.transfers.UploadSource
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.ForwardingSource
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Source
import platform.Foundation.NSFileCoordinator
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL

/**
 * Files the user picked in one of the system's dialogs. [areCopies] says that they were made for this app, and are deleted
 * once they have been read.
 */
internal fun picked(files: List<NSURL>, areCopies: Boolean): Flow<UploadSource> = flow {
    for (file in files) {
        try {
            // Without flowOn, which would not wait here until the file has been read.
            emit(withContext(Dispatchers.IO) { describe(file) })
        } finally {
            if (areCopies) NSFileManager.defaultManager.removeItemAtURL(file, null)
        }
    }
}

private fun describe(file: NSURL): UploadSource {
    val hasAccess = file.startAccessingSecurityScopedResource()
    val metadata = file.path?.let { FileSystem.SYSTEM.metadataOrNull(it.toPath()) }
    if (hasAccess) file.stopAccessingSecurityScopedResource()
    val name = file.lastPathComponent ?: "file"
    return UploadSource(
        name = name,
        mimeType = typeOf(name),
        modifiedAt = metadata?.lastModifiedAtMillis?.let(Instant::fromEpochMilliseconds),
        sizeBytes = metadata?.size ?: 0,
        open = { open(file) },
    )
}

/** Waits for the download if the file is only in iCloud, or in another app's cloud. */
private fun open(file: NSURL): Source {
    val hasAccess = file.startAccessingSecurityScopedResource()
    fun end() {
        if (hasAccess) file.stopAccessingSecurityScopedResource()
    }
    var source: Source? = null
    var failure: IOException? = null
    NSFileCoordinator().coordinateReadingItemAtURL(file, 0u, null) { actual ->
        try {
            source = FileSystem.SYSTEM.source(actual!!.path!!.toPath())
        } catch (e: IOException) {
            failure = e
        }
    }
    val opened = source
    if (opened == null) {
        end()
        throw failure ?: IOException("The file is not available")
    }
    return object : ForwardingSource(opened) {
        override fun close() {
            super.close()
            end()
        }
    }
}

/** Gives stored files their names back, so that other apps see them. The content is not copied. */
internal class NamedFiles(private val directory: Path) {
    fun url(file: SharedFile): NSURL {
        val name = file.name.replace('/', '_').takeUnless { it.isBlank() || it == "." || it == ".." } ?: "file"
        val target = directory / Uuid.random().toString() / name
        FileSystem.SYSTEM.createDirectories(target.parent!!)
        val manager = NSFileManager.defaultManager
        if (!manager.linkItemAtURL(file.path.toUrl(), target.toUrl(), null)) {
            manager.copyItemAtURL(file.path.toUrl(), target.toUrl(), null)
        }
        return target.toUrl()
    }

    fun removeLeftovers() {
        try {
            FileSystem.SYSTEM.deleteRecursively(directory)
        } catch (_: IOException) {
            // iOS empties this place itself in time.
        }
    }
}
