package com.camerakit.api.camera2.ext

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The exposure and lens facts of one still, taken from the camera's own [android.hardware.camera2.CaptureResult] and
 * not from what was requested or from what the JPEG encoder stamped. A value the camera did not report is null and
 * leaves the matching EXIF tag as the camera wrote it.
 *
 * @param iso the ISO speed: the sensor sensitivity with any gain added after the RAW readout
 * @param focalLengthMm the real focal length the lens used, in millimetres
 * @param equivalentFocalLength the 35 mm equivalent focal length, rounded to whole millimetres
 */
class StillMetadata(
        val iso: Int?,
        val focalLengthMm: Float?,
        val equivalentFocalLength: Int?
)

/** The sums behind [StillMetadata], kept apart from the camera so they can be tested without one. */
object StillMetadataBuilder {

    /** CONTROL_POST_RAW_SENSITIVITY_BOOST is a percentage: 100 means no extra gain. */
    const val POST_RAW_BOOST_NONE = 100

    /** The largest ISO the EXIF tag can hold (an unsigned 16 bit value). */
    const val MAX_EXIF_ISO = 65535

    /**
     * The ISO of a still: [sensitivity] (the analogue gain the sensor ran at) times the post-RAW boost. Null when the
     * camera reported no sensitivity. A missing boost means none.
     */
    fun iso(sensitivity: Int?, postRawBoost: Int?): Int? =
            totalIso(sensitivity, postRawBoost)?.coerceIn(1L, MAX_EXIF_ISO.toLong())?.toInt()

    /** The ISO before the EXIF limit is applied; null when the camera reported no sensitivity. */
    fun totalIso(sensitivity: Int?, postRawBoost: Int?): Long? {
        if (sensitivity == null || sensitivity <= 0) return null
        val boost = if (postRawBoost == null || postRawBoost <= 0) POST_RAW_BOOST_NONE else postRawBoost
        return sensitivity.toLong() * boost / POST_RAW_BOOST_NONE
    }

    /** True when [iso] had to be cut to fit the EXIF tag, so the saved value is lower than the real one. */
    fun isClipped(sensitivity: Int?, postRawBoost: Int?): Boolean =
            (totalIso(sensitivity, postRawBoost) ?: 0L) > MAX_EXIF_ISO

    /**
     * The 35 mm equivalent focal length of a still, rounded (never cut off).
     *
     * The lens profile gives the equivalent of its own listed focal length. The focal length the capture really used
     * ([resultFocalMm]) scales that, so a lens that reports several focal lengths, or one other than the first, still
     * comes out right. Zoom beyond the lens's own stop is a digital crop, which narrows the view and multiplies the
     * equivalent by the same amount: [appliedZoom] over [stopRatio], never below 1.
     *
     * @param resultFocalMm LENS_FOCAL_LENGTH of the capture result, null when absent (the profile's own is used)
     * @param profileFocalMm the focal length the profile's equivalent was worked out from
     * @param profileEquivalent the profile's 35 mm equivalent focal length, 0 when the sensor size is unknown
     * @param appliedZoom CONTROL_ZOOM_RATIO of the capture result, null when absent
     * @param stopRatio the zoom ratio at which the lens in use is reached on its own
     */
    fun equivalent(
            resultFocalMm: Float?,
            profileFocalMm: Float,
            profileEquivalent: Float,
            appliedZoom: Float?,
            stopRatio: Float
    ): Int? {
        if (profileFocalMm <= 0f || profileEquivalent <= 0f) return null
        val focal = if (resultFocalMm != null && resultFocalMm > 0f) resultFocalMm else profileFocalMm
        val base = focal / profileFocalMm * profileEquivalent
        val crop = if (appliedZoom != null && appliedZoom > 0f && stopRatio > 0f) max(1f, appliedZoom / stopRatio) else 1f
        val value = (base * crop).roundToInt()
        return if (value > 0) value else null
    }
}
