package app.kuthuri.storage

import app.kuthuri.domain.ContentHash
import okio.BufferedSource
import okio.FileSystem
import okio.HashingSink
import okio.Path
import okio.buffer
import okio.use

data class HashedCopy(val hash: ContentHash, val sizeBytes: Long)

/** Streams [source] to [target], hashing on the way so the digest describes exactly the bytes written. */
fun FileSystem.copyHashing(source: BufferedSource, target: Path): HashedCopy {
    val hashing = HashingSink.sha256(sink(target))
    val size = hashing.buffer().use { it.writeAll(source) }
    return HashedCopy(ContentHash(hashing.hash.hex()), size)
}
