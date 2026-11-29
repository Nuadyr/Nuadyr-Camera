package com.camerakit.api.camera2.ext

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Finds the zoom ratio at which the camera really switches to one lens.
 *
 * Camera2 does not publish that ratio, and the estimate from the focal lengths ([ZoomStops.from]) can land a step
 * short of it. Below the switch the camera crops another sensor, so the stop looks the same as the lens before it.
 *
 * The search starts at [estimate] and raises the ratio by [ZoomStops.RATIO_STEP] at a time, until a capture result
 * reports [expectedPhysicalId] as the active lens. It only moves up, and never past [limit]. With [limit] equal to
 * [estimate] it only checks the stop and never moves it (main and ultrawide, whose ratios are exact).
 *
 * It needs the camera to report the active physical lens. Without that it gives up and the estimate stays.
 */
class LensCalibration(
        val estimate: Float,
        private val expectedPhysicalId: String,
        private val limit: Float
) {

    sealed class Step {
        /** Nothing to do yet: the result is from before the last ratio took effect, or the lens is still settling. */
        object Wait : Step()

        /** The telephoto is not active at the current ratio: ask for [ratio] instead. */
        class Raise(val ratio: Float) : Step()

        /** The camera reports the telephoto as active at [ratio]. */
        class Found(val ratio: Float) : Step()

        /** No answer: the camera does not report its active lens, or the telephoto never became active. */
        object GiveUp : Step()
    }

    /** The ratio to request right now. */
    var candidate: Float = estimate
        private set

    private var framesAtCandidate = 0
    private var framesWithoutLensId = 0

    /**
     * @param activePhysicalId `LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID` of the result, null when not reported
     * @param appliedRatio `CONTROL_ZOOM_RATIO` of the result, null when not reported
     */
    fun onResult(activePhysicalId: String?, appliedRatio: Float?): Step {
        // A result that still shows the previous ratio says nothing about the current one.
        if (appliedRatio != null && abs(appliedRatio - candidate) > MATCH_TOLERANCE) return Step.Wait

        if (activePhysicalId == null) {
            framesWithoutLensId++
            return if (framesWithoutLensId >= MAX_FRAMES_WITHOUT_LENS_ID) Step.GiveUp else Step.Wait
        }
        framesWithoutLensId = 0

        if (activePhysicalId == expectedPhysicalId) return Step.Found(candidate)

        // Not the telephoto yet. Give the camera a few frames to switch before stepping further up.
        framesAtCandidate++
        if (framesAtCandidate < SETTLE_FRAMES) return Step.Wait

        val next = roundToStep(candidate + ZoomStops.RATIO_STEP)
        if (next > limit + EPSILON) return Step.GiveUp
        candidate = next
        framesAtCandidate = 0
        return Step.Raise(next)
    }

    companion object {
        /** Frames at one ratio that must show another lens before the ratio is raised. */
        const val SETTLE_FRAMES = 3

        /** Consecutive results without an active lens after which the camera is taken as not reporting it. */
        const val MAX_FRAMES_WITHOUT_LENS_ID = 15

        /** How far above the estimate the search goes at most. */
        const val MAX_SPAN = 1f

        private const val MATCH_TOLERANCE = 0.02f
        private const val EPSILON = 0.001f

        private fun roundToStep(value: Float): Float =
                (value / ZoomStops.RATIO_STEP).roundToInt() * ZoomStops.RATIO_STEP
    }
}
