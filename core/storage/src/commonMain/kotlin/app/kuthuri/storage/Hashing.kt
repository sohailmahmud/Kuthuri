package app.kuthuri.storage

import app.kuthuri.domain.ContentHash
import okio.BufferedSource
import okio.FileSystem
import okio.HashingSink
import okio.Path
import okio.buffer
import okio.use

data class HashedCopy(val hash: ContentHash, val sizeBytes: Long)

/**
 * Streams [source] to [target], hashing on the way so the digest describes exactly the bytes written.
 * Stops soon after [limit] bytes, so that a file too large to be stored does not fill the disk first.
 */
fun FileSystem.copyHashing(source: BufferedSource, target: Path, limit: Long = Long.MAX_VALUE): HashedCopy {
    val hashing = HashingSink.sha256(sink(target))
    var size = 0L
    hashing.buffer().use { out ->
        while (size <= limit) {
            val count = source.read(out.buffer, SEGMENT)
            if (count == -1L) break
            size += count
            out.emitCompleteSegments()
        }
    }
    return HashedCopy(ContentHash(hashing.hash.hex()), size)
}

private const val SEGMENT = 8192L
