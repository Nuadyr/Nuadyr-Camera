package com.camerakit.api.camera2.ext

import com.camerakit.type.CameraExtension

/**
 * Which extension and lens combinations have to be tried, and what came of it.
 *
 * A camera lists the extensions it supports, but not on which lens they run, and an extension that cannot run where it
 * was asked for falls back to the regular session without a word (no matching preview size, a session that fails to
 * configure, or an extension that does not take the zoom ratio and so stays on the main lens). The only way to know is
 * to start each extension on each lens once. This class holds the list of what is still to try, in an order that tries
 * the main lens first, and the outcomes. Outcomes known from an earlier launch are passed in as [known] and are not
 * tried again; a combination that is not tried (a budget ran out) stays unknown, and unknown counts as working so
 * nothing is hidden on a guess.
 *
 * The class has no camera calls and is used on the camera thread only.
 *
 * @param ratios the zoom stops of the camera
 * @param extensions the extensions the camera lists
 * @param known the outcome of a combination from an earlier run (stop index, extension), or null when not known
 */
class ExtensionProbePlan(
        private val ratios: List<Float>,
        private val extensions: List<CameraExtension>,
        known: (stopIndex: Int, extension: CameraExtension) -> Boolean?
) {

    /** One combination to try. */
    class Combo(val stopIndex: Int, val extension: CameraExtension)

    private val results = HashMap<Pair<Int, CameraExtension>, Boolean>()
    private val queue = ArrayDeque<Combo>()

    init {
        // The main lens first: it is the one a short budget must not lose. Then the others, nearest to it first.
        val order = ratios.indices.sortedBy { kotlin.math.abs(ratios[it] - MAIN_RATIO) }
        for (index in order) {
            for (extension in extensions) {
                val outcome = known(index, extension)
                if (outcome == null) {
                    queue.add(Combo(index, extension))
                } else {
                    results[index to extension] = outcome
                }
            }
        }
    }

    /** True while combinations are left to try. */
    val hasNext: Boolean
        get() = queue.isNotEmpty()

    /** How many combinations are still to try. */
    val remaining: Int
        get() = queue.size

    /** The next combination to try, or null when none is left. */
    fun next(): Combo? = queue.removeFirstOrNull()

    /** Puts the outcome of [combo] on record. */
    fun record(combo: Combo, works: Boolean) {
        results[combo.stopIndex to combo.extension] = works
    }

    /** Drops everything still to try, for a probe that ran out of time; what was recorded stays. */
    fun stop() {
        queue.clear()
    }

    /** The outcome of one combination, null when it was never tried. */
    fun outcome(stopIndex: Int, extension: CameraExtension): Boolean? = results[stopIndex to extension]

    /** The tried combinations of one stop, for [com.camerakit.type.LensInfo.extensions]. */
    fun statusOf(stopIndex: Int): Map<CameraExtension, Boolean> {
        val status = LinkedHashMap<CameraExtension, Boolean>()
        for (extension in extensions) {
            val outcome = results[stopIndex to extension]
            if (outcome != null) status[extension] = outcome
        }
        return status
    }

    companion object {
        private const val MAIN_RATIO = 1f
    }
}
