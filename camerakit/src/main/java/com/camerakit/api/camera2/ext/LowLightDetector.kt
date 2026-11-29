package com.camerakit.api.camera2.ext

/**
 * Decides from the exposure the camera's auto-exposure picked whether the scene is dark. A scene counts as dark when
 * the sensor needs a high ISO or a long exposure. The state only flips after [framesToSwitch] frames in a row point
 * the other way, and the thresholds to enter and to leave differ (hysteresis), so the settings do not flicker when
 * the light sits near the limit.
 */
class LowLightDetector(private val enterIso: Int = 800,
                       private val exitIso: Int = 400,
                       private val enterExposureNs: Long = 40_000_000L, // 1/25 s
                       private val exitExposureNs: Long = 20_000_000L,  // 1/50 s
                       private val framesToSwitch: Int = 6) {

    @Volatile
    var isLowLight: Boolean = false
        private set

    private var streak = 0

    /**
     * Feeds one frame's metering. [boostActive] is the camera's own low light boost report; it counts as dark.
     * Null values (the camera did not report them) leave the state untouched.
     */
    @Synchronized
    fun update(iso: Int?, exposureNs: Long?, boostActive: Boolean = false): Boolean {
        if (iso == null && exposureNs == null && !boostActive) return isLowLight

        val dark = boostActive ||
                (iso != null && iso >= enterIso) ||
                (exposureNs != null && exposureNs >= enterExposureNs)
        val bright = !boostActive &&
                (iso == null || iso <= exitIso) &&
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

    @Synchronized
    fun reset() {
        isLowLight = false
        streak = 0
    }
}
