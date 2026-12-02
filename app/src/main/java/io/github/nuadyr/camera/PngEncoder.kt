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
 * Turns the camera's JPEG into a PNG, on the way running every shot through [ShotPass] (micro contrast, Poisson shot
 * noise, 8-bit 4:2:2 chroma). It works on the bytes of any shot, so it does not matter which lens took the photo,
 * whether that lens can deliver RAW, or whether the shot came from a single still or the low light assist: every one
 * of them ends as the same JPEG bytes and takes the same path from here.
 *
 * The PNG step itself loses nothing: it holds exactly the pixels it was given. Those pixels are the JPEG's decoded
 * pixels with the pass applied, so the saved photo is no longer the camera's picture untouched (switch the pass off
 * with [ShotPass.ENABLED]). The pass cannot bring back detail the JPEG already dropped, and the PNG is much larger than
 * the JPEG. Slow (a decode, the pass, and a compression of the whole frame): call from a background dispatcher.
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
     * The PNG of [jpeg], upright, or null when it cannot be made (the caller then keeps the JPEG, so a photo is never
     * lost). The decoder applies the JPEG's own orientation tag, so a photo that is turned by its tag comes out turned.
     * When the pass cannot run (an unexpected pixel layout) the PNG holds the unprocessed pixels: the shot is kept
     * rather than lost. Memory is not economised for the pass; running out of it ends like any other failure here, with
     * null and the caller saving the JPEG.
     */
    fun fromJpeg(jpeg: ByteArray, shotPass: Boolean = ShotPass.ENABLED): ByteArray? {
        var decoded: Bitmap? = null
        try {
            decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(jpeg))) { decoder, _, _ ->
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
            Log.w(LOG_TAG, "The JPEG could not be turned into a PNG", e)
            return null
        } catch (e: OutOfMemoryError) {
            Log.w(LOG_TAG, "Out of memory while turning the JPEG into a PNG", e)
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
