package app.kuthuri.security

import okio.Buffer
import okio.BufferedSource
import okio.EOFException
import okio.Source
import okio.Timeout
import okio.buffer

/**
 * Encrypted files. A header holds a magic number and a random salt, from which the file's own key is derived. The
 * content follows in chunks, each authenticated on its own, so that files of any size can be read without holding
 * them in memory and without releasing anything unverified. A chunk's nonce is its number and whether it is the last,
 * so chunks cannot be reordered, dropped or cut off unnoticed. This is the STREAM construction.
 */
internal object SealedStream {
    const val SALT_BYTES = 32
    const val CHUNK_BYTES = 65_536
    private val MAGIC = "KVF1".encodeToByteArray()
    private val HEADER_BYTES = MAGIC.size + SALT_BYTES

    fun header(salt: ByteArray) = MAGIC + salt

    /** How much content a file of [sealedBytes] holds. */
    fun plainSize(sealedBytes: Long): Long {
        val body = sealedBytes - HEADER_BYTES
        val chunks = (body + CHUNK_BYTES + TAG_BYTES - 1) / (CHUNK_BYTES + TAG_BYTES)
        return (body - chunks * TAG_BYTES).coerceAtLeast(0)
    }

    fun readHeader(source: BufferedSource): ByteArray {
        try {
            if (!source.readByteArray(MAGIC.size.toLong()).contentEquals(MAGIC)) throw DecryptionException("Not a vault file")
            return source.readByteArray(SALT_BYTES.toLong())
        } catch (_: EOFException) {
            throw DecryptionException("The file is incomplete")
        }
    }

    fun nonce(chunk: Int, isLast: Boolean) = ByteArray(NONCE_BYTES).also {
        for (i in 0..3) it[7 + i] = (chunk ushr (24 - 8 * i)).toByte()
        it[11] = if (isLast) 1 else 0
    }
}

private abstract class ChunkedSource(private val source: BufferedSource, private val inputBytes: Int) : Source {
    protected val ready = Buffer()
    private val chunk = ByteArray(inputBytes)
    private var number = 0
    private var isDone = false

    abstract fun transform(chunk: ByteArray, length: Int, number: Int, isLast: Boolean): ByteArray

    override fun read(sink: Buffer, byteCount: Long): Long {
        while (ready.size == 0L) {
            if (isDone) return -1
            var length = 0
            while (length < inputBytes) {
                val read = source.read(chunk, length, inputBytes - length)
                if (read < 0) break
                length += read
            }
            isDone = source.exhausted()
            check(number >= 0) { "Too large" }
            ready.write(transform(chunk, length, number++, isDone))
        }
        return ready.read(sink, byteCount)
    }

    override fun timeout(): Timeout = source.timeout()

    override fun close() {
        chunk.fill(0)
        ready.clear()
        source.close()
    }
}

internal fun encrypting(crypto: CryptoPrimitives, content: Source, key: ByteArray, salt: ByteArray): Source {
    val header = SealedStream.header(salt)
    return object : ChunkedSource(content.buffer(), SealedStream.CHUNK_BYTES) {
        init {
            ready.write(header)
        }

        override fun transform(chunk: ByteArray, length: Int, number: Int, isLast: Boolean) =
            crypto.encrypt(key, SealedStream.nonce(number, isLast), chunk, length, header)
    }
}

/** [content] is positioned after its header. */
internal fun decrypting(crypto: CryptoPrimitives, content: BufferedSource, key: ByteArray, salt: ByteArray): Source {
    val header = SealedStream.header(salt)
    return object : ChunkedSource(content, SealedStream.CHUNK_BYTES + TAG_BYTES) {
        override fun transform(chunk: ByteArray, length: Int, number: Int, isLast: Boolean): ByteArray {
            if (length < TAG_BYTES) throw DecryptionException("The file is incomplete")
            return crypto.decrypt(key, SealedStream.nonce(number, isLast), chunk, length, header)
        }
    }
}
