package com.camerakit.api.camera2.ext

import android.graphics.BitmapFactory

/**
 * Measures a JPEG for [BurstFramePicker]. The photo is decoded at a quarter of its width and height (the decoder
 * scales while it decodes, so this is fast and averages away most of the sensor noise), and only to be measured:
 * the pixels are never saved, so this cannot change the saved photo.
 */
object JpegFrameStats {

    private const val SAMPLE_SIZE = 4

    /** Null when [jpeg] is not a JPEG or cannot be decoded. */
    fun measure(jpeg: ByteArray): FrameStats? {
        if (!JpegBytes.hasJpegHeader(jpeg)) return null

        val options = BitmapFactory.Options()
        options.inSampleSize = SAMPLE_SIZE
        val bitmap = try {
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
        } catch (e: Exception) {
            null
        }
        if (bitmap == null) return null

        try {
            val width = bitmap.width
            val height = bitmap.height
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

            val luma = ByteArray(width * height)
            for (i in pixels.indices) {
                val pixel = pixels[i]
                val red = (pixel shr 16) and 0xFF
                val green = (pixel shr 8) and 0xFF
                val blue = pixel and 0xFF
                // Rec. 601 weights in 8-bit fixed point (77 + 150 + 29 = 256).
                luma[i] = ((77 * red + 150 * green + 29 * blue) shr 8).toByte()
            }
            return LumaMetrics.measure(luma, width, height)
        } finally {
            bitmap.recycle()
        }
    }
}
