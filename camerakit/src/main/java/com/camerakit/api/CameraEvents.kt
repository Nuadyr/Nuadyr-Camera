package com.camerakit.api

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

}