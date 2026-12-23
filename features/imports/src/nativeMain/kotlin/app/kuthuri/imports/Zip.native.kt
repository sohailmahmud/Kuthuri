@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package app.kuthuri.imports

import kotlin.time.Instant
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.posix.mktime
import platform.posix.tm
import platform.zlib.crc32 as zlibCrc32

internal actual fun crc32(): Checksum = object : Checksum {
    override var value = 0L
        private set

    override fun update(bytes: ByteArray, count: Int) {
        if (count == 0) return
        value = bytes.usePinned { zlibCrc32(value.convert(), it.addressOf(0).reinterpret(), count.convert()) }.toLong()
    }
}

internal actual fun localTime(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): Instant? = memScoped {
    val time = alloc<tm>()
    time.tm_year = year - 1900
    time.tm_mon = month - 1
    time.tm_mday = day
    time.tm_hour = hour
    time.tm_min = minute
    time.tm_sec = second
    time.tm_isdst = -1 // Let the system find out.
    val seconds: Long = mktime(time.ptr).convert()
    // It turns the 31st of June into the 1st of July.
    val exists = time.tm_mon == month - 1 && time.tm_mday == day && hour < 24 && minute < 60 && second < 60
    if (exists) Instant.fromEpochSeconds(seconds) else null
}
