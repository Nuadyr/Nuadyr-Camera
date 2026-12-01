package io.github.nuadyr.camera

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Log
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

private const val LOG_TAG = "PngEncoder"

/**
 * Turns the camera's JPEG into a lossless PNG. It works on the bytes of any shot, so it does not matter which lens took
 * the photo, whether that lens can deliver RAW, or whether the shot came from the regular session, an extension or the
 * low light assist: every one of them ends as the same JPEG bytes.
 *
 * The PNG holds exactly the pixels the JPEG decodes to, so the PNG step itself loses nothing. It cannot bring back
 * detail the JPEG already dropped, and it is much larger than the JPEG. Slow (a decode and a compression of the whole
 * frame): call from a background dispatcher.
 */
object PngEncoder {
    /** PNG ignores the quality argument: it is always lossless. */
    private const val PNG_QUALITY_IGNORED = 100

    /** A first guess at the size of a PNG, to size its buffer once: a photo compresses to about this per pixel. */
    private const val SIZE_HINT_BYTES_PER_PIXEL = 2L

    /** The hint never reserves more than this, whatever the frame size. */
    private const val SIZE_HINT_MAX_BYTES = 64L * 1024 * 1024

    /**
     * The PNG of [jpeg], upright, or null when it cannot be made (the caller then keeps the JPEG, so a photo is never
     * lost). The decoder applies the JPEG's own orientation tag, so a photo that is turned by its tag comes out turned.
     */
    fun fromJpeg(jpeg: ByteArray): ByteArray? {
        var decoded: Bitmap? = null
        try {
            decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(jpeg))) { decoder, _, _ ->
                // A software bitmap, so it can be compressed.
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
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
}
