package com.camerakit.api.camera2.ext

import com.camerakit.type.CameraSize
import kotlin.math.abs

/**
 * The one exception to the [BinnedStream] contract: the full-resolution still behind the HQ button.
 *
 * Everything else in the camera stays on the binned readout (a quarter of the pixels on a 2x2 Quad-Bayer sensor). A shot taken
 * with HQ on and the main lens (1x) selected is read from the same sensor at its full resolution instead:
 *  1. The preview stays binned. Only the JPEG stream is configured for `SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION`, the
 *     preview stream keeps the default mode, which is the combination the ultra high resolution capability guarantees.
 *  2. Only the still request of that one shot sets `SENSOR_PIXEL_MODE`. The preview and every other request still do
 *     not, so the binned contract holds for everything the viewfinder shows.
 *  3. It is the main lens only. Any other lens, the front camera and a camera without a larger readout keep the
 *     binned reader, so a lens change moves the JPEG reader back and forth between the two modes (one session restart,
 *     never in the middle of a shot).
 *  4. If the camera refuses the session or the still, HQ is switched off for that camera and the binned reader is
 *     used again, so a shot is never lost to it.
 */
object HighResolution {

    private const val ASPECT_RATIO_TOLERANCE = 0.02f

    /** Same slack as [BinnedStream.limit], so a size within the binned array is never mistaken for a full-resolution one. */
    private const val AREA_TOLERANCE_DIVISOR = 50

    /**
     * The JPEG size to take in full-resolution mode, or null when there is none (and HQ is not offered).
     *
     * @param sizes the JPEG sizes the camera lists for its maximum-resolution mode
     * @param binned the binned readout of the same camera; its [BinnedStream.fullResolution] says what the full mode is
     * @return the largest size that has the shape of the full array and is clearly larger than the binned readout
     */
    fun pickSize(sizes: List<CameraSize>, binned: BinnedStream): CameraSize? {
        val active = binned.activeArray ?: return null
        val full = binned.fullResolution ?: return null
        if (!binned.hasBinnedReadout || sizes.isEmpty()) return null

        val binnedCap = active.area().toLong() + active.area().toLong() / AREA_TOLERANCE_DIVISOR
        val larger = sizes.filter { it.area().toLong() > binnedCap }
        val sameShape = larger.filter { abs(it.aspectRatio() - full.aspectRatio()) < ASPECT_RATIO_TOLERANCE }
        return sameShape.maxByOrNull { it.area() }
    }
}
