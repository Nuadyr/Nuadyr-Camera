package io.github.nuadyr.camera

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.SystemClock
import android.util.Log
import com.camerakit.api.camera2.ext.DngExif
import com.camerakit.api.camera2.ext.DngOrientation
import com.camerakit.api.camera2.ext.PixelTurn
import com.camerakit.api.camera2.ext.PngColor
import com.camerakit.api.camera2.ext.PngWriter
import com.camerakit.api.camera2.ext.ShotPass
import java.nio.ByteBuffer
import kotlin.math.ln

private const val LOG_TAG = "PngEncoder"

/**
 * The PNG pipeline of a RAW shot: the DNG is decoded by the platform, turned upright, run through [ShotPass] (micro
 * contrast, Poisson shot noise, 8-bit 4:2:2 chroma) and written as a PNG. Only RAW shots take this path; a JPEG shot is
 * saved as the JPEG it is (see [PhotoStore]).
 *
 * Nothing is compressed and no bitmap is used after the decode. The platform's decoder is the only DNG decoder there is
 * and it hands its picture over as a bitmap, so that bitmap is read out once, into bytes, and released. From there the
 * turn ([PixelTurn]), the pass ([ShotPass]) and the PNG ([PngWriter], with "stored" deflate blocks: the pixel bytes
 * go into the file unchanged) are all done on the bytes, with no `Bitmap.compress`, no matrix and no bitmap copy. The
 * file therefore holds exactly the pixels it was given, costs no compression time and is about the size of the raw
 * pixels. Every EXIF tag of the DNG (see [DngExif]) goes into the PNG as an `eXIf` chunk.
 *
 * The pixels are the platform's own rendering of the DNG (a plain demosaic and colour conversion, not the camera app's
 * tuned processing) with the pass applied (switch the pass off with [ShotPass.ENABLED]). Slow (a decode, a turn, the
 * pass): call from a background dispatcher.
 */
object PngEncoder {
    /** The decoder is asked for the whole frame first and, if that fails, for every second pixel each way. */
    private const val FULL_SIZE = 1
    private const val HALF_SIZE = 2

    private const val BYTES_PER_PIXEL = 4
    private const val OPAQUE: Byte = -1
    private const val MID_GREY = 0.5

    /**
     * A finished PNG, and whether it holds every pixel of the DNG ([fullResolution]) or a half-size version of it, and
     * whether the DNG's EXIF is in it ([exifKept]). A PNG without its EXIF is not the whole shot: the caller keeps the
     * DNG next to it.
     */
    class Png(val bytes: ByteArray, val fullResolution: Boolean, val exifKept: Boolean)

    private class Encoded(val bytes: ByteArray, val exifKept: Boolean)

