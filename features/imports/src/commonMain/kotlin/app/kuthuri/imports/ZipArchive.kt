package app.kuthuri.imports

import app.kuthuri.transfers.SourceFile
import kotlin.math.min
import kotlin.time.Instant
import okio.Buffer
import okio.Closeable
import okio.FileHandle
import okio.ForwardingSource
import okio.IOException
import okio.Inflater
import okio.InflaterSource
import okio.Source
import okio.buffer

/**
 * Reads files straight out of a ZIP, without unpacking it to the device first. Takes over [file].
 *
 * Android's own ZipFile needs a path, which files the user picks do not have. Its stream reader would have to go
 * through the whole archive for every file. Handles what exports use: plain or deflated files, of any size.
 *
 * @throws IOException if it is not a ZIP, or is incomplete.
 */
class ZipArchive(private val file: FileHandle, private val typeOf: (name: String) -> String) : Closeable {
    private class Entry(
        val name: String,
        val flags: Int,
        val method: Int,
        val checksum: Long,
        val packedBytes: Long,
        val sizeBytes: Long,
        val offset: Long,
        val modifiedAt: Instant?,
    )

    private val entries: List<Entry> = try {
        readDirectory()
    } catch (e: IOException) {
        file.close()
        throw e
    } catch (_: RuntimeException) {
        file.close() // Lengths in a damaged directory led outside it.
        throw damaged()
    }

    /** [keyPrefix] tells the archives of one import apart. */
    fun files(keyPrefix: String): List<SourceFile> = entries.filter { !it.name.endsWith('/') }.mapNotNull { entry ->
        // Names are only ever used in the library, but should not look like paths there either.
        val path = entry.name.split('/', '\\').filter { it.isNotBlank() && it != "." && it != ".." }
        val name = path.lastOrNull() ?: return@mapNotNull null
        SourceFile(
            keyPrefix + entry.name, path.dropLast(1), name, typeOf(name), entry.sizeBytes, entry.modifiedAt,
        ) { open(entry) }
    }

    override fun close() = file.close()

    private fun damaged() = IOException("The ZIP file is damaged")

    private fun read(position: Long, length: Int): ByteArray {
        if (position < 0 || position > file.size() - length) throw damaged()
        val bytes = ByteArray(length)
        var done = 0
        while (done < length) {
            val count = file.read(position + done, bytes, done, length - done)
            if (count < 0) throw damaged()
            done += count
        }
        return bytes
    }

    // Numbers are stored with their lowest byte first.
    private fun ByteArray.number(at: Int, bytes: Int): Long =
        (bytes - 1 downTo 0).fold(0L) { value, i -> (value shl 8) or (this[at + i].toLong() and 0xff) }

    private fun ByteArray.short(at: Int) = number(at, 2).toInt()

    private fun ByteArray.int(at: Int) = number(at, 4)

    private fun ByteArray.long(at: Int) = number(at, 8)

    private fun readDirectory(): List<Entry> {
        // The end record is followed by a comment of up to 65,535 bytes.
        val tailBytes = min(file.size(), 65_535L + END_BYTES).toInt()
        val tailStart = file.size() - tailBytes
        val tail = read(tailStart, tailBytes)
        val end = (tailBytes - END_BYTES downTo 0).firstOrNull { tail.int(it) == END && it + END_BYTES + tail.short(it + 20) == tailBytes }
            ?: throw IOException("This is not a complete ZIP file")
        var size = tail.int(end + 12)
        var offset = tail.int(end + 16)
        var count = tail.short(end + 10).toLong()
        if (size == MAX_INT || offset == MAX_INT || count == 0xffffL) {
            // Too large for the original format. A second end record has larger fields.
            val locator = tailStart + end - LOCATOR_BYTES
            if (locator >= 0) {
                val place = read(locator, LOCATOR_BYTES)
                if (place.int(0) == LOCATOR_64) {
                    val large = read(place.long(8), END_64_BYTES)
                    if (large.int(0) != END_64) throw damaged()
                    count = large.long(32)
                    size = large.long(40)
                    offset = large.long(48)
                }
            }
        }
        if (size !in 0..MAX_DIRECTORY_BYTES) throw damaged()
        val directory = read(offset, size.toInt())
        var at = 0
        val entries = mutableListOf<Entry>()
        while (at < size) {
            if (directory.int(at) != ENTRY) throw damaged()
            val (nameBytes, extraBytes, commentBytes) = listOf(28, 30, 32).map { directory.short(at + it) }
            entries += readEntry(directory, at, nameBytes, extraBytes)
            at += ENTRY_BYTES + nameBytes + extraBytes + commentBytes
        }
        if (entries.size.toLong() != count) throw damaged()
        return entries
    }

