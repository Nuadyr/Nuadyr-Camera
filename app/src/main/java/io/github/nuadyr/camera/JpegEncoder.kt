package io.github.nuadyr.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.os.SystemClock
import android.util.Log
import com.camerakit.api.camera2.ext.PixelTurn
import com.camerakit.api.camera2.ext.ShotPass
import java.io.File
import java.nio.ByteBuffer

private const val LOG_TAG = "JpegEncoder"

/**
 * The JPEG pipeline of a shot: the camera's JPEG is decoded, turned upright, run through [ShotPass]
 * (micro contrast, Poisson shot noise, 8-bit 4:2:2 chroma) and written as a JPEG again.
 *
 * The camera's own tuned JPEG is kept as the source image. The picture is turned upright first so the pass works on
 * the photo's own horizontal. The EXIF metadata is copied to the output JPEG and the orientation is reset to normal,
 * so the saved file matches the pixels it contains.
 *
 * Slow (a decode, a turn, the pass and a JPEG re-encode): call from a background dispatcher.
 */
object JpegEncoder {
    private const val BYTES_PER_PIXEL = 4
    private const val OPAQUE: Byte = -1
    private const val QUALITY = 95
    private const val MID_GREY = 0.5

    /** A finished JPEG. */
    class Jpeg(val bytes: ByteArray)

    /** The decoded picture as bytes: 4 per pixel (red, green, blue, alpha), no row padding. */
    private class Pixels(val bytes: ByteArray, val width: Int, val height: Int, val hasAlpha: Boolean)

    /**
     * The upright JPEG of [jpeg], or null when it cannot be made at all (the caller then keeps the original JPEG, so a
     * shot is never lost). [jpeg] comes back as it was given.
     */
    fun fromJpeg(jpeg: ByteArray, shotPass: Boolean = ShotPass.ENABLED): Jpeg? {
        try {
            val encoded = encode(jpeg, shotPass) ?: return null
            return Jpeg(encoded)
        } catch (e: Exception) {
            Log.w(LOG_TAG, "The JPEG could not be processed", e)
            return null
        } catch (e: OutOfMemoryError) {
            Log.w(LOG_TAG, "Out of memory while processing the JPEG", e)
            return null
        }
    }

    private fun encode(jpeg: ByteArray, shotPass: Boolean): ByteArray? {
        val sourceFile = File.createTempFile("nuadyr_src_", ".jpg")
        val sourceExif = try {
            sourceFile.writeBytes(jpeg)
            runCatching { ExifInterface(sourceFile.absolutePath) }.getOrNull()
        } finally {
            sourceFile.delete()
        }
        val orientation = sourceExif?.getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        ) ?: ExifInterface.ORIENTATION_NORMAL
        val turnDegrees = orientationDegrees(orientation)

        val decoded = decode(jpeg) ?: return null
        val turned = PixelTurn.clockwise(decoded.bytes, decoded.width, decoded.height, turnDegrees)
        val pixels = turned.pixels
        if (shotPass) applyShotPass(pixels, turned.width, turned.height)

        val output = File.createTempFile("nuadyr_", ".jpg")
        try {
            val bitmap = Bitmap.createBitmap(turned.width, turned.height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
                output.outputStream().use { stream ->
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, stream)) return null
                }
            } finally {
                bitmap.recycle()
            }

            if (sourceExif != null && !copyExif(sourceExif, output, turned.width, turned.height)) {
                Log.w(LOG_TAG, "The JPEG metadata could not be copied in full")
            }
            return output.readBytes()
        } finally {
            output.delete()
        }
    }

    /**
     * Decodes [jpeg] and reads the picture out of the decoder's bitmap into bytes; the bitmap is released before this
     * returns. The decoder is asked for a software bitmap and for colours that are not premultiplied, so the bytes are
     * the picture's own. Null when the bitmap cannot be read.
     */
    private fun decode(jpeg: ByteArray): Pixels? {
        var bitmap: Bitmap? = null
        try {
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPremultiplied = false
            }
            bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options) ?: return null
            if (bitmap.config != Bitmap.Config.ARGB_8888) {
                val eightBit = bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
                bitmap.recycle()
                bitmap = eightBit
            }
            val width = bitmap.width
            val height = bitmap.height
            val raw = ByteArray(bitmap.byteCount)
            bitmap.copyPixelsToBuffer(ByteBuffer.wrap(raw))
            val rowBytes = bitmap.rowBytes
            val packed = if (rowBytes == width * BYTES_PER_PIXEL) {
                raw
            } else {
                for (y in 1 until height) {
                    raw.copyInto(raw, y * width * BYTES_PER_PIXEL, y * rowBytes, y * rowBytes + width * BYTES_PER_PIXEL)
                }
                raw.copyOf(width * height * BYTES_PER_PIXEL)
            }
            return Pixels(packed, width, height, hasAlpha = bitmap.hasAlpha() && !allOpaque(packed))
        } finally {
            bitmap?.recycle()
        }
    }

    /** Whether every alpha byte of [pixels] is 255, so JPEG can ignore alpha without changing the visible picture. */
    private fun allOpaque(pixels: ByteArray): Boolean {
        var at = BYTES_PER_PIXEL - 1
        while (at < pixels.size) {
            if (pixels[at] != OPAQUE) return false
            at += BYTES_PER_PIXEL
        }
        return true
    }

    /**
     * Runs [ShotPass] on [pixels] ([width] x [height], 4 bytes each) in place. The pixels are left as they were when
     * the pass cannot run. It works on the upright picture, so "horizontal" in the 4:2:2 stage is the photo's own
     * horizontal.
     */
    private fun applyShotPass(pixels: ByteArray, width: Int, height: Int) {
        val started = SystemClock.elapsedRealtime()
        if (!ShotPass.apply(pixels, width, height)) {
            Log.w(LOG_TAG, "The shot pass was skipped: it could not run")
            return
        }
        Log.i(LOG_TAG, "Shot pass timing: ${SystemClock.elapsedRealtime() - started} ms for $width x $height")
    }

    private fun orientationDegrees(orientation: Int): Int = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270 -> 270
        else -> 0
    }

    /**
     * Copies the source JPEG metadata to [output], preserving all standard EXIF tags we can read and then forcing the
     * image to be upright. Returns false when the metadata could not be written back.
     */
    private fun copyExif(source: ExifInterface, output: File, width: Int, height: Int): Boolean {
        return try {
            val dest = ExifInterface(output.absolutePath)
            for (tag in exifTags) {
                if (tag == ExifInterface.TAG_ORIENTATION) continue
                val value = source.getAttribute(tag) ?: continue
                dest.setAttribute(tag, value)
            }
            dest.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            setDimension(dest, ExifInterface.TAG_IMAGE_WIDTH, width)
            setDimension(dest, ExifInterface.TAG_IMAGE_LENGTH, height)
            setDimension(dest, ExifInterface.TAG_PIXEL_X_DIMENSION, width)
            setDimension(dest, ExifInterface.TAG_PIXEL_Y_DIMENSION, height)
            dest.saveAttributes()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun setDimension(exif: ExifInterface, tag: String, value: Int) {
        exif.setAttribute(tag, value.toString())
    }

    private val exifTags: Array<String> by lazy {
        ExifInterface::class.java.fields
            .asSequence()
            .filter { it.name.startsWith("TAG_") && it.type == String::class.java }
            .mapNotNull { runCatching { it.get(null) as? String }.getOrNull() }
            .distinct()
            .toList()
            .toTypedArray()
    }
}
