package com.camerakit.api.camera2.ext

/**
 * Carries the ISO limits of the low light detectors over to any camera.
 *
 * ISO numbers are not comparable between cameras: each counts from its own lowest ISO, so the same brightness reads as
 * a different ISO on another phone. The limits are written for a camera whose lowest ISO is [REFERENCE_BASE_ISO] and
 * are multiplied by [factor], this camera's own lowest ISO (`SENSOR_INFO_SENSITIVITY_RANGE`) over that reference. The
 * exposure time limits are physical and are not scaled.
 */
object IsoScale {

    /** The lowest ISO of the camera the ISO limits were tuned on. */
    const val REFERENCE_BASE_ISO = 100

    /** No scaling: the limits are used as written. */
    const val UNSCALED = 1f

    /** The factor for a camera whose lowest ISO is [baseIso]; [UNSCALED] when the camera reports none. */
    fun factor(baseIso: Int?): Float {
        if (baseIso == null || baseIso <= 0) return UNSCALED
        return baseIso.toFloat() / REFERENCE_BASE_ISO
    }
}
