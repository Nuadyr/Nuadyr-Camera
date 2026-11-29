package com.camerakit.api

import com.camerakit.type.CameraExtension
import com.camerakit.type.CameraFacing
import com.camerakit.type.CameraFlash
import com.camerakit.type.CameraSize

interface CameraAttributes {

    val facing: CameraFacing
    val sensorOrientation: Int
    val previewSizes: Array<CameraSize>
    val photoSizes: Array<CameraSize>
    val flashes: Array<CameraFlash>

    /**
     * Camera extensions (Auto, HDR, Night, ...) this camera can run a photo session with. Empty when there are
     * none, and always empty for Camera1; the regular session is used in that case.
     */
    val extensions: Array<CameraExtension>

    /** Exposure compensation indices the camera accepts; 0..0 when it has none. */
    val exposureCompensationRange: IntRange

    /** EV per index step (typically 1/3 or 1/2); 0 when exposure compensation is unsupported. */
    val exposureCompensationStep: Float

    /**
     * Zoom ratios at which the camera is on a real lens, ascending (for example 0.5, 1.0, 3.0). A camera with one lens
     * has just 1.0. Only these ratios are ever requested, so zoom never falls between lenses as a sensor crop.
     */
    val zoomStops: FloatArray

}