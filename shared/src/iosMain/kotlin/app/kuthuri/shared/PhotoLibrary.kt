@file:OptIn(ExperimentalForeignApi::class)

package app.kuthuri.shared

import app.kuthuri.transfers.SourceFile
import app.kuthuri.transfers.SourceUnavailableException
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlin.uuid.Uuid
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.suspendCancellableCoroutine
import okio.FileSystem
import okio.ForwardingSource
import okio.IOException
import okio.Path
import okio.Source
import platform.Foundation.NSError
import platform.Foundation.NSURL
import platform.Foundation.timeIntervalSince1970
import platform.Photos.PHAccessLevelReadWrite
import platform.Photos.PHAsset
import platform.Photos.PHAssetCollection
import platform.Photos.PHAssetCollectionSubtypeAny
import platform.Photos.PHAssetCollectionType
import platform.Photos.PHAssetCollectionTypeAlbum
import platform.Photos.PHAssetCollectionTypeSmartAlbum
import platform.Photos.PHAssetResource
import platform.Photos.PHAssetResourceManager
import platform.Photos.PHAssetResourceRequestOptions
import platform.Photos.PHAssetResourceTypeAlternatePhoto
import platform.Photos.PHAssetResourceTypeAudio
import platform.Photos.PHAssetResourceTypeFullSizePhoto
import platform.Photos.PHAssetResourceTypeFullSizeVideo
import platform.Photos.PHAssetResourceTypePairedVideo
import platform.Photos.PHAssetResourceTypePhoto
import platform.Photos.PHAssetResourceTypeVideo
import platform.Photos.PHAuthorizationStatus
import platform.Photos.PHAuthorizationStatusAuthorized
import platform.Photos.PHAuthorizationStatusLimited
import platform.Photos.PHAuthorizationStatusNotDetermined
import platform.Photos.PHFetchResult
import platform.Photos.PHPhotoLibrary
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_SEC
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time

enum class PhotoAccess {
    NOT_ASKED, NONE,

    /** The user shared only some photos. The others are invisible to the app. */
    SELECTED,
    ALL,
}

data class Album(val id: String, val name: String, val count: Int)

/** Reads the originals in the photo library, from iCloud if they are not on the device. Never changes anything there. */
class PhotoLibrary(private val temporary: Path) {
    fun access(): PhotoAccess = read(PHPhotoLibrary.authorizationStatusForAccessLevel(PHAccessLevelReadWrite))

    /** Shows the system's question the first time. There is no way to ask for reading alone. */
    suspend fun requestAccess(): PhotoAccess = suspendCancellableCoroutine { waiting ->
        PHPhotoLibrary.requestAuthorizationForAccessLevel(PHAccessLevelReadWrite) { waiting.resume(read(it)) }
    }

    private fun read(status: PHAuthorizationStatus) = when (status) {
        PHAuthorizationStatusAuthorized -> PhotoAccess.ALL
        PHAuthorizationStatusLimited -> PhotoAccess.SELECTED
        PHAuthorizationStatusNotDetermined -> PhotoAccess.NOT_ASKED
        else -> PhotoAccess.NONE
    }

    /** Largest first, which puts the whole library at the top. */
    fun albums(): List<Album> = listOf(PHAssetCollectionTypeSmartAlbum, PHAssetCollectionTypeAlbum)
        .flatMap { type: PHAssetCollectionType ->
            PHAssetCollection.fetchAssetCollectionsWithType(type, PHAssetCollectionSubtypeAny, null).items<PHAssetCollection>()
        }
        .map { Album(it.localIdentifier, it.localizedTitle.orEmpty(), PHAsset.fetchAssetsInAssetCollection(it, null).count.toInt()) }
        .filter { it.count > 0 }
        .sortedByDescending { it.count }

    /** [checkActive] is called between photos, because a large library takes a while. */
    fun files(album: String, checkActive: () -> Unit): List<SourceFile> {
        // Without permission the library looks empty instead of refusing.
        if (access() != PhotoAccess.ALL && access() != PhotoAccess.SELECTED) {
            throw SourceUnavailableException("Kuthuri may not read your photos. Allow it in Settings.")
        }
        val collection = PHAssetCollection.fetchAssetCollectionsWithLocalIdentifiers(listOf(album), null)
            .items<PHAssetCollection>().firstOrNull() ?: throw SourceUnavailableException("The album is not there any more.")
        return PHAsset.fetchAssetsInAssetCollection(collection, null).items<PHAsset>().flatMap { asset ->
            checkActive()
            files(asset)
        }.toList()
    }

