package io.github.nuadyr.camera

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Log
import java.nio.ByteBuffer

private const val LOG_TAG = "Thumbnail"

/** A small preview of a shot, made from the camera's JPEG while it is still in memory. */
object Thumbnail {
    /** The longest edge asked for. The decoder samples whole steps, so the result is between this and twice it. */
    private const val TARGET_EDGE_PX = 256

    /**
     * The upright thumbnail of [jpeg], or null when it cannot be made (the shot is not affected). The decoder reads the
     * JPEG at a reduced size, so it never holds the full frame as a bitmap, and it applies the EXIF orientation.
     * Blocking, but quick: call from a background dispatcher.
     */
    fun decode(jpeg: ByteArray): Bitmap? {
        return try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(jpeg))) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > TARGET_EDGE_PX) decoder.setTargetSampleSize(longest / TARGET_EDGE_PX)
            }
        } catch (e: Exception) {
            Log.w(LOG_TAG, "The thumbnail could not be made", e)
            null
        } catch (e: OutOfMemoryError) {
            Log.w(LOG_TAG, "Out of memory while making the thumbnail", e)
            null
        }
    }
}
