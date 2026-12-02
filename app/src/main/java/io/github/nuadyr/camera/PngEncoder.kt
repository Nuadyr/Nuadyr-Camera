package io.github.nuadyr.camera

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import com.camerakit.api.camera2.ext.DngOrientation
import com.camerakit.api.camera2.ext.ShotPass
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

private const val LOG_TAG = "PngEncoder"

/**
 * The PNG pipeline of a RAW shot: the DNG is decoded by the platform, turned upright, run through [ShotPass] (micro
 * contrast, Poisson shot noise, 8-bit 4:2:2 chroma) and written as a PNG. Only RAW shots take this path; a JPEG shot is
 * saved as the JPEG it is (see [PhotoStore]).
 *
 * The PNG step itself loses nothing: it holds exactly the pixels it was given. Those pixels are the platform's own
 * rendering of the DNG (a plain demosaic and colour conversion, not the camera app's tuned processing) with the pass
 * applied (switch the pass off with [ShotPass.ENABLED]), and the PNG is much larger than a JPEG. Slow (a decode, a turn,
 * the pass, and a compression of the whole frame): call from a background dispatcher.
 */
object PngEncoder {
    /** PNG ignores the quality argument: it is always lossless. */
    private const val PNG_QUALITY_IGNORED = 100

    /** A first guess at the size of a PNG, to size its buffer once: a photo compresses to about this per pixel. */
    private const val SIZE_HINT_BYTES_PER_PIXEL = 2L

    /** The hint never reserves more than this, whatever the frame size. */
    private const val SIZE_HINT_MAX_BYTES = 64L * 1024 * 1024

    private const val BYTES_PER_PIXEL = 4

    /** The decoder is asked for the whole frame first and, if that fails, for every second pixel each way. */
    private const val FULL_SIZE = 1
    private const val HALF_SIZE = 2

    /** A finished PNG, and whether it holds every pixel of the DNG ([fullResolution]) or a half-size version of it. */
    class Png(val bytes: ByteArray, val fullResolution: Boolean)

    /**
     * The upright PNG of [dng] (the bytes of a DNG with its orientation tag set), or null when it cannot be made at
     * all (the caller then keeps the DNG, so a shot is never lost). [dng] comes back as it was given.
     *
     * The turn is done here and not left to the decoder, because whether a platform decoder honours a DNG's tag is not
     * something to rely on (one that ignores it gives a PNG lying on its side). So the tag is read, set to "normal"
     * for the decode, and the pixels are turned by the angle it named; if the tag cannot be set to normal, the
     * decoder is left to apply it and nothing is turned here, so a photo is never turned twice.
     *
     * When the pass cannot run (an unexpected pixel layout) the PNG holds the unprocessed pixels: the shot is kept
     * rather than lost. A failure at full size (for example, out of memory) is retried at half size, which still gives
     * a PNG.
     */
    fun fromDng(dng: ByteArray, shotPass: Boolean = ShotPass.ENABLED): Png? {
        val tag = DngOrientation.read(dng)
        val neutralised = tag != null && tag != DngOrientation.NORMAL &&
            DngOrientation.write(dng, DngOrientation.NORMAL)
        val turnDegrees = if (neutralised && tag != null) DngOrientation.degrees(tag) else 0
        try {
            for (sampleSize in intArrayOf(FULL_SIZE, HALF_SIZE)) {
                val bytes = encode(dng, turnDegrees, sampleSize, shotPass)
                if (bytes != null) return Png(bytes, fullResolution = sampleSize == FULL_SIZE)
                Log.w(LOG_TAG, "No PNG at sample size $sampleSize" + if (sampleSize == FULL_SIZE) ", trying half size" else "")
            }
            return null
        } finally {
            // The DNG may still be saved as it is, with the tag it came with.
            if (neutralised && tag != null) DngOrientation.write(dng, tag)
        }
    }

    private fun encode(dng: ByteArray, turnDegrees: Int, sampleSize: Int, shotPass: Boolean): ByteArray? {
        var bitmap: Bitmap? = null
        try {
            bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(dng))) { decoder, _, _ ->
                // A software bitmap, so it can be compressed; mutable when the pass can write its result back at once
                // (a turned bitmap is a new, mutable one anyway).
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = shotPass && turnDegrees == 0
                if (sampleSize > FULL_SIZE) decoder.setTargetSampleSize(sampleSize)
            }
            bitmap = upright(bitmap, turnDegrees)
            if (shotPass) bitmap = applyShotPass(bitmap)

            val hint = (bitmap.width.toLong() * bitmap.height * SIZE_HINT_BYTES_PER_PIXEL)
                .coerceIn(0L, SIZE_HINT_MAX_BYTES)
            val stream = ByteArrayOutputStream(hint.toInt())
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY_IGNORED, stream)) return null
            return stream.toByteArray()
        } catch (e: Exception) {
            Log.w(LOG_TAG, "The DNG could not be turned into a PNG (sample size $sampleSize)", e)
            return null
        } catch (e: OutOfMemoryError) {
            Log.w(LOG_TAG, "Out of memory while turning the DNG into a PNG (sample size $sampleSize)", e)
            return null
        } finally {
            bitmap?.recycle()
        }
    }

    /** [bitmap] turned clockwise by [degrees] (a multiple of 90): a new bitmap, the old one recycled, or the same one for 0. */
    private fun upright(bitmap: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return bitmap
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, false)
        if (turned !== bitmap) bitmap.recycle()
        return turned
    }

    /**
     * Runs [ShotPass] on the pixels of [bitmap] and returns the bitmap that holds the result (the same one, or an
     * 8-bit mutable copy when the decoder gave another format). The pixels go through as raw bytes in the bitmap's own
     * colour space, so a wide-gamut photo is not squeezed into sRGB. Returns [bitmap] as it was when the pass cannot
     * run. It works on the upright picture, so "horizontal" in the 4:2:2 stage is the photo's own horizontal.
     */
    private fun applyShotPass(bitmap: Bitmap): Bitmap {
        var target = bitmap
        val started = SystemClock.elapsedRealtime()
        if (target.config != Bitmap.Config.ARGB_8888 || !target.isMutable) {
            // A 16-bit decode (a wide-gamut source) is brought to 8 bits, which is what the pass and a PNG hold here;
            // a bitmap that cannot be written to is copied into one that can.
            val eightBit = target.copy(Bitmap.Config.ARGB_8888, true) ?: return bitmap
            target.recycle()
            target = eightBit
        }
        if (target.rowBytes != target.width * BYTES_PER_PIXEL) {
            Log.w(LOG_TAG, "The shot pass was skipped: the bitmap cannot be written back as it is")
            return target
        }

        val pixels = ByteArray(target.width * target.height * BYTES_PER_PIXEL)
        val buffer = ByteBuffer.wrap(pixels)
        target.copyPixelsToBuffer(buffer)

        if (!ShotPass.apply(pixels, target.width, target.height)) {
            Log.w(LOG_TAG, "The shot pass was skipped: it could not run")
            return target
        }
        buffer.rewind()
        target.copyPixelsFromBuffer(buffer)
        Log.i(LOG_TAG, "Shot pass timing: ${SystemClock.elapsedRealtime() - started} ms for ${target.width} x ${target.height}")
        return target
    }
}
