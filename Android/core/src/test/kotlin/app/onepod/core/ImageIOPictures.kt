package app.onepod.core

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.max
import kotlin.math.roundToInt

// New on Android: pictures for the tests, through javax.imageio, in place of what the app
// installs on the phone. It reads JPEG, PNG, GIF, BMP and TIFF, and does not turn a picture by
// its EXIF orientation.

object ImageIOPictures : Pictures {
    override fun size(bytes: ByteArray): PictureSize? = try {
        ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { stream ->
            val readers = ImageIO.getImageReaders(stream)
            if (!readers.hasNext()) return null
            val reader = readers.next()
            try {
                reader.input = stream
                PictureSize(reader.getWidth(0), reader.getHeight(0))
            } finally {
                reader.dispose()
            }
        }
    } catch (_: Exception) {
        null
    }

    override fun scaledJPEG(bytes: ByteArray, maxPixel: Int, quality: Double): ByteArray? = try {
        val image = ImageIO.read(ByteArrayInputStream(bytes))
        if (image == null) {
            null
        } else {
            val scale = minOf(1.0, maxPixel.toDouble() / max(image.width, image.height))
            val width = max(1, (image.width * scale).roundToInt())
            val height = max(1, (image.height * scale).roundToInt())
            val out = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
            val graphics = out.createGraphics()
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            graphics.drawImage(image, 0, 0, width, height, null)
            graphics.dispose()
            val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
            val buffer = ByteArrayOutputStream()
            try {
                ImageIO.createImageOutputStream(buffer).use { stream ->
                    writer.output = stream
                    val parameters = writer.defaultWriteParam
                    parameters.compressionMode = ImageWriteParam.MODE_EXPLICIT
                    parameters.compressionQuality = quality.toFloat()
                    writer.write(null, IIOImage(out, null, null), parameters)
                }
            } finally {
                writer.dispose()
            }
            buffer.toByteArray()
        }
    } catch (_: Exception) {
        null
    }
}

/** Gives `shrunkCover` pictures to work with, as the app does when it starts. */
fun installImageIOPictures() { Pictures.installed = ImageIOPictures }