    private fun readEntry(directory: ByteArray, at: Int, nameBytes: Int, extraBytes: Int): Entry {
        var packed = directory.int(at + 20)
        var size = directory.int(at + 24)
        var offset = directory.int(at + 42)
        var modified = dosTime(directory.short(at + 14), directory.short(at + 12))
        var extra = at + ENTRY_BYTES + nameBytes
        val extraEnd = extra + extraBytes
        while (extra + 4 <= extraEnd) {
            val (type, length) = directory.short(extra) to directory.short(extra + 2)
            var field = extra + 4
            if (field + length > extraEnd) break
            if (type == EXTRA_64) {
                fun next() = directory.long(field).also { field += 8 }
                if (size == MAX_INT) size = next()
                if (packed == MAX_INT) packed = next()
                if (offset == MAX_INT) offset = next()
            } else if (type == EXTRA_TIME && length >= 5 && directory[field].toInt() and 1 != 0) {
                // Unlike the main field, this one does not depend on a time zone.
                modified = Instant.fromEpochSeconds(directory.int(field + 1).toInt().toLong())
            }
            extra += 4 + length
        }
        val name = directory.copyOfRange(at + ENTRY_BYTES, at + ENTRY_BYTES + nameBytes)
        return Entry(
            decode(name), directory.short(at + 8), directory.short(at + 10), directory.int(at + 16), packed, size, offset,
            modified?.takeIf { it.epochSeconds > 0 },
        )
    }

    /** Most tools write UTF-8, whether or not they say so. */
    private fun decode(name: ByteArray): String = try {
        name.decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        name.joinToString("") { (it.toInt() and 0xff).toChar().toString() }
    }

    private fun dosTime(date: Int, time: Int): Instant? =
        localTime(1980 + (date shr 9), (date shr 5) and 15, date and 31, time shr 11, (time shr 5) and 63, (time and 31) * 2)

    private fun open(entry: Entry): Source {
        if (entry.flags and 1 != 0) throw IOException("The ZIP file is protected by a password")
        val header = read(entry.offset, LOCAL_BYTES)
        if (header.int(0) != LOCAL) throw damaged()
        val start = entry.offset + LOCAL_BYTES + header.short(26) + header.short(28)
        if (start + entry.packedBytes !in start..file.size()) throw damaged()
        val packed = Packed(file.source(start), entry.packedBytes)
        return Checked(
            when (entry.method) {
                STORED -> packed
                DEFLATED -> InflaterSource(packed.buffer(), Inflater(true))
                else -> throw IOException("The ZIP file uses a compression that is not supported")
            },
            entry,
        )
    }

    /** The bytes of one entry as they are in the archive. */
    private inner class Packed(content: Source, private var left: Long) : ForwardingSource(content) {
        override fun read(sink: Buffer, byteCount: Long): Long {
            if (left == 0L) return -1
            val count = super.read(sink, min(byteCount, left))
            if (count < 0) throw damaged()
            left -= count
            return count
        }
    }

    /** Fails if the content is not what was put into the archive. */
    private inner class Checked(content: Source, private val entry: Entry) : ForwardingSource(content) {
        private val sum = crc32()
        private val passing = Buffer()
        private val bytes = ByteArray(8_192)
        private var size = 0L

        override fun read(sink: Buffer, byteCount: Long): Long {
            val count = super.read(passing, byteCount)
            if (count < 0) {
                if (size != entry.sizeBytes || sum.value != entry.checksum) throw damaged()
                return count
            }
            size += count
            // Also stops a small archive that would unpack to something endless.
            if (size > entry.sizeBytes) throw damaged()
            while (!passing.exhausted()) {
                val length = passing.read(bytes)
                sum.update(bytes, length)
                sink.write(bytes, 0, length)
            }
            return count
        }
    }

    private companion object {
        const val LOCAL = 0x04034b50L
        const val ENTRY = 0x02014b50L
        const val END = 0x06054b50L
        const val END_64 = 0x06064b50L
        const val LOCATOR_64 = 0x07064b50L
        const val LOCAL_BYTES = 30
        const val ENTRY_BYTES = 46
        const val END_BYTES = 22
        const val END_64_BYTES = 56
        const val LOCATOR_BYTES = 20
        const val EXTRA_64 = 1
        const val EXTRA_TIME = 0x5455
        const val STORED = 0
        const val DEFLATED = 8
        const val MAX_INT = 0xffffffffL

        /** Room for over a million files. */
        const val MAX_DIRECTORY_BYTES = 256L * 1024 * 1024
    }
}

internal interface Checksum {
    val value: Long

    fun update(bytes: ByteArray, count: Int)
}

/** The checksum ZIP uses. Every system has a fast one. */
internal expect fun crc32(): Checksum

/** Null if there is no such time. */
internal expect fun localTime(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): Instant?
