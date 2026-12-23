package app.kuthuri.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.max

/**
 * Decodes an image, upright and at most about twice [size] wide or high, without writing it anywhere. Returns null
 * for anything that is not an image. [open] is called several times.
 */
fun decodeImage(size: Int, open: () -> InputStream): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open().use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val options = BitmapFactory.Options().apply {
        inSampleSize = 1
        while (max(bounds.outWidth, bounds.outHeight) / (inSampleSize * 2) >= size) inSampleSize *= 2
    }
    val bitmap = open().use { BitmapFactory.decodeStream(it, null, options) } ?: return null
    val exif = try {
        open().use { ExifInterface(it) }
    } catch (_: IOException) {
        return bitmap // Not every image format can carry EXIF.
    }
    if (exif.rotationDegrees == 0 && !exif.isFlipped) return bitmap
    val matrix = Matrix().apply {
        if (exif.isFlipped) postScale(-1f, 1f)
        postRotate(exif.rotationDegrees.toFloat())
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

fun Bitmap.toPreviewJpeg(size: Int = 320): ByteArray {
    val scale = minOf(1f, size.toFloat() / max(width, height))
    val matrix = Matrix().apply { postScale(scale, scale) }
    val small = Bitmap.createBitmap(this, 0, 0, width, height, matrix, true)
    return ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
}
