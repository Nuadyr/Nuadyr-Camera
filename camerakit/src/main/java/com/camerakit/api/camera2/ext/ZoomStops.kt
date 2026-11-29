package com.camerakit.api.camera2.ext

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The zoom ratios at which the camera is on a real lens, and the one rule that keeps zoom optical.
 *
 * `CONTROL_ZOOM_RATIO` is one continuous range (for example 0.5x to 10x). The camera switches between physical lenses
 * (ultrawide, main, telephoto) at certain ratios and everything in between is a crop of the sensor in use, i.e.
 * digital zoom. A phone with 1x and 3x lenses crops the main sensor at 2x and is only optical again at 3x.
 *
 * The contract, which [com.camerakit.api.camera2.Camera2] applies on every path:
 *  1. Only stops are ever requested. The app never sends a ratio that is not in [ratios], so the camera never crops.
 *  2. The stops are the lenses: one per distinct physical lens of the back camera, as a ratio of the main lens.
 *  3. Never empty: a camera with no usable lens data has the single stop 1x, which is not a zoom at all.
 *
 * Camera2 does not publish the ratio at which the camera switches lens, so a stop is the focal length of its lens
 * divided by that of the main lens, rounded to [RATIO_STEP]. The widest lens is exact: when the range starts below 1x
 * that bound is the ultrawide by definition. The telephoto estimate can sit a step below the real switch, so
 * [TelephotoCalibration] finds the real one at run time.
 *
 * @param ratios ascending, distinct, first one is the widest lens
 * @param physicalIds the physical camera behind each ratio, same order; null entries when unknown
 */
class ZoomStops(val ratios: List<Float>, val physicalIds: List<String?> = ratios.map { null }) {

    /** True when there is more than one lens to move between. */
    val hasChoice: Boolean
        get() = ratios.size > 1

    /** The stop closest to [ratio] (ties go to the wider one). This is the only way a requested ratio is resolved. */
    fun nearest(ratio: Float): Float = ratios.minByOrNull { abs(it - ratio) } ?: MAIN_RATIO

    /** The physical camera behind [ratio], or null when unknown. */
    fun physicalIdOf(ratio: Float): String? = physicalIds.getOrNull(ratios.indexOf(nearest(ratio)))

    /** Index of the telephoto stop (the longest lens, above 1x), or -1 when there is none. */
    val teleIndex: Int
        get() = if (ratios.size > 1 && ratios.last() > MAIN_RATIO) ratios.lastIndex else -1

    /** The same stops with the one at [index] moved to [ratio]; used once the real switch ratio of a lens is known. */
    fun withRatio(index: Int, ratio: Float): ZoomStops {
        if (index !in ratios.indices) return this
        return ZoomStops(ratios.toMutableList().also { it[index] = ratio }, physicalIds)
    }

    /** One lens of the back camera: its id and focal length in 35 mm equivalent millimetres. */
    class Lens(val physicalId: String, val equivalentFocalLength: Float)

    companion object {
        /** The main lens, and the ratio of a camera that has no other lens. */
        const val MAIN_RATIO = 1f

        /** Ratios are rounded to this step (one decimal: 0.5x, 1.0x, 3.0x). */
        const val RATIO_STEP = 0.1f

        /** Two lenses closer than this (relative) are the same lens listed twice. */
        private const val SAME_LENS_TOLERANCE = 0.05f

        /** Slack so a stop on the edge of the range is not lost to float rounding. */
        private const val RANGE_EPSILON = 0.001f

        /** Index of the main lens in the focal length order when an ultrawide lens sits below it. */
        private const val MAIN_INDEX_WITH_ULTRAWIDE = 1

        val SINGLE = ZoomStops(listOf(MAIN_RATIO))

        /**
         * Builds the stops from the lenses of the back camera.
         *
         * @param lenses every physical lens, in any order
         * @param rangeLower the camera's lowest zoom ratio (below 1 when an ultrawide lens is part of it)
         * @param rangeUpper the camera's highest zoom ratio
         */
        fun from(lenses: List<Lens>, rangeLower: Float, rangeUpper: Float): ZoomStops {
            val distinct = mutableListOf<Lens>()
            for (lens in lenses.filter { it.equivalentFocalLength > 0f }.sortedBy { it.equivalentFocalLength }) {
                val previous = distinct.lastOrNull()
                val sameAsPrevious = previous != null &&
                        lens.equivalentFocalLength / previous.equivalentFocalLength - 1f < SAME_LENS_TOLERANCE
                if (!sameAsPrevious) distinct += lens
            }
            if (distinct.size < 2) return SINGLE

            val hasUltrawide = rangeLower < MAIN_RATIO
            val mainIndex = (if (hasUltrawide) MAIN_INDEX_WITH_ULTRAWIDE else 0).coerceAtMost(distinct.lastIndex)
            val main = distinct[mainIndex]

            val ratios = mutableListOf<Float>()
            val ids = mutableListOf<String?>()
            distinct.forEachIndexed { index, lens ->
                val ratio = when {
                    hasUltrawide && index == 0 -> rangeLower
                    else -> roundToStep(lens.equivalentFocalLength / main.equivalentFocalLength)
                }
                val inRange = ratio >= rangeLower - RANGE_EPSILON && ratio <= rangeUpper + RANGE_EPSILON
                if (inRange && !ratios.contains(ratio)) {
                    ratios += ratio
                    ids += lens.physicalId
                }
            }
            return if (ratios.size < 2) SINGLE else ZoomStops(ratios, ids)
        }

        private fun roundToStep(value: Float): Float = (value / RATIO_STEP).roundToInt() * RATIO_STEP
    }
}
