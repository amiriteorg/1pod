package app.onepod.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import app.onepod.core.PictureSize
import app.onepod.core.Pictures
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/** The core's pictures, done with Android's decoders. ImageDecoder turns a picture upright as its EXIF says. */
object AndroidPictures : Pictures {
    override fun size(bytes: ByteArray): PictureSize? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth > 0 && bounds.outHeight > 0) return PictureSize(bounds.outWidth, bounds.outHeight)
        // HEIC and AVIF are read by ImageDecoder only.
        return runCatching {
            var found: PictureSize? = null
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                found = PictureSize(info.size.width, info.size.height)
                decoder.setTargetSize(1, 1)
            }
            found
        }.getOrNull()
    }

    override fun scaledJPEG(bytes: ByteArray, maxPixel: Int, quality: Double): ByteArray? = runCatching {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val longer = max(info.size.width, info.size.height)
            if (longer > maxPixel) {
                val ratio = maxPixel.toDouble() / longer
                decoder.setTargetSize(
                    max(1, (info.size.width * ratio).roundToInt()),
                    max(1, (info.size.height * ratio).roundToInt()),
                )
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val out = ByteArrayOutputStream()
        val written = bitmap.compress(Bitmap.CompressFormat.JPEG, (quality * 100).roundToInt().coerceIn(0, 100), out)
        bitmap.recycle()
        if (written) out.toByteArray() else null
    }.getOrNull()
}
