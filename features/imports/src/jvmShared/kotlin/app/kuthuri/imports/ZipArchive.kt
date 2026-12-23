package app.kuthuri.imports

import app.kuthuri.transfers.SourceFile
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import kotlin.math.min
import kotlin.time.Instant
import kotlin.time.toKotlinInstant
import okio.source

/**
 * Reads files straight out of a ZIP, without unpacking it to the device first. Takes over [channel].
 *
 * Android's own ZipFile needs a path, which files the user picks do not have. Its stream reader would have to go
 * through the whole archive for every file. Handles what exports use: plain or deflated files, of any size.
 *
 * @throws IOException if it is not a ZIP, or is incomplete.
 */
class ZipArchive(private val channel: FileChannel, private val typeOf: (name: String) -> String) : Closeable {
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
        channel.close()
        throw e
    } catch (_: RuntimeException) {
        channel.close() // Lengths in a damaged directory led outside it.
        throw damaged()
    }

    /** [keyPrefix] tells the archives of one import apart. */
    fun files(keyPrefix: String): List<SourceFile> = entries.filter { !it.name.endsWith('/') }.mapNotNull { entry ->
        // Names are only ever used in the library, but should not look like paths there either.
        val path = entry.name.split('/', '\\').filter { it.isNotBlank() && it != "." && it != ".." }
        val name = path.lastOrNull() ?: return@mapNotNull null
        SourceFile(
            keyPrefix + entry.name, path.dropLast(1), name, typeOf(name), entry.sizeBytes, entry.modifiedAt,
        ) { open(entry).source() }
    }

    override fun close() = channel.close()

    private fun damaged() = IOException("The ZIP file is damaged")

    private fun read(position: Long, length: Int): ByteBuffer {
        if (position < 0 || position + length > channel.size()) throw damaged()
        val buffer = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
        while (buffer.hasRemaining()) if (channel.read(buffer, position + buffer.position()) < 0) throw damaged()
        buffer.flip()
        return buffer
    }

    private fun ByteBuffer.short(at: Int) = getShort(at).toInt() and 0xffff

    private fun ByteBuffer.int(at: Int) = getInt(at).toLong() and 0xffffffffL

    private fun readDirectory(): List<Entry> {
        // The end record is followed by a comment of up to 65,535 bytes.
        val tailBytes = min(channel.size(), 65_535L + END_BYTES).toInt()
        val tailStart = channel.size() - tailBytes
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
                    val large = read(place.getLong(8), END_64_BYTES)
                    if (large.int(0) != END_64) throw damaged()
                    count = large.getLong(32)
                    size = large.getLong(40)
                    offset = large.getLong(48)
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

    private fun readEntry(directory: ByteBuffer, at: Int, nameBytes: Int, extraBytes: Int): Entry {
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
                fun next() = directory.getLong(field).also { field += 8 }
                if (size == MAX_INT) size = next()
                if (packed == MAX_INT) packed = next()
                if (offset == MAX_INT) offset = next()
            } else if (type == EXTRA_TIME && length >= 5 && directory.get(field).toInt() and 1 != 0) {
                // Unlike the main field, this one does not depend on a time zone.
                modified = Instant.fromEpochSeconds(directory.getInt(field + 1).toLong())
            }
            extra += 4 + length
        }
        val name = ByteArray(nameBytes).also { bytes -> for (i in bytes.indices) bytes[i] = directory.get(at + ENTRY_BYTES + i) }
        return Entry(
            decode(name), directory.short(at + 8), directory.short(at + 10), directory.int(at + 16), packed, size, offset,
            modified?.takeIf { it.epochSeconds > 0 },
        )
    }

    /** Most tools write UTF-8, whether or not they say so. */
    private fun decode(name: ByteArray): String = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(name)).toString()
    } catch (_: CharacterCodingException) {
        String(name, Charsets.ISO_8859_1)
    }

    private fun dosTime(date: Int, time: Int): Instant? = try {
        LocalDateTime.of(1980 + (date shr 9), (date shr 5) and 15, date and 31, time shr 11, (time shr 5) and 63, (time and 31) * 2)
            .atZone(ZoneId.systemDefault()).toInstant().toKotlinInstant()
    } catch (_: DateTimeException) {
        null
    }

    private fun open(entry: Entry): InputStream {
        if (entry.flags and 1 != 0) throw IOException("The ZIP file is protected by a password")
        val header = read(entry.offset, LOCAL_BYTES)
        if (header.int(0) != LOCAL) throw damaged()
        val start = entry.offset + LOCAL_BYTES + header.short(26) + header.short(28)
        val packed = Packed(start, start + entry.packedBytes)
        return Checked(
            when (entry.method) {
                STORED -> packed
                DEFLATED -> Inflating(packed)
                else -> throw IOException("The ZIP file uses a compression that is not supported")
            },
            entry,
        )
    }

    /** The bytes of one entry as they are in the archive. */
    private inner class Packed(private var position: Long, private val end: Long) : InputStream() {
        override fun read(): Int = readOne()

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (position >= end) return -1
            val count = channel.read(ByteBuffer.wrap(buffer, offset, min(length.toLong(), end - position).toInt()), position)
            if (count < 0) throw damaged()
            position += count
            return count
        }
    }

    private class Inflating(packed: InputStream) : InflaterInputStream(packed, Inflater(true), 65_536) {
        override fun close() {
            super.close()
            inf.end()
        }
    }

    /** Fails if the content is not what was put into the archive. */
    private inner class Checked(private val content: InputStream, private val entry: Entry) : InputStream() {
        private val sum = CRC32()
        private var size = 0L

        override fun read(): Int = readOne()

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = content.read(buffer, offset, length)
            if (count > 0) {
                sum.update(buffer, offset, count)
                size += count
                // Also stops a small archive that would unpack to something endless.
                if (size > entry.sizeBytes) throw damaged()
            } else if (count < 0 && (size != entry.sizeBytes || sum.value != entry.checksum)) {
                throw damaged()
            }
            return count
        }

        override fun close() = content.close()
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

        fun InputStream.readOne(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
        }
    }
}
