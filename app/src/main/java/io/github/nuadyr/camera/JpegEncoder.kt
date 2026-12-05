package io.github.nuadyr.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Rect
import android.media.ExifInterface
import android.os.SystemClock
import android.util.Log
import com.camerakit.api.camera2.ext.PixelTurn
import com.camerakit.api.camera2.ext.ShotPass
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

private const val LOG_TAG = "JpegEncoder"

/**
 * The JPEG pipeline of a shot: the camera's JPEG is decoded, turned upright, run through [ShotPass]
 * (automatic denoise, micro contrast, 8-bit 4:2:2 chroma) and written as a JPEG again.
 *
 * The camera's own tuned JPEG is kept as the source image. The picture is turned upright first so the pass works on
 * the photo's own horizontal. The EXIF metadata is copied to the output JPEG and the orientation is reset to normal,
 * so the saved file matches the pixels it contains.
 *
 * Slow (a decode, a turn, the pass and a JPEG re-encode): call from a background dispatcher.
 */
object JpegEncoder {
    private const val BYTES_PER_PIXEL = 4
    private const val QUALITY = 95
    private const val MID_GREY = 0.5

    /** What the EXIF ISO reads as when the JPEG has none. */
    private const val NO_ISO = 0

    /**
     * Up to this many pixels the picture is decoded, turned and passed as one piece (a 12 MP photo). Above it (a 50 MP
     * HQ photo) it is done in strips, because the whole picture plus the pass's float planes would need over a gigabyte.
     */
    private const val WHOLE_PICTURE_PIXELS = 24_000_000L

    /**
     * Rows of the upright picture a strip finishes. Every strip is a region decode that reads the JPEG's compressed
     * data from the top, so fewer, taller strips cost less decoding. A strip of a 50 MP photo is about 35 MB of bytes,
     * and the next one is decoded while this one is processed, so about 170 MB of heap at the peak.
     */
    private const val STRIP_ROWS = 1024

    /** The longest the decoder thread is waited for when a strip fails, before the decoder is released. */
    private const val DECODER_STOP_SECONDS = 10L

    /**
     * Rows read above and below a strip, so the denoise and then the micro contrast at its edges see the same
     * neighbours as in one piece (the contrast reads denoised pixels, so the two radii add up).
     */
    private const val STRIP_HALO_ROWS = ShotPass.DENOISE_RADIUS + ShotPass.MICRO_CONTRAST_RADIUS

    /** A finished JPEG. */
    class Jpeg(val bytes: ByteArray)

    /** The decoded picture as bytes: 4 per pixel (red, green, blue, alpha), no row padding. */
    private class Pixels(val bytes: ByteArray, val width: Int, val height: Int)

    /**
     * The upright JPEG of [jpeg], or null when it cannot be made at all (the caller then keeps the original JPEG, so a
     * shot is never lost). [jpeg] comes back as it was given.
     */
    fun fromJpeg(jpeg: ByteArray, shotPass: Boolean = ShotPass.ENABLED, lowestIso: Int = 0): Jpeg? {
        try {
            val encoded = encode(jpeg, shotPass, lowestIso) ?: return null
            return Jpeg(encoded)
        } catch (e: Exception) {
            Log.w(LOG_TAG, "The JPEG could not be processed", e)
            return null
        } catch (e: OutOfMemoryError) {
            Log.w(LOG_TAG, "Out of memory while processing the JPEG", e)
            return null
        }
    }

