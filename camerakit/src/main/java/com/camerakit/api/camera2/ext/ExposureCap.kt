package com.camerakit.api.camera2.ext

/**
 * The handheld shutter cap, kept apart from [com.camerakit.api.camera2.Camera2] so it can be tested without a camera.
 *
 * Auto exposure drops the shutter to a long time in dim light and lets the ISO stay low, which blurs a handheld
 * photo. The cap takes what auto exposure metered on the preview (shutter time and ISO) and trades shutter time for
 * ISO at the same brightness: exposure x ISO stays constant. When the ISO runs out of headroom the shutter is
 * lengthened just enough to keep the brightness, so a photo is never darker than the one auto exposure would take.
 */
object ExposureCap {

    /**
     * Master switch. Off leaves auto exposure in charge of every still, so the photo is metered the way the
     * viewfinder was. On, the cap switches auto exposure off for the still and raises the ISO: a grainier photo, but
     * a sharp one. On again because the 1x lens kept its ISO in the low hundreds and its shutter long (soft, dark or
     * noisy stills in dim light, while the 3x lens ran at a short shutter and a high ISO). It only acts when the
     * metered shutter is slower than [HANDHELD_SHUTTER_CAP_NS], so a lens that already shoots fast is not touched.
     */
    const val ENABLED = true

    /** 1/60 s, the slowest shutter a handheld still is asked for. */
    const val HANDHELD_SHUTTER_CAP_NS = 16_666_666L

    /** How old the metering may be when a still is taken (it is from the preview, and the scene or lens may have changed). */
    const val METERING_MAX_AGE_MILLIS = 500L

    /** The manual exposure to send with auto exposure switched off. */
    data class Plan(val exposureNs: Long, val iso: Int)

    /**
     * The manual exposure that replaces the metered one, or null when auto exposure should keep control: nothing was
     * metered yet, the metered shutter is already at or under [capNs], or the brightness cannot be kept inside the sensor's ISO and shutter ranges.
     */
    fun plan(meteredExposureNs: Long,
             meteredIso: Int,
             capNs: Long,
             isoMin: Int,
             isoMax: Int,
             exposureMinNs: Long,
             exposureMaxNs: Long): Plan? {
        if (meteredExposureNs <= 0L || meteredIso <= 0 || capNs <= 0L) return null
        if (isoMax < isoMin || exposureMaxNs < exposureMinNs) return null
        if (meteredExposureNs <= capNs) return null

        // The manual request carries no post-RAW boost, so all of the brightness has to come from the sensor's own
        // ISO range and the shutter: both are checked, and when the brightness cannot be kept the cap steps aside.
        val light = meteredExposureNs.toDouble() * meteredIso.toDouble()
        var exposure = capNs.coerceIn(exposureMinNs, exposureMaxNs).toDouble()
        var iso = Math.ceil(light / exposure)

        if (iso > isoMax) {
            // Out of ISO: keep the brightness by lengthening the shutter as little as possible.
            iso = isoMax.toDouble()
            exposure = light / iso
        }
        // A shutter beyond what the sensor takes, or an ISO below its range, would change the brightness.
        if (exposure > exposureMaxNs || iso < isoMin) return null

        val exposureNs = Math.round(exposure)
        if (exposureNs < exposureMinNs || exposureNs >= meteredExposureNs) return null
        return Plan(exposureNs, iso.toInt().coerceIn(isoMin, isoMax))
    }
}
