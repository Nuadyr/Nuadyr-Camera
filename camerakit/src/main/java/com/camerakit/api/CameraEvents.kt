package com.camerakit.api

import com.camerakit.type.LensInfo

interface CameraEvents {

    fun onCameraOpened(cameraAttributes: CameraAttributes)
    fun onCameraClosed()
    fun onCameraError()

    fun onPreviewStarted()
    fun onPreviewStopped()
    fun onPreviewError()

    /** Autofocus locked on (true) or is searching / has no focus (false). Camera2 only. */
    fun onFocusChanged(focused: Boolean)

    /** The zoom stops were corrected after the camera opened (telephoto calibration). Camera2 only. */
    fun onZoomStopsChanged(ratios: FloatArray) {}

    /** True while the lens stops are being calibrated after the camera opened, false once they are final. */
    fun onCalibrationChanged(active: Boolean) {}

    /**
     * What is known per lens changed (a calibration, an extension probe or a photo size decided something). Camera2
     * only; the first value comes with [CameraAttributes.lenses].
     */
    fun onLensInfoChanged(lenses: List<LensInfo>) {}

    /**
     * The subject is nearer than the lens in use can focus (true) or no longer is (false). [betterZoomStop] is the
     * zoom stop of a lens that focuses clearly closer, or null when there is none. Camera2 only.
     */
    fun onSubjectTooClose(tooClose: Boolean, betterZoomStop: Float?) {}

    /**
     * The DNG of a photo, delivered on a background thread, usually just after its JPEG. [shotId] is the id the shot
     * was tagged with (see [CameraActions.setNextShot]), so the DNG can be matched to its JPEG even when the next
     * shot has started. Only cameras that offer RAW alongside preview and JPEG send it, and not for every shot (a
     * low light burst takes none); Camera2 only.
     */
    fun onRawPhoto(dng: ByteArray, shotId: Long) {}

}
