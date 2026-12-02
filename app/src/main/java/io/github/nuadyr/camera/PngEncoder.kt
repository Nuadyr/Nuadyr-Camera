package io.github.nuadyr.camera

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.SystemClock
import android.util.Log
import com.camerakit.api.camera2.ext.ShotPass
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

private const val LOG_TAG = "PngEncoder"

/**
 * The PNG pipeline of a RAW shot: the saved DNG is decoded by the platform, run through [ShotPass] (micro contrast,
 * Poisson shot noise, 8-bit 4:2:2 chroma) and written as a PNG. Only RAW shots take this path; a JPEG shot is saved as
 * the JPEG it is (see [PhotoStore]).
 *
 * The PNG step itself loses nothing: it holds exactly the pixels it was given. Those pixels are the platform's own
 * rendering of the DNG (a plain demosaic and colour conversion, not the camera app's tuned processing) with the pass
 * applied (switch the pass off with [ShotPass.ENABLED]), and the PNG is much larger than a JPEG. Slow (a decode, the
 * pass, and a compression of the whole frame): call from a background dispatcher.
 */
object PngEncoder {
    /** PNG ignores the quality argument: it is always lossless. */
    private const val PNG_QUALITY_IGNORED = 100

    /** A first guess at the size of a PNG, to size its buffer once: a photo compresses to about this per pixel. */
    private const val SIZE_HINT_BYTES_PER_PIXEL = 2L

    /** The hint never reserves more than this, whatever the frame size. */
    private const val SIZE_HINT_MAX_BYTES = 64L * 1024 * 1024

    private const val BYTES_PER_PIXEL = 4

    /**
     * The PNG of [image] (the bytes of a DNG), upright, or null when it cannot be made (the caller then keeps the DNG,
     * so a shot is never lost). The decoder applies the file's own orientation tag, so a shot that is turned by its tag
     * comes out turned.
     * When the pass cannot run (an unexpected pixel layout) the PNG holds the unprocessed pixels: the shot is kept
     * rather than lost. Memory is not economised for the pass; running out of it ends like any other failure here, with
     * null and the caller keeping the DNG.
     */
    fun fromImage(image: ByteArray, shotPass: Boolean = ShotPass.ENABLED): ByteArray? {
        var decoded: Bitmap? = null
        try {
            decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(image))) { decoder, _, _ ->
                // A software bitmap, so it can be compressed; mutable, so the pass can write its result back.
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = shotPass
            }
            if (shotPass) decoded = applyShotPass(decoded)

            val hint = (decoded.width.toLong() * decoded.height * SIZE_HINT_BYTES_PER_PIXEL)
                .coerceIn(0L, SIZE_HINT_MAX_BYTES)
            val stream = ByteArrayOutputStream(hint.toInt())
            if (!decoded.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY_IGNORED, stream)) return null
            return stream.toByteArray()
        } catch (e: Exception) {
            Log.w(LOG_TAG, "The DNG could not be turned into a PNG", e)
            return null
        } catch (e: OutOfMemoryError) {
            Log.w(LOG_TAG, "Out of memory while turning the DNG into a PNG", e)
            return null
        } finally {
            decoded?.recycle()
        }
    }

    /**
     * Runs [ShotPass] on the pixels of [bitmap] and returns the bitmap that holds the result (the same one, or an
     * 8-bit copy when the decoder gave another format). The pixels go through as raw bytes in the bitmap's own colour
     * space, so a wide-gamut photo is not squeezed into sRGB. Returns [bitmap] as it was when the pass cannot run.
     */
    private fun applyShotPass(bitmap: Bitmap): Bitmap {
        var target = bitmap
        val started = SystemClock.elapsedRealtime()
        if (target.config != Bitmap.Config.ARGB_8888) {
            // A 16-bit decode (a wide-gamut source) is brought to 8 bits, which is what the pass and a PNG hold here.
            val eightBit = target.copy(Bitmap.Config.ARGB_8888, true) ?: return bitmap
            target.recycle()
            target = eightBit
        }
        if (!target.isMutable || target.rowBytes != target.width * BYTES_PER_PIXEL) {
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
