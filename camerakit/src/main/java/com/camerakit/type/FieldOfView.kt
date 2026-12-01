package com.camerakit.type

import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.tan

/**
 * How much of the scene one lens sees, in degrees, for a frame of one aspect ratio.
 *
 * It comes from the real focal length and the part of the sensor the frame uses (see [of]), not from the zoom ratio,
 * so every lens has its own value instead of being derived from the main lens. Lens distortion correction (which crops
 * an ultrawide frame a little) is not modelled: treat the angles as the lens's own, to within a few percent.
 *
 * @param longSideDegrees the angle across the long side of the frame
 * @param shortSideDegrees the angle across the short side of the frame
 * @param diagonalDegrees the angle across the diagonal of the frame
 */
class FieldOfView(val longSideDegrees: Float, val shortSideDegrees: Float, val diagonalDegrees: Float) {

    /**
     * How much of this frame's width (and height, the aspect ratio is the same) a frame of [inner] covers: 0.33 means
     * a third. Above 1 when [inner] is the wider lens. This is what a framing guide for "what the next lens would
     * see" needs.
     */
    fun frameFractionOf(inner: FieldOfView): Float {
        val outerTan = tan(Math.toRadians(longSideDegrees / HALF.toDouble())).toFloat()
        val innerTan = tan(Math.toRadians(inner.longSideDegrees / HALF.toDouble())).toFloat()
        return if (outerTan <= 0f) 0f else innerTan / outerTan
    }

    override fun toString(): String =
            "%.1f x %.1f deg (diagonal %.1f)".format(longSideDegrees, shortSideDegrees, diagonalDegrees)

    companion object {
        private const val HALF = 2f

        /**
         * The field of view of a frame of [frameLongMm] by [frameShortMm] on the sensor behind a lens of
         * [focalLengthMm], or null when any of them is unknown (zero or less).
         */
        fun of(frameLongMm: Float, frameShortMm: Float, focalLengthMm: Float): FieldOfView? {
            if (frameLongMm <= 0f || frameShortMm <= 0f || focalLengthMm <= 0f) return null
            return FieldOfView(
                    angle(frameLongMm, focalLengthMm),
                    angle(frameShortMm, focalLengthMm),
                    angle(hypot(frameLongMm, frameShortMm), focalLengthMm))
        }

        /**
         * The field of view of a frame of [aspectRatio] (width over height, either way round) cut out of a sensor
         * area of [areaWidthMm] by [areaHeightMm]: the frame is the largest one of that ratio that fits the area, so
         * a 4:3 frame on a 16:9 area uses the full height and loses some width.
         */
        fun ofCrop(areaWidthMm: Float, areaHeightMm: Float, focalLengthMm: Float, aspectRatio: Float): FieldOfView? {
            if (areaWidthMm <= 0f || areaHeightMm <= 0f || aspectRatio <= 0f) return null
            val wide = if (aspectRatio >= 1f) aspectRatio else 1f / aspectRatio
            val areaLong = maxOf(areaWidthMm, areaHeightMm)
            val areaShort = minOf(areaWidthMm, areaHeightMm)
            val frameLong: Float
            val frameShort: Float
            if (areaLong / areaShort > wide) {
                frameShort = areaShort
                frameLong = areaShort * wide
            } else {
                frameLong = areaLong
                frameShort = areaLong / wide
            }
            return of(frameLong, frameShort, focalLengthMm)
        }

        private fun angle(extentMm: Float, focalLengthMm: Float): Float =
                Math.toDegrees(2.0 * atan(extentMm / (2.0 * focalLengthMm))).toFloat()
    }
}
