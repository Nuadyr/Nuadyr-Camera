package com.camerakit.api.camera2.ext

import kotlin.math.roundToInt

/**
 * Decides from the exposure the camera's auto-exposure picked whether the scene is dark. A scene counts as dark when
 * the sensor needs a high ISO or a long exposure. The state only flips after [framesToSwitch] frames in a row point
 * the other way, and the thresholds to enter and to leave differ (hysteresis), so the settings do not flicker when
 * the light sits near the limit.
 *
 * The ISO limits are multiplied by [isoScale] (see [IsoScale]), set once the camera is known.
 */
class LowLightDetector(private val enterIso: Int = 400,
                       private val exitIso: Int = 200,
                       private val enterExposureNs: Long = 40_000_000L, // 1/25 s
                       private val exitExposureNs: Long = 20_000_000L,  // 1/50 s
                       private val framesToSwitch: Int = 6) {

    @Volatile
    var isLowLight: Boolean = false
        private set

    /** Multiplies [enterIso] and [exitIso]; [IsoScale.factor] gives it for a camera. */
    @Volatile
    var isoScale: Float = IsoScale.UNSCALED

    private var streak = 0

    /**
     * Feeds one frame's metering. [boostActive] is the camera's own low light boost report; it counts as dark.
     * Null values (the camera did not report them) leave the state untouched.
     */
    @Synchronized
    fun update(iso: Int?, exposureNs: Long?, boostActive: Boolean = false): Boolean {
        if (iso == null && exposureNs == null && !boostActive) return isLowLight

        val scaledEnterIso = (enterIso * isoScale).roundToInt()
        val scaledExitIso = (exitIso * isoScale).roundToInt()
        val dark = boostActive ||
                (iso != null && iso >= scaledEnterIso) ||
                (exposureNs != null && exposureNs >= enterExposureNs)
        val bright = !boostActive &&
                (iso == null || iso <= scaledExitIso) &&
                (exposureNs == null || exposureNs <= exitExposureNs)

        val wantsSwitch = if (isLowLight) bright else dark
        if (wantsSwitch) {
            streak++
            if (streak >= framesToSwitch) {
                isLowLight = !isLowLight
                streak = 0
            }
        } else {
            streak = 0
        }
        return isLowLight
    }

    /**
     * Moves the ISO limits to [scale] (another lens counts its ISO from its own base). The state is kept, but the run
     * of frames counted toward a switch was measured against the old limits and starts again.
     */
    @Synchronized
    fun rescale(scale: Float) {
        if (scale == isoScale) return
        isoScale = scale
        streak = 0
    }

    @Synchronized
    fun reset() {
        isLowLight = false
        streak = 0
    }
}
