package com.camerakit.api.camera2.ext

/** What [BurstFramePicker] needs to know about one frame of a burst. */
data class FrameStats(val sharpness: Double, val meanLuma: Double)

/**
 * Picks the frame to keep from a short burst of stills of the same scene. Every frame comes out of the same request
 * with the same settings, so they are equal in resolution, JPEG quality and processing; what differs between them
 * is hand shake. The picker keeps the sharpest one and returns its index, so the saved file is the camera's own
 * JPEG, byte for byte. Nothing is decoded and re-encoded, averaged or resized.
 *
 * A frame that is clearly darker than the brightest one is not a candidate (a sharp frame metered a stop darker is
 * not a better photo). Among the candidates the sharpest wins; a tie goes to the earlier frame, so the first frame,
 * the one a single shot would have saved, is kept unless another is measurably sharper.
 */
object BurstFramePicker {

    /** A frame needs at least this share of the brightest frame's mean luma to be a candidate. */
    const val MIN_BRIGHTNESS_RATIO = 0.85

    /** Index of the frame to keep, or -1 for an empty list. A frame with unusable stats is never preferred. */
    fun pickBest(frames: List<FrameStats>): Int {
        if (frames.isEmpty()) return -1
        if (frames.size == 1) return 0

        val usable = frames.indices.filter { frames[it].isUsable() }
        if (usable.isEmpty()) return 0

        val brightest = usable.maxOf { frames[it].meanLuma }
        val candidates = usable.filter { frames[it].meanLuma >= brightest * MIN_BRIGHTNESS_RATIO }

        var best = candidates.first()
        for (index in candidates) {
            if (frames[index].sharpness > frames[best].sharpness) best = index
        }
        return best
    }

    private fun FrameStats.isUsable(): Boolean {
        return !sharpness.isNaN() && !meanLuma.isNaN() && sharpness >= 0.0 && meanLuma >= 0.0
    }
}

/** Sharpness and brightness of a luma plane. Pure arithmetic, so it runs on the JVM in unit tests. */
object LumaMetrics {

    /**
     * [luma] holds [width] x [height] values from 0 to 255 in rows. Sharpness is the mean squared Laplacian (a
     * second derivative: it is large on crisp edges and small on a smear) divided by the squared mean luma, so two
     * frames of one scene compare fairly even when the metering differs a little. Returns zeros for a plane smaller
     * than 3 x 3.
     */
    fun measure(luma: ByteArray, width: Int, height: Int): FrameStats {
        if (width < 3 || height < 3 || luma.size < width * height) return FrameStats(0.0, 0.0)

        var sum = 0L
        for (i in 0 until width * height) sum += luma[i].toInt() and 0xFF
        val mean = sum.toDouble() / (width * height)

        var energy = 0.0
        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                val centre = luma[row + x].toInt() and 0xFF
                val laplacian = 4 * centre -
                        (luma[row + x - 1].toInt() and 0xFF) -
                        (luma[row + x + 1].toInt() and 0xFF) -
                        (luma[row - width + x].toInt() and 0xFF) -
                        (luma[row + width + x].toInt() and 0xFF)
                energy += laplacian.toDouble() * laplacian
            }
        }
        val samples = (width - 2).toLong() * (height - 2)
        return FrameStats((energy / samples) / (mean * mean + 1.0), mean)
    }
}

/** Cheap checks on the bytes of a JPEG. */
object JpegBytes {

    /** True when [bytes] start with the JPEG start-of-image marker (FF D8). */
    fun hasJpegHeader(bytes: ByteArray): Boolean {
        return bytes.size > 4 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
    }
}
