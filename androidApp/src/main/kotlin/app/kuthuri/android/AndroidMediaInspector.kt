package app.kuthuri.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import app.kuthuri.domain.MediaInfo
import app.kuthuri.transfers.MediaInspector
import java.io.File
import java.io.IOException
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.max
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlin.time.toKotlinInstant
import okio.Path

/** Location is deliberately not read: it would be stored in the channel in the clear. */
class AndroidMediaInspector : MediaInspector {
    override fun inspect(file: Path, mimeType: String, preview: Path): MediaInfo? = try {
        when {
            mimeType.startsWith("image/") -> inspectImage(file.toFile(), preview.toFile())
            mimeType.startsWith("video/") -> inspectVideo(file.toFile(), preview.toFile())
            else -> null
        }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null // MediaMetadataRetriever reports damaged files with assorted unchecked exceptions.
    } catch (_: OutOfMemoryError) {
        null // A crash here would come back each time the same backup runs.
    }

    private fun inspectImage(file: File, preview: File): MediaInfo? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        // Not every image format can carry EXIF.
        val exif = try {
            ExifInterface(file)
        } catch (_: IOException) {
            null
        }
        val rotation = exif?.rotationDegrees ?: 0
        val options = BitmapFactory.Options().apply {
            // Halving while decoding keeps a 100-megapixel photo from being held in memory whole.
            inSampleSize = 1
            while (max(bounds.outWidth, bounds.outHeight) / (inSampleSize * 2) >= PREVIEW_SIZE) inSampleSize *= 2
        }
        BitmapFactory.decodeFile(file.path, options)?.let { writePreview(it, rotation, exif?.isFlipped == true, preview) }
        val sideways = rotation % 180 != 0
        return MediaInfo(
            takenAt = exif?.let(::takenAt),
            width = if (sideways) bounds.outHeight else bounds.outWidth,
            height = if (sideways) bounds.outWidth else bounds.outHeight,
        )
    }

    /** Cameras that do not record their time zone are assumed to share this device's. */
    private fun takenAt(exif: ExifInterface): Instant? {
        val text = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: return null
        return try {
            val zone = exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)?.let { ZoneOffset.of(it.trim()) }
            LocalDateTime.parse(text, EXIF_TIME).atZone(zone ?: ZoneId.systemDefault()).toInstant().toKotlinInstant()
        } catch (_: DateTimeException) {
            null
        }
    }

    private fun inspectVideo(file: File, preview: File): MediaInfo {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.path)
            fun number(key: Int) = retriever.extractMetadata(key)?.toLongOrNull()
            firstFrame(retriever)?.let { writePreview(it, 0, false, preview) }
            val sideways = (number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: 0) % 180 != 0L
            val width = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt()
            val height = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt()
            return MediaInfo(
                width = if (sideways) height else width,
                height = if (sideways) width else height,
                duration = number(MediaMetadataRetriever.METADATA_KEY_DURATION)?.milliseconds,
            )
        } finally {
            retriever.release()
        }
    }

    /** One frame of an 8K video takes over 100 MB at full size. */
    private fun firstFrame(retriever: MediaMetadataRetriever): Bitmap? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, PREVIEW_SIZE, PREVIEW_SIZE)
        } else {
            retriever.getFrameAtTime(-1)
        }

    private fun writePreview(source: Bitmap, rotation: Int, flipped: Boolean, target: File) {
        val scale = minOf(1f, PREVIEW_SIZE.toFloat() / max(source.width, source.height))
        val matrix = Matrix().apply {
            postScale(if (flipped) -scale else scale, scale)
            postRotate(rotation.toFloat())
        }
        val scaled = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        // JPEG has no transparency, and would show it as black.
        val flat = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888)
        Canvas(flat).apply {
            drawColor(Color.WHITE)
            drawBitmap(scaled, 0f, 0f, null)
        }
        val partial = File(target.path + ".part")
        partial.outputStream().use { flat.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        if (!partial.renameTo(target)) partial.delete()
    }

    private companion object {
        /** Telegram's limit for a document's preview. */
        const val PREVIEW_SIZE = 320
        val EXIF_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")
    }
}
