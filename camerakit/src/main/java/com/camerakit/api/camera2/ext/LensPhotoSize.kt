package com.camerakit.api.camera2.ext

import com.camerakit.type.CameraSize
import kotlin.math.abs

/**
 * The JPEG size to take on one lens. [BinnedStream] keeps every size at or below the binned readout of the camera
 * (the main lens). Another lens has its own sensor, and its binned readout can be smaller: an 8 MP ultrawide next to
 * a high-resolution main sensor whose binned readout is larger. Asking the camera for 12 MP there makes it upscale, which adds file size and
 * no detail. So the size is limited to what the lens's own binned readout holds, per lens:
 *  1. The target (the size the app asked for) is kept when the lens can deliver it natively.
 *  2. Otherwise the largest size of the same aspect ratio within the lens's binned readout is used, or failing that the
 *     largest size of any ratio within it.
 *  3. Never worse than before: with nothing known about the lens, or no size that fits, the target is used as it is.
 */
object LensPhotoSize {

    private const val ASPECT_RATIO_TOLERANCE = 0.02f

    /** Same tolerance as [BinnedStream.limit]: a JPEG size can differ from the array by a few pixels of alignment. */
    private const val AREA_TOLERANCE_DIVISOR = 50

    /**
     * @param sizes the JPEG sizes the camera offers (already limited to the main binned readout)
     * @param target the size the app asked for
     * @param lens the binned readout of the lens, [BinnedStream.UNKNOWN] when nothing is known about it
     */
    fun pick(sizes: List<CameraSize>, target: CameraSize, lens: BinnedStream): CameraSize {
        val array = lens.activeArray ?: return target
        if (array.area() <= 0) return target
        val cap = array.area().toLong() + array.area().toLong() / AREA_TOLERANCE_DIVISOR
        if (target.area().toLong() <= cap) return target

        val within = sizes.filter { it.area().toLong() <= cap }
        val sameRatio = within.filter { abs(it.aspectRatio() - target.aspectRatio()) < ASPECT_RATIO_TOLERANCE }
        return (sameRatio.ifEmpty { within }).maxByOrNull { it.area() } ?: target
    }
}