    /** The decoded picture as bytes: 4 per pixel (red, green, blue, alpha), no row padding. */
    private class Pixels(val bytes: ByteArray, val width: Int, val height: Int, val hasAlpha: Boolean, val color: PngColor?)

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
                val encoded = encode(dng, turnDegrees, sampleSize, shotPass)
                if (encoded != null) {
                    return Png(encoded.bytes, fullResolution = sampleSize == FULL_SIZE, exifKept = encoded.exifKept)
                }
                Log.w(LOG_TAG, "No PNG at sample size $sampleSize" + if (sampleSize == FULL_SIZE) ", trying half size" else "")
            }
            return null
        } finally {
            // The DNG may still be saved as it is, with the tag it came with.
            if (neutralised && tag != null) DngOrientation.write(dng, tag)
        }
    }

    private fun encode(dng: ByteArray, turnDegrees: Int, sampleSize: Int, shotPass: Boolean): Encoded? {
        try {
            val hasAlpha: Boolean
            val color: PngColor?
            val turned: PixelTurn.Turned
            // The decoded picture only lives inside this block, so its unturned bytes (when a turn made new ones) can
            // be let go of before the pass and the PNG need their memory.
            run {
                val decoded = decode(dng, sampleSize) ?: return null
                hasAlpha = decoded.hasAlpha
                color = decoded.color
                turned = PixelTurn.clockwise(decoded.bytes, decoded.width, decoded.height, turnDegrees)
            }
            val pixels = turned.pixels
            if (shotPass) applyShotPass(pixels, turned.width, turned.height)

            // The picture is upright now, and the EXIF is written to say so (and to give the size of this picture).
            val exif = DngExif.extract(dng, turned.width, turned.height)
            if (exif == null) Log.w(LOG_TAG, "The DNG has no EXIF that could be read, so the PNG is saved without it")
            val png = PngWriter.write(pixels, turned.width, turned.height, hasAlpha, color, exif)
            if (png == null) Log.w(LOG_TAG, "The PNG could not be written (sample size $sampleSize)")
            return png?.let { Encoded(it, exifKept = exif != null) }
        } catch (e: Exception) {
            Log.w(LOG_TAG, "The DNG could not be turned into a PNG (sample size $sampleSize)", e)
            return null
        } catch (e: OutOfMemoryError) {
            Log.w(LOG_TAG, "Out of memory while turning the DNG into a PNG (sample size $sampleSize)", e)
            return null
        }
    }

    /**
     * Decodes [dng] and reads the picture out of the decoder's bitmap into bytes; the bitmap is released before this
     * returns. The decoder is asked for a software bitmap and for colours that are not premultiplied, so the bytes are
     * the picture's own. Null when the bitmap cannot be read.
     */
    private fun decode(dng: ByteArray, sampleSize: Int): Pixels? {
        var bitmap: Bitmap? = null
        try {
            bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(dng))) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isUnpremultipliedRequired = true
                if (sampleSize > FULL_SIZE) decoder.setTargetSampleSize(sampleSize)
            }
            if (bitmap.config != Bitmap.Config.ARGB_8888) {
                // A 16-bit decode (a wide-gamut source) is brought to 8 bits, which is what the pass and the PNG hold
                // here. The only bitmap copy left in the pipeline, and only for such a decode.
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
                // Rows padded in the bitmap: packed to the front, row by row (a row never overlaps itself).
                for (y in 1 until height) raw.copyInto(raw, y * width * BYTES_PER_PIXEL, y * rowBytes, y * rowBytes + width * BYTES_PER_PIXEL)
                raw.copyOf(width * height * BYTES_PER_PIXEL)
            }
            return Pixels(packed, width, height, hasAlpha = bitmap.hasAlpha() && !allOpaque(packed), color = pngColor(bitmap.colorSpace))
        } finally {
            bitmap?.recycle()
        }
    }

    /** Whether every alpha byte of [pixels] is 255, so the PNG can leave alpha out. */
    private fun allOpaque(pixels: ByteArray): Boolean {
        var at = BYTES_PER_PIXEL - 1
        while (at < pixels.size) {
            if (pixels[at] != OPAQUE) return false
            at += BYTES_PER_PIXEL
        }
        return true
    }

    /**
     * What the PNG says about its colours, from the decoder's colour space: the sRGB chunk for sRGB, otherwise the
     * space's own primaries and white point (cHRM) and the gamma that its transfer curve has at mid grey (gAMA), which
     * is the closest a PNG gets to a profile without writing one. Null (no colour chunks) for a space that is not RGB.
     */
    private fun pngColor(space: ColorSpace?): PngColor? {
        if (space == null) return null
        if (space == ColorSpace.get(ColorSpace.Named.SRGB)) return PngColor.SRGB
        val rgb = space as? ColorSpace.Rgb ?: return null
        val primaries = rgb.primaries
        val white = rgb.whitePoint
        val decoded = rgb.eotf.applyAsDouble(MID_GREY)
        val exponent = if (decoded > 0.0 && decoded < 1.0) ln(decoded) / ln(MID_GREY) else 0.0
        val chromaticities = floatArrayOf(white[0], white[1], primaries[0], primaries[1], primaries[2], primaries[3], primaries[4], primaries[5])
        return PngColor(srgb = false, chromaticities = chromaticities, gamma = if (exponent > 0.0) (1.0 / exponent).toFloat() else null)
    }

    /**
     * Runs [ShotPass] on [pixels] ([width] x [height], 4 bytes each) in place. The pixels are left as they were when the
     * pass cannot run. It works on the upright picture, so "horizontal" in the 4:2:2 stage is the photo's own horizontal.
     */
    private fun applyShotPass(pixels: ByteArray, width: Int, height: Int) {
        val started = SystemClock.elapsedRealtime()
        if (!ShotPass.apply(pixels, width, height)) {
            Log.w(LOG_TAG, "The shot pass was skipped: it could not run")
            return
        }
        Log.i(LOG_TAG, "Shot pass timing: ${SystemClock.elapsedRealtime() - started} ms for $width x $height")
    }
}
