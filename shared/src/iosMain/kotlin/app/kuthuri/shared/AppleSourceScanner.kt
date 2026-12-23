@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package app.kuthuri.shared

import app.kuthuri.domain.BackupSource
import app.kuthuri.domain.SourceKind
import app.kuthuri.imports.ExportReader
import app.kuthuri.imports.ZipArchive
import app.kuthuri.transfers.SourceFile
import app.kuthuri.transfers.SourceScanner
import app.kuthuri.transfers.SourceUnavailableException
import kotlin.time.Instant
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.Closeable
import okio.FileNotFoundException
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSData
import platform.Foundation.NSURL
import platform.Foundation.base64EncodedStringWithOptions
import platform.Foundation.create

/** Reads the photo library, and folders and ZIP files the user has opened to the app. */
class AppleSourceScanner(private val photos: PhotoLibrary, private val io: CoroutineDispatcher) : SourceScanner {
    /** Kept open for a run, because access ends with them. */
    private val opened = mutableListOf<Closeable>()

    override suspend fun scan(source: BackupSource): List<SourceFile> = withContext(io) {
        when (source.kind) {
            SourceKind.PHOTOS -> photos.files(source.locator) { ensureActive() }
            SourceKind.FOLDER -> folder(source.locator) { ensureActive() }
            SourceKind.IMPORT_FOLDER -> ExportReader { ensureActive() }.read(folder(source.locator) { ensureActive() })
            SourceKind.IMPORT_ZIP -> ExportReader { ensureActive() }.read(zips(source.locator.lines()))
        }
    }

    override fun release() {
        opened.asReversed().forEach { it.close() }
        opened.clear()
    }

    private fun open(locator: String): Path {
        val url = resolve(locator) ?: throw SourceUnavailableException("It is not there any more. Choose it again.")
        // False for what is inside the app's own folder, which needs no permission.
        if (url.startAccessingSecurityScopedResource()) opened += Access(url)
        return url.path!!.toPath()
    }

    private fun folder(locator: String, checkActive: () -> Unit): List<SourceFile> {
        val root = open(locator)
        val files = mutableListOf<SourceFile>()
        val waiting = ArrayDeque(listOf(root to emptyList<String>()))
        while (waiting.isNotEmpty()) {
            checkActive()
            val (directory, names) = waiting.removeFirst()
            val children = FileSystem.SYSTEM.listOrNull(directory) ?: if (directory == root) {
                throw SourceUnavailableException("The folder cannot be read. Choose it again.")
            } else {
                continue // Deleted a moment ago.
            }
            for (path in children) {
                val metadata = FileSystem.SYSTEM.metadataOrNull(path) ?: continue
                if (metadata.isDirectory) {
                    waiting += path to names + path.name
                } else if (metadata.isRegularFile) {
                    files += SourceFile(
                        key = path.relativeTo(root).toString(),
                        folders = names,
                        name = path.name,
                        mimeType = typeOf(path.name),
                        sizeBytes = metadata.size ?: 0,
                        modifiedAt = metadata.lastModifiedAtMillis?.let(Instant::fromEpochMilliseconds),
                        open = { FileSystem.SYSTEM.source(path) },
                    )
                }
            }
        }
        return files
    }

    private fun zips(locators: List<String>): List<SourceFile> =
        locators.flatMapIndexed { i, locator ->
            val archive = try {
                ZipArchive(FileSystem.SYSTEM.openReadOnly(open(locator)), ::typeOf)
            } catch (_: FileNotFoundException) {
                throw SourceUnavailableException("The ZIP file is not there any more.")
            } catch (_: IOException) {
                throw SourceUnavailableException("The ZIP file is damaged or incomplete.")
            }
            opened += archive
            archive.files("$i/")
        }

    private class Access(private val url: NSURL) : Closeable {
        override fun close() = url.stopAccessingSecurityScopedResource()
    }

    companion object {
        /**
         * What to remember of a file or folder the user has just picked, so that it can be opened again after a restart.
         * Null if it gives no lasting access. An import of several ZIP files has one of these per line.
         */
        fun locator(picked: NSURL): String? {
            val hasAccess = picked.startAccessingSecurityScopedResource()
            try {
                return picked.bookmarkDataWithOptions(0u, null, null, null)?.base64EncodedStringWithOptions(0u)
            } finally {
                if (hasAccess) picked.stopAccessingSecurityScopedResource()
            }
        }

        private fun resolve(locator: String): NSURL? =
            NSData.create(base64EncodedString = locator, options = 0u)?.let { NSURL.URLByResolvingBookmarkData(it, 0u, null, null, null) }
    }
}
