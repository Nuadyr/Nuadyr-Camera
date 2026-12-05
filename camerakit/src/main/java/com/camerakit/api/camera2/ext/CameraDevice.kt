package com.camerakit.api.camera2.ext

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import androidx.annotation.RequiresApi
import android.util.Log
import android.view.Surface

/**
 * Configures the preview and still session. With [highResolution] the still stream ([imageReader]) is configured for
 * the sensor's maximum-resolution mode while the preview stays in the default (binned) mode; see [HighResolution].
 */
@RequiresApi(31)
fun CameraDevice.getCaptureSession(surface: Surface,
                                   imageReader: ImageReader,
                                   handler: Handler,
                                   highResolution: Boolean = false,
                                   onFailed: () -> Unit = {},
                                   callback: (captureSession: CameraCaptureSession?) -> Unit) {
    val stateCallback = object: CameraCaptureSession.StateCallback() {
        override fun onConfigured(captureSession: CameraCaptureSession) {
            callback(captureSession)
        }

        override fun onClosed(session: CameraCaptureSession) {
            callback(null)
            super.onClosed(session)
        }

        override fun onConfigureFailed(captureSession: CameraCaptureSession) {
            Log.e("Camera2", "Capture session configuration failed (high resolution: $highResolution)")
            onFailed()
        }
    }

    if (!highResolution) {
        createCaptureSession(listOf(surface, imageReader.surface), stateCallback, handler)
        return
    }

    val still = OutputConfiguration(imageReader.surface)
    still.addSensorPixelModeUsed(CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
    val configuration = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            listOf(OutputConfiguration(surface), still),
            { command -> handler.post(command) },
            stateCallback)
    createCaptureSession(configuration)
}
