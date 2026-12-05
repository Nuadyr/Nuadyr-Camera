package com.camerakit.api

import com.camerakit.type.FaceBox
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
     * What is known per lens changed (a calibration or a photo size decided something). Camera2
     * only; the first value comes with [CameraAttributes.lenses].
     */
    fun onLensInfoChanged(lenses: List<LensInfo>) {}

    /**
     * The full-resolution still (see [CameraAttributes.highResolutionPhotoSize]) is no longer on offer on the open
     * camera because the camera refused its session or a shot ([available] is false); photos are binned again. It is
     * offered again when the camera is opened again. Camera2 only.
     */
    fun onHighResolutionChanged(available: Boolean) {}

    /**
     * The subject is nearer than the lens in use can focus (true) or no longer is (false). [betterZoomStop] is the
     * zoom stop of a lens that focuses clearly closer, or null when there is none. Camera2 only.
     */
    fun onSubjectTooClose(tooClose: Boolean, betterZoomStop: Float?) {}

    /**
     * The face autofocus follows changed. [face] is the face as a share of the visible frame (0 to 1 on both axes,
     * in the sensor's orientation), or null when there is none. Camera2 only.
     */
    fun onFaceChanged(face: FaceBox?) {}

}
