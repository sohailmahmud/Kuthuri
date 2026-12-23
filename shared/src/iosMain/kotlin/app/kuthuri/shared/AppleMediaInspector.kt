@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package app.kuthuri.shared

import app.kuthuri.domain.MediaInfo
import app.kuthuri.transfers.MediaInspector
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.useContents
import okio.FileSystem
import okio.IOException
import okio.Path
import platform.AVFoundation.AVAssetImageGenerator
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.naturalSize
import platform.AVFoundation.preferredTransform
import platform.AVFoundation.tracksWithMediaType
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFURLRef
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextFillRect
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGContextSetRGBFillColor
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeApplyAffineTransform
import platform.CoreGraphics.CGSizeMake
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.timeIntervalSince1970
import platform.ImageIO.CGImageDestinationAddImage
import platform.ImageIO.CGImageDestinationCreateWithURL
import platform.ImageIO.CGImageDestinationFinalize
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateThumbnailAtIndex
import platform.ImageIO.CGImageSourceCreateWithData
import platform.ImageIO.CGImageSourceCreateWithURL
import platform.ImageIO.CGImageSourceRef
import platform.ImageIO.kCGImageDestinationLossyCompressionQuality
import platform.ImageIO.kCGImagePropertyExifDateTimeOriginal
import platform.ImageIO.kCGImagePropertyExifDictionary
import platform.ImageIO.kCGImagePropertyExifOffsetTimeOriginal
import platform.ImageIO.kCGImagePropertyOrientation
import platform.ImageIO.kCGImagePropertyPixelHeight
import platform.ImageIO.kCGImagePropertyPixelWidth
import platform.ImageIO.kCGImageSourceCreateThumbnailFromImageAlways
import platform.ImageIO.kCGImageSourceCreateThumbnailWithTransform
import platform.ImageIO.kCGImageSourceShouldCache
import platform.ImageIO.kCGImageSourceThumbnailMaxPixelSize
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation

/** Location is deliberately not read: it would be stored in the channel in the clear. */
class AppleMediaInspector : MediaInspector {
    override fun inspect(file: Path, mimeType: String, preview: Path): MediaInfo? = autoreleasepool {
        when {
            mimeType.startsWith("image/") -> inspectImage(file, preview)
            mimeType.startsWith("video/") -> inspectVideo(file, preview)
            else -> null
        }
    }

    private fun inspectImage(file: Path, preview: Path): MediaInfo? = file.toUrl().bridged { url ->
        @Suppress("UNCHECKED_CAST")
        val source = CGImageSourceCreateWithURL(url as CFURLRef, null) ?: return null
        try {
            val properties = CFBridgingRelease(CGImageSourceCopyPropertiesAtIndex(source, 0u, null)) as? Map<*, *> ?: return null
            val width = properties.number(key(kCGImagePropertyPixelWidth)) ?: return null
            val height = properties.number(key(kCGImagePropertyPixelHeight)) ?: return null
            smaller(source, PREVIEW_SIZE)?.let {
                writePreview(it, preview)
                CGImageRelease(it)
            }
            // Orientations from 5 on lie on their side.
            val sideways = (properties.number(key(kCGImagePropertyOrientation)) ?: 1) >= 5
            MediaInfo(
                takenAt = (properties[key(kCGImagePropertyExifDictionary)] as? Map<*, *>)?.let(::takenAt),
                width = if (sideways) height else width,
                height = if (sideways) width else height,
            )
        } finally {
            CFRelease(source)
        }
    }

    /** Cameras that do not record their time zone are assumed to share this device's. */
    private fun takenAt(exif: Map<*, *>): Instant? {
        val time = exif[key(kCGImagePropertyExifDateTimeOriginal)] as? String ?: return null
        val offset = exif[key(kCGImagePropertyExifOffsetTimeOriginal)] as? String
        val formatter = NSDateFormatter().apply { locale = NSLocale("en_US_POSIX") }
        fun parse(format: String, text: String): Instant? {
            formatter.dateFormat = format
            return formatter.dateFromString(text)?.let { Instant.fromEpochMilliseconds((it.timeIntervalSince1970 * 1_000).toLong()) }
        }
        return offset?.let { parse("yyyy:MM:dd HH:mm:ssxxx", time + it.trim()) } ?: parse("yyyy:MM:dd HH:mm:ss", time)
    }

