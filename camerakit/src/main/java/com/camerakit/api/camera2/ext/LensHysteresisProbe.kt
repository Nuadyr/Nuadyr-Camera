package com.camerakit.api.camera2.ext

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Finds the zoom ratio at which the camera moves back down from a lens, to compare it with the ratio at which it moved
 * up to it ([LensCalibration]). A camera that goes up to the telephoto at 3.5x may only come back to the main lens at
 * 3.3x; the difference is its hysteresis, and it decides which lens a zoom that rests between lenses ends up on.
 *
 * The probe starts at [startRatio], where [expectedPhysicalId] is known to be active, and lowers the ratio by
 * [ZoomStops.RATIO_STEP] at a time. A ratio passes when the lens is still reported active after [SETTLE_FRAMES]
 * frames; the first ratio where another lens shows up ends the search, and the answer is the one before it, the
 * lowest ratio the lens was kept at. It never goes below [floor]: a lens that is still active there is reported at
 * [floor] (the hysteresis is at least that large), which keeps the time bounded.
 *
 * It needs the camera to report the active physical lens. Without that it gives up and nothing is stored.
 */
class LensHysteresisProbe(
        val startRatio: Float,
        private val expectedPhysicalId: String,
        private val floor: Float
) {

    sealed class Step {
        /** Nothing to do yet: the result is from before the last ratio took effect, or the lens is still settling. */
        object Wait : Step()

        /** The lens is still active at the current ratio: ask for [ratio] instead. */
        class Lower(val ratio: Float) : Step()

        /** The lens is kept down to [ratio] and given up below it; [reachedFloor] when the search stopped at its limit. */
        class Found(val ratio: Float, val reachedFloor: Boolean) : Step()

        /** No answer: the camera does not report its active lens, or the lens was not active at the start. */
        object GiveUp : Step()
    }

    /** The ratio to request right now. */
    var candidate: Float = startRatio
        private set

    private var framesAtCandidate = 0
    private var otherLensFrames = 0
    private var framesWithoutLensId = 0
    private var startConfirmed = false
    private var startFrames = 0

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

        val expected = activePhysicalId == expectedPhysicalId

        if (!startConfirmed) {
            // The start ratio must show the lens first, or the search would read the settling of the camera as a switch.
            if (expected) {
                startConfirmed = true
            } else {
                startFrames++
                return if (startFrames >= MAX_START_FRAMES) Step.GiveUp else Step.Wait
            }
        }

        if (!expected) {
            otherLensFrames++
            if (otherLensFrames >= SWITCH_FRAMES) {
                // Another lens took over at this ratio, so the lens was last kept at the one above.
                val last = roundToStep(candidate + ZoomStops.RATIO_STEP).coerceAtMost(startRatio)
                return Step.Found(last, reachedFloor = false)
            }
            return Step.Wait
        }

        otherLensFrames = 0
        framesAtCandidate++
        if (framesAtCandidate < SETTLE_FRAMES) return Step.Wait

        val next = roundToStep(candidate - ZoomStops.RATIO_STEP)
        if (next < floor - EPSILON) return Step.Found(candidate, reachedFloor = true)
        candidate = next
        framesAtCandidate = 0
        return Step.Lower(next)
    }

    companion object {
        /** Frames at one ratio that must show the lens before the ratio is lowered. */
        const val SETTLE_FRAMES = 4

        /** Consecutive frames showing another lens that make it a switch rather than a glitch of one frame. */
        const val SWITCH_FRAMES = 2

        /** Frames at the start ratio without the lens before the search is given up. */
        const val MAX_START_FRAMES = 12

        /** Consecutive results without an active lens after which the camera is taken as not reporting it. */
        const val MAX_FRAMES_WITHOUT_LENS_ID = 15

        /** How far below the start the search goes at most. A real switch has a hysteresis well under this. */
        const val MAX_SPAN = 0.6f

        private const val MATCH_TOLERANCE = 0.02f
        private const val EPSILON = 0.001f

        private fun roundToStep(value: Float): Float =
                (value / ZoomStops.RATIO_STEP).roundToInt() * ZoomStops.RATIO_STEP
    }
}
