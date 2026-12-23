@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package app.kuthuri.shared

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.usePinned
import okio.Path
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSURL
import platform.Foundation.create
import platform.UniformTypeIdentifiers.UTType

internal fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }

internal fun NSData.toByteArray(): ByteArray = if (length == 0uL) ByteArray(0) else bytes!!.readBytes(length.toInt())

internal fun typeOf(name: String): String =
    UTType.typeWithFilenameExtension(name.substringAfterLast('.', ""))?.preferredMIMEType ?: "application/octet-stream"

internal fun Path.toUrl(): NSURL = NSURL.fileURLWithPath(toString())

/** Lends an object to a function written in C. */
internal inline fun <T> Any.bridged(use: (CFTypeRef?) -> T): T {
    val reference = CFBridgingRetain(this)
    try {
        return use(reference)
    } finally {
        CFRelease(reference)
    }
}

/** Constants of Apple's C libraries, as they appear in dictionaries. */
internal fun key(constant: CFStringRef?): String = CFBridgingRelease(CFRetain(constant)) as String