    private fun inspectVideo(file: Path, preview: Path): MediaInfo? {
        val asset = AVURLAsset(file.toUrl(), null)
        val track = asset.tracksWithMediaType(AVMediaTypeVideo).firstOrNull() as? AVAssetTrack ?: return null
        val generator = AVAssetImageGenerator(asset).apply {
            appliesPreferredTrackTransform = true
            maximumSize = CGSizeMake(PREVIEW_SIZE.toDouble(), PREVIEW_SIZE.toDouble())
        }
        generator.copyCGImageAtTime(CMTimeMake(0, 1), null, null)?.let {
            writePreview(it, preview)
            CGImageRelease(it)
        }
        val (width, height) = CGSizeApplyAffineTransform(track.naturalSize, track.preferredTransform)
            .useContents { abs(width).toInt() to abs(height).toInt() }
        return MediaInfo(width = width, height = height, duration = CMTimeGetSeconds(asset.duration).takeIf { it.isFinite() }?.seconds)
    }

    private fun writePreview(image: CGImageRef, target: Path) {
        val flat = onWhite(image) ?: return
        val partial = target.parent!! / "${target.name}.part"
        if (writeJpeg(flat, partial)) {
            try {
                FileSystem.SYSTEM.atomicMove(partial, target)
            } catch (_: IOException) {
                // A preview is not worth failing for.
            }
        }
        CGImageRelease(flat)
    }

    private fun writeJpeg(image: CGImageRef, target: Path): Boolean = target.toUrl().bridged { url ->
        "public.jpeg".bridged { type ->
            @Suppress("UNCHECKED_CAST")
            val destination = CGImageDestinationCreateWithURL(url as CFURLRef, type as platform.CoreFoundation.CFStringRef, 1u, null)
                ?: return false
            mapOf<Any?, Any?>(key(kCGImageDestinationLossyCompressionQuality) to 0.8).bridged { options ->
                @Suppress("UNCHECKED_CAST")
                CGImageDestinationAddImage(destination, image, options as CFDictionaryRef)
            }
            CGImageDestinationFinalize(destination).also { CFRelease(destination) }
        }
    }

    private fun Map<*, *>.number(key: String): Int? = (this[key] as? NSNumber)?.intValue

    private companion object {
        /** Telegram's limit for a document's preview. */
        const val PREVIEW_SIZE = 320
    }
}

/** At most [size] pixels in each direction. Null if it is not an image. */
internal fun smallJpeg(image: NSData, size: Int): NSData? = image.bridged { data ->
    @Suppress("UNCHECKED_CAST")
    val source = CGImageSourceCreateWithData(data as CFDataRef, null) ?: return null
    try {
        val small = smaller(source, size) ?: return null
        val flat = onWhite(small)
        CGImageRelease(small)
        flat?.let { UIImageJPEGRepresentation(UIImage.imageWithCGImage(it), 0.8).also { _ -> CGImageRelease(flat) } }
    } finally {
        CFRelease(source)
    }
}

/** Read at a reduced size, so that a 100-megapixel photo is never held in memory whole. */
private fun smaller(source: CGImageSourceRef, size: Int): CGImageRef? {
    val options = mapOf<Any?, Any?>(
        key(kCGImageSourceCreateThumbnailFromImageAlways) to true,
        key(kCGImageSourceCreateThumbnailWithTransform) to true,
        key(kCGImageSourceShouldCache) to false,
        key(kCGImageSourceThumbnailMaxPixelSize) to size,
    )
    return options.bridged { dictionary ->
        @Suppress("UNCHECKED_CAST")
        CGImageSourceCreateThumbnailAtIndex(source, 0u, dictionary as CFDictionaryRef)
    }
}

/** JPEG has no transparency and would show it as black. */
private fun onWhite(image: CGImageRef): CGImageRef? {
    val (width, height) = CGImageGetWidth(image) to CGImageGetHeight(image)
    val space = CGColorSpaceCreateDeviceRGB()
    val context = CGBitmapContextCreate(null, width, height, 8u, 0u, space, CGImageAlphaInfo.kCGImageAlphaNoneSkipLast.value)
    CGColorSpaceRelease(space)
    if (context == null) return null
    val area = CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble())
    CGContextSetRGBFillColor(context, 1.0, 1.0, 1.0, 1.0)
    CGContextFillRect(context, area)
    CGContextDrawImage(context, area, image)
    return CGBitmapContextCreateImage(context).also { CGContextRelease(context) }
}
