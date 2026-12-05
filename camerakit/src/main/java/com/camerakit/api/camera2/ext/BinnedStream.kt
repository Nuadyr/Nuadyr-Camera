package com.camerakit.api.camera2.ext

import com.camerakit.type.CameraSize

/**
 * The binned readout of the sensor, and the one rule that keeps every stream on it.
 *
 * A Quad-Bayer style sensor (for example a 50 MP one) reads out in
 * two ways: binned, where each 2x2 (or larger) pixel group becomes one pixel (a quarter of the pixels for 2x2, much cleaner in the
 * dark), and at full resolution. Camera2 tells them apart by the sensor pixel mode. In the default mode the sensor
 * geometry is `SENSOR_INFO_ACTIVE_ARRAY_SIZE` (the binned array); the full-resolution array is
 * `SENSOR_INFO_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION` and only exists on cameras with the ultra high resolution
 * capability.
 *
 * The contract, which [com.camerakit.api.camera2.Camera2] applies on every path:
 *  1. Size: every preview and photo size is at most the binned array ([limit]). Nothing is offered that the binned
 *     readout would have to upscale, and the full-resolution map is never read.
 *  2. Request: no request sets the sensor pixel mode. The default (binned) mode is the key's own default and no
 *     stream here is configured for the maximum-resolution mode, so the full readout cannot be reached.
 *     The one exception is the HQ photo, see [HighResolution]: a single still request of the main lens, when the user
 *     switched HQ on, sets the maximum-resolution mode and targets its own stream. The preview never does.
 *  3. Never empty: [limit] always leaves at least one size when it is given any, so the filter can never remove the
 *     last way to take a photo.
 *
 * @param activeArray the binned array, or null when the camera does not report one (no filtering is done then)
 * @param fullResolution the full-resolution array, or null when the camera has no such mode
 */
class BinnedStream(val activeArray: CameraSize?, val fullResolution: CameraSize? = null) {

    /** True when the camera has a full-resolution mode that is larger than the default one, i.e. binning is real. */
    val hasBinnedReadout: Boolean
        get() = activeArray != null && fullResolution != null && fullResolution.area() > activeArray.area()

    /** Pixels merged into one by binning (4 for a 2x2 Quad-Bayer readout); 1 when there is no binning. */
    val binningFactor: Int
        get() = if (hasBinnedReadout) (fullResolution!!.area().toLong() / activeArray!!.area()).toInt().coerceAtLeast(1) else 1

    /**
     * Keeps the sizes the binned readout produces natively: those no larger than [activeArray] (2 % tolerance, since
     * a JPEG size can differ from the array by a few pixels of alignment). If none qualifies, the single smallest
     * size is kept, the closest the camera offers to the binned readout. Without an [activeArray] the list is
     * returned unchanged.
     */
    fun limit(sizes: List<CameraSize>): List<CameraSize> {
        val array = activeArray ?: return sizes
        if (sizes.isEmpty()) return sizes

        val cap = SizeTolerance.areaCap(array.area())
        val native = sizes.filter { it.area().toLong() <= cap }
        return if (native.isNotEmpty()) native else listOf(sizes.minByOrNull { it.area() }!!)
    }

    fun limit(sizes: Array<CameraSize>): Array<CameraSize> = limit(sizes.toList()).toTypedArray()

    companion object {
        /** A camera that reports nothing about its sensor: no filtering. */
        val UNKNOWN = BinnedStream(null, null)
    }
}

/** The tolerances every size comparison of this package shares. */
internal object SizeTolerance {
    /** Two aspect ratios closer than this are the same shape. */
    const val ASPECT_RATIO = 0.02f

    /** A JPEG size can differ from the sensor array by a few pixels of alignment: 1/50 (2 %) of the area. */
    private const val AREA_DIVISOR = 50

    /** The largest area that still counts as within [area]. */
    fun areaCap(area: Int): Long = area.toLong() + area.toLong() / AREA_DIVISOR
}
