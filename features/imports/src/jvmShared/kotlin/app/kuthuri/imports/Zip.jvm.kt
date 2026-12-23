package app.kuthuri.imports

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.CRC32
import kotlin.time.Instant
import kotlin.time.toKotlinInstant
import okio.FileHandle

/** Files the user picks on Android come as a channel, not as a path. Takes over [channel]. */
class ChannelFileHandle(private val channel: FileChannel) : FileHandle(readWrite = false) {
    override fun protectedRead(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int): Int =
        channel.read(ByteBuffer.wrap(array, arrayOffset, byteCount), fileOffset)

    override fun protectedSize(): Long = channel.size()

    override fun protectedClose() = channel.close()

    override fun protectedWrite(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int): Unit = readOnly()

    override fun protectedFlush(): Unit = readOnly()

    override fun protectedResize(size: Long): Unit = readOnly()

    private fun readOnly(): Nothing = throw UnsupportedOperationException("Read-only")
}

internal actual fun crc32(): Checksum = object : Checksum {
    private val sum = CRC32()
    override val value get() = sum.value
    override fun update(bytes: ByteArray, count: Int) = sum.update(bytes, 0, count)
}

internal actual fun localTime(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): Instant? = try {
    LocalDateTime.of(year, month, day, hour, minute, second).atZone(ZoneId.systemDefault()).toInstant().toKotlinInstant()
} catch (_: DateTimeException) {
    null
}