    private fun encode(jpeg: ByteArray, shotPass: Boolean, lowestIso: Int): ByteArray? {
        // The metadata is read from memory: it is only read, so no temporary file of the whole JPEG is needed.
        val sourceExif = runCatching { ExifInterface(ByteArrayInputStream(jpeg)) }.getOrNull()
        val orientation = sourceExif?.getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        ) ?: ExifInterface.ORIENTATION_NORMAL
        val turnDegrees = orientationDegrees(orientation)
        // The ISO the camera (or the ISO patch) wrote into the JPEG; with the lens's lowest ISO it is the shot's gain.
        val iso = sourceExif?.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, NO_ISO) ?: NO_ISO
        val isoGain = ShotPass.isoGain(iso, lowestIso)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val bitmap = (if (bounds.outWidth.toLong() * bounds.outHeight <= WHOLE_PICTURE_PIXELS) {
            wholeBitmap(jpeg, turnDegrees, shotPass, isoGain, iso)
        } else {
            Log.i(LOG_TAG, "A ${bounds.outWidth} x ${bounds.outHeight} photo is processed in strips of $STRIP_ROWS rows")
            stripBitmap(jpeg, bounds.outWidth, bounds.outHeight, turnDegrees, shotPass, isoGain)
        }) ?: return null

        val output = File.createTempFile("nuadyr_", ".jpg")
        try {
            val width = bitmap.width
            val height = bitmap.height
            try {
                output.outputStream().use { stream ->
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, stream)) return null
                }
            } finally {
                bitmap.recycle()
            }

            if (sourceExif != null && !copyExif(sourceExif, output, width, height)) {
                Log.w(LOG_TAG, "The JPEG metadata could not be copied in full")
            }
            return output.readBytes()
        } finally {
            output.delete()
        }
    }

    /** The upright, passed picture, decoded and processed as one piece. The caller recycles the bitmap. */
    private fun wholeBitmap(jpeg: ByteArray, turnDegrees: Int, shotPass: Boolean, isoGain: Float?, iso: Int): Bitmap? {
        val decoded = decode(jpeg) ?: return null
        val turned = PixelTurn.clockwise(decoded.bytes, decoded.width, decoded.height, turnDegrees)
        val pixels = turned.pixels
        if (shotPass) applyShotPass(pixels, turned.width, turned.height, isoGain, iso)
        val bitmap = Bitmap.createBitmap(turned.width, turned.height, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
        return bitmap
    }

    /**
     * The upright, passed picture of a photo too large to hold in one piece. The output bitmap is the only whole-picture
     * allocation (native memory, 4 bytes a pixel). The photo is read, turned and passed [STRIP_ROWS] rows of the upright
     * picture at a time, with [STRIP_HALO_ROWS] more above and below that are read but not kept, so the micro contrast
     * at a strip's edge sees the same neighbours it would in one piece. The chroma stage only looks at its own row,
     * so the result is the pass of the whole picture. The noise level is measured once, on the first strip with enough
     * unclipped pixels, and shared by all strips (stabilised noise is the same all over a picture), so no two strips
     * are denoised by different amounts. The caller recycles the bitmap; null when a strip could not be made.
     */
    private fun stripBitmap(jpeg: ByteArray, sourceWidth: Int, sourceHeight: Int, turnDegrees: Int, shotPass: Boolean, isoGain: Float?): Bitmap? {
        val quarterTurn = turnDegrees == 90 || turnDegrees == 270
        val width = if (quarterTurn) sourceHeight else sourceWidth
        val height = if (quarterTurn) sourceWidth else sourceHeight
        val decoder = BitmapRegionDecoder.newInstance(jpeg, 0, jpeg.size) ?: return null
        val picture = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        // The next strip is read on this thread while the current one is turned and passed. One thread, so the decoder
        // is never used by two at once.
        val reader = Executors.newSingleThreadExecutor()
        try {
            val canvas = Canvas(picture)
            val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            var noiseSigma: Float? = null
            val strips = (height + STRIP_ROWS - 1) / STRIP_ROWS

            fun read(strip: Int): Future<ByteArray> = reader.submit<ByteArray> {
                val top = maxOf(0, strip * STRIP_ROWS - STRIP_HALO_ROWS)
                val bottom = minOf(height, (strip + 1) * STRIP_ROWS + STRIP_HALO_ROWS)
                val region = decoder.decodeRegion(sourceRegion(top, bottom, sourceWidth, sourceHeight, turnDegrees), options)
                    ?: throw IllegalStateException("The photo's strip could not be decoded")
                try {
                    packedBytes(region)
                } finally {
                    region.recycle()
                }
            }

            var pending = read(0)
            for (strip in 0 until strips) {
                val first = strip * STRIP_ROWS
                val last = minOf(height, first + STRIP_ROWS)
                val top = maxOf(0, first - STRIP_HALO_ROWS)
                val bottom = minOf(height, last + STRIP_HALO_ROWS)
                val rows = bottom - top
                val bytes = try {
                    pending.get()
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
                if (strip + 1 < strips) pending = read(strip + 1)

                val turned = PixelTurn.clockwise(bytes, if (quarterTurn) rows else width, if (quarterTurn) width else rows, turnDegrees)
                check(turned.width == width && turned.height == rows) { "The photo's strip came out the wrong size" }
                if (shotPass) {
                    if (noiseSigma == null) noiseSigma = ShotPass.estimateNoise(turned.pixels, width, rows)
                    ShotPass.apply(turned.pixels, width, rows, ShotPass.Options(noiseSigma = noiseSigma, isoGain = isoGain))
                }

                val kept = Bitmap.createBitmap(width, last - first, Bitmap.Config.ARGB_8888)
                try {
                    val offset = (first - top) * width * BYTES_PER_PIXEL
                    kept.copyPixelsFromBuffer(ByteBuffer.wrap(turned.pixels, offset, (last - first) * width * BYTES_PER_PIXEL))
                    canvas.drawBitmap(kept, 0f, first.toFloat(), null)
                } finally {
                    kept.recycle()
                }
            }
            return picture
        } catch (t: Throwable) {
            picture.recycle()
            throw t
        } finally {
            // A strip still being read must end before the decoder is released.
            reader.shutdownNow()
            reader.awaitTermination(DECODER_STOP_SECONDS, TimeUnit.SECONDS)
            decoder.recycle()
        }
    }

    /**
     * The part of the source photo that becomes rows [top] until [bottom] of the upright picture. A quarter turn
     * makes upright rows out of source columns, and a half turn counts the source rows from the bottom.
     */
    private fun sourceRegion(top: Int, bottom: Int, sourceWidth: Int, sourceHeight: Int, turnDegrees: Int): Rect = when (turnDegrees) {
        90 -> Rect(top, 0, bottom, sourceHeight)
        180 -> Rect(0, sourceHeight - bottom, sourceWidth, sourceHeight - top)
        270 -> Rect(sourceWidth - bottom, 0, sourceWidth - top, sourceHeight)
        else -> Rect(0, top, sourceWidth, bottom)
    }

    /** [bitmap]'s pixels as 4 bytes each (red, green, blue, alpha), no row padding. The bitmap is left as it was. */
    private fun packedBytes(bitmap: Bitmap): ByteArray {
        val raw = ByteArray(bitmap.byteCount)
        bitmap.copyPixelsToBuffer(ByteBuffer.wrap(raw))
        val width = bitmap.width
        val rowBytes = bitmap.rowBytes
        if (rowBytes == width * BYTES_PER_PIXEL) return raw
        for (y in 1 until bitmap.height) {
            raw.copyInto(raw, y * width * BYTES_PER_PIXEL, y * rowBytes, y * rowBytes + width * BYTES_PER_PIXEL)
        }
        return raw.copyOf(bitmap.height * width * BYTES_PER_PIXEL)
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
            return Pixels(packed, width, height)
        } finally {
            bitmap?.recycle()
        }
    }

    /**
     * Runs [ShotPass] on [pixels] ([width] x [height], 4 bytes each) in place. The pixels are left as they were when
     * the pass cannot run. It works on the upright picture, so "horizontal" in the 4:2:2 stage is the photo's own
     * horizontal.
     */
    private fun applyShotPass(pixels: ByteArray, width: Int, height: Int, isoGain: Float?, iso: Int) {
        val started = SystemClock.elapsedRealtime()
        if (!ShotPass.apply(pixels, width, height, ShotPass.Options(isoGain = isoGain))) {
            Log.w(LOG_TAG, "The shot pass was skipped: it could not run")
            return
        }
        Log.i(LOG_TAG, "Shot pass timing: ${SystemClock.elapsedRealtime() - started} ms for $width x $height, " +
                "iso $iso, gain ${isoGain ?: "unknown"}, measured noise level ${ShotPass.lastNoiseSigma ?: "none"}, " +
                "iso noise level ${ShotPass.lastIsoSigma ?: "none"}, denoised at ${ShotPass.lastUsedSigma ?: "none"}")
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
