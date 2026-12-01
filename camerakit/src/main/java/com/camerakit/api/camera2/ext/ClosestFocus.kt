package com.camerakit.api.camera2.ext

/**
 * The closest distance each lens focuses at, and the "too close" call built on it.
 *
 * Every lens has its own closest focus distance (`LENS_INFO_MINIMUM_FOCUS_DISTANCE`, in diopters, which is 1 over the
 * distance in metres). The logical camera reports the one of its default lens, so using it for another lens is wrong:
 * an ultrawide often focuses at a few centimetres and doubles as the macro lens, while a telephoto may need half a metre.
 */
object ClosestFocus {

    /** A lens is at its closest end when its focus is at least this share of its closest focus in diopters. */
    const val CLOSEST_FRACTION = 0.9f

    /** A lens counts as the better one for a close subject when it focuses at most this share of the distance of the current one. */
    const val BETTER_FRACTION = 0.8f

    /** The closest focus distance in metres for [diopters] (the characteristics' value), null for a fixed-focus lens (0) or an unknown one. */
    fun metres(diopters: Float?): Float? = if (diopters != null && diopters > 0f) 1f / diopters else null

    /**
     * True when the lens has run out of focus range at the close end: it reports a focus of [focusDiopters] and its
     * closest is [minFocusDiopters]. A fixed-focus lens (0) never is.
     */
    fun atClosest(focusDiopters: Float?, minFocusDiopters: Float): Boolean =
            minFocusDiopters > 0f && focusDiopters != null && focusDiopters >= minFocusDiopters * CLOSEST_FRACTION

    /**
     * The index of the stop to suggest for a subject that is too close for the lens at [currentIndex], or null when no
     * other lens focuses clearly closer. [closestMetres] has one entry per stop: its lens's closest focus distance, or
     * null when it is fixed focus or unknown. Of the lenses that qualify the one with the shortest distance is chosen.
     */
    fun betterStop(closestMetres: List<Float?>, currentIndex: Int): Int? {
        val current = closestMetres.getOrNull(currentIndex) ?: return null
        var best: Int? = null
        var bestDistance = current * BETTER_FRACTION
        closestMetres.forEachIndexed { index, distance ->
            if (index != currentIndex && distance != null && distance <= bestDistance) {
                best = index
                bestDistance = distance
            }
        }
        return best
    }
}

/**
 * Turns the autofocus of single frames into one steady "too close" state, so the hint does not flicker. The subject is
 * too close when autofocus gives up (the frame is not focused) while the lens is already at its closest end: it cannot
 * focus any nearer, so the subject is nearer than the lens can focus. It takes [enterFrames] such frames in a row to
 * switch on and [exitFrames] frames that are not to switch off.
 */
class TooCloseDetector(private val enterFrames: Int = ENTER_FRAMES, private val exitFrames: Int = EXIT_FRAMES) {

    /** The current state. */
    var tooClose: Boolean = false
        private set

    private var run = 0

    /**
     * @param unfocused autofocus reports the frame as not focused (not while it is still scanning)
     * @param atClosest the lens is at its closest end, see [ClosestFocus.atClosest]
     * @return the new state when it changed with this frame, null otherwise
     */
    fun onFrame(unfocused: Boolean, atClosest: Boolean): Boolean? {
        val close = unfocused && atClosest
        if (close == tooClose) {
            run = 0
            return null
        }
        run++
        val needed = if (close) enterFrames else exitFrames
        if (run < needed) return null
        run = 0
        tooClose = close
        return tooClose
    }

    fun reset() {
        tooClose = false
        run = 0
    }

    companion object {
        /** About half a second of preview. */
        const val ENTER_FRAMES = 15
        const val EXIT_FRAMES = 8
    }
}