    private fun files(asset: PHAsset): List<SourceFile> {
        val created = asset.creationDate?.timeIntervalSince1970?.let(::instant)
        val changed = asset.modificationDate?.timeIntervalSince1970?.let(::instant)
        return PHAssetResource.assetResourcesForAsset(asset).filterIsInstance<PHAssetResource>().mapNotNull { resource ->
            val isEdited = resource.type == PHAssetResourceTypeFullSizePhoto || resource.type == PHAssetResourceTypeFullSizeVideo
            if (!isEdited && resource.type !in ORIGINALS) return@mapNotNull null
            val original = resource.originalFilename
            SourceFile(
                key = "${asset.localIdentifier}/${resource.type}",
                folders = emptyList(),
                name = if (isEdited) editedName(asset, original) else original,
                mimeType = typeOf(original),
                sizeBytes = null,
                // An original never changes. The library's own date does, for example when a photo becomes a favourite.
                modifiedAt = if (isEdited) changed else created,
                open = { open(resource) },
            )
        }
    }

    /** The library calls every edited photo FullSizeRender. */
    private fun editedName(asset: PHAsset, rendered: String): String {
        val original = PHAssetResource.assetResourcesForAsset(asset).filterIsInstance<PHAssetResource>()
            .firstOrNull { it.type == PHAssetResourceTypePhoto || it.type == PHAssetResourceTypeVideo }?.originalFilename
        return "${(original ?: rendered).substringBeforeLast('.')} (edited).${rendered.substringAfterLast('.')}"
    }

    /** The library only gives its files away as a copy, which is deleted when the source is closed. */
    private fun open(resource: PHAssetResource): Source {
        FileSystem.SYSTEM.createDirectories(temporary)
        val copy = temporary / Uuid.random().toString()
        val result = Copying()
        val options = PHAssetResourceRequestOptions().apply {
            networkAccessAllowed = true
            progressHandler = { result.lastProgress = TimeSource.Monotonic.markNow() }
        }
        PHAssetResourceManager.defaultManager().writeDataForAssetResource(resource, NSURL.fileURLWithPath(copy.toString()), options) {
            result.error = it
            dispatch_semaphore_signal(result.finished)
        }
        try {
            while (dispatch_semaphore_wait(result.finished, dispatch_time(DISPATCH_TIME_NOW, NSEC_PER_SEC.toLong())) != 0L) {
                if (result.lastProgress.elapsedNow() > PATIENCE) throw IOException("The photo could not be fetched from iCloud")
            }
            result.error?.let { throw IOException(it.localizedDescription) }
            return Temporary(FileSystem.SYSTEM.source(copy), copy)
        } catch (e: IOException) {
            FileSystem.SYSTEM.delete(copy)
            throw e
        }
    }

    /** Copies left by a killed process. */
    fun removeLeftovers() = FileSystem.SYSTEM.deleteRecursively(temporary)

    private class Copying {
        val finished = dispatch_semaphore_create(0)

        @Volatile var error: NSError? = null

        @Volatile var lastProgress = TimeSource.Monotonic.markNow()
    }

    private class Temporary(source: Source, private val file: Path) : ForwardingSource(source) {
        override fun close() {
            super.close()
            FileSystem.SYSTEM.delete(file)
        }
    }

    private companion object {
        val PATIENCE = 3.minutes

        /** With a Live Photo's video, and the raw file some cameras add. */
        val ORIGINALS = setOf(
            PHAssetResourceTypePhoto, PHAssetResourceTypeVideo, PHAssetResourceTypeAudio, PHAssetResourceTypePairedVideo,
            PHAssetResourceTypeAlternatePhoto,
        )

        fun instant(seconds: Double) = Instant.fromEpochMilliseconds((seconds * 1_000).toLong())

        inline fun <reified T> PHFetchResult.items(): Sequence<T> =
            (0uL until count).asSequence().map { objectAtIndex(it) as T }
    }
}
