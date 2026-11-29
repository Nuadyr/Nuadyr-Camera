package com.camerakit.api.camera2.ext

import com.camerakit.type.CameraSize
import kotlin.math.abs

/**
 * Smaller sizes to retry with when the camera rejects the session it was first asked for. A preview plus a JPEG
 * stream at their full sizes is only guaranteed on the most capable cameras; the others may refuse it, and the
 * guaranteed combination is a preview of at most 1080p next to a JPEG of any size. Every fallback keeps the aspect
 * ratio, so the viewfinder (laid out for the original ratio) is not distorted.
 */
object SizeFallback {

    /** The largest preview a camera of any capability level accepts next to a JPEG stream (1080p). */
    const val PREVIEW_MAX_AREA = 1920 * 1080

    /** A JPEG size that is smaller, but still a real photo, for a camera that refuses the full-size one. */
    const val PHOTO_MAX_AREA = 8_000_000

    private const val ASPECT_RATIO_TOLERANCE = 0.02f

    /** The largest size of [sizes] with the aspect ratio of [current] and an area of at most [maxArea], or null. */
    fun preview(sizes: List<CameraSize>, current: CameraSize, maxArea: Int = PREVIEW_MAX_AREA): CameraSize? =
            smaller(sizes, current, current, maxArea)

    /**
     * As [preview], for the JPEG size: the aspect ratio of the preview [previewSize] is preferred, and if the camera
     * has no smaller JPEG of that ratio, the largest smaller one of any ratio is used.
     */
    fun photo(sizes: List<CameraSize>, current: CameraSize, previewSize: CameraSize,
              maxArea: Int = PHOTO_MAX_AREA): CameraSize? =
            smaller(sizes, current, previewSize, maxArea) ?: smaller(sizes, current, null, maxArea)

    /** The largest of [sizes] within [maxArea] (and of [ratioOf]'s aspect ratio, if given) that is below [current]. */
    private fun smaller(sizes: List<CameraSize>, current: CameraSize, ratioOf: CameraSize?, maxArea: Int): CameraSize? {
        val best = sizes
                .filter {
                    it.area() <= maxArea &&
                            (ratioOf == null || abs(it.aspectRatio() - ratioOf.aspectRatio()) < ASPECT_RATIO_TOLERANCE)
                }
                .maxByOrNull { it.area() }
                ?: return null
        return if (best.area() < current.area()) best else null
    }
}
