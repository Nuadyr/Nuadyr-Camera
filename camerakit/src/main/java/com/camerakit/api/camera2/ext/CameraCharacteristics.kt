package com.camerakit.api.camera2.ext

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import androidx.annotation.RequiresApi
import android.view.SurfaceHolder
import com.camerakit.type.CameraFlash
import com.camerakit.type.CameraSize

@RequiresApi(21)
fun CameraCharacteristics.getSensorOrientation(): Int {
    return get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
}

@RequiresApi(21)
fun CameraCharacteristics.getPreviewSizes(): Array<CameraSize> {
    val streamConfigMap = get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return emptyArray()

    val outputSizes = streamConfigMap.getOutputSizes(SurfaceHolder::class.java)
            ?: return emptyArray()

    return outputSizes
            .map { CameraSize(it.width, it.height) }
            .toTypedArray()
}

@RequiresApi(21)
fun CameraCharacteristics.getPhotoSizes(): Array<CameraSize> {
    val streamConfigMap = get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return emptyArray()

    val outputSizes = streamConfigMap.getOutputSizes(ImageFormat.JPEG)
            ?: return emptyArray()

    return outputSizes
            .map { CameraSize(it.width, it.height) }
            .toTypedArray()
}

@RequiresApi(21)
fun CameraCharacteristics.getFlashes(): Array<CameraFlash> {
    val flashSupported = get(CameraCharacteristics.FLASH_INFO_AVAILABLE)
    if (flashSupported == true) {
        return arrayOf(CameraFlash.OFF, CameraFlash.ON, CameraFlash.AUTO, CameraFlash.TORCH)
    } else {
        return emptyArray()
    }
}


@RequiresApi(21)
fun CameraCharacteristics.supportsNoiseReductionMode(mode: Int): Boolean {
    return get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)?.contains(mode) == true
}

@RequiresApi(21)
fun CameraCharacteristics.supportsEdgeMode(mode: Int): Boolean {
    return get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)?.contains(mode) == true
}

/** ZSL is optional: a device supports it only when it lists [CaptureRequest.CONTROL_ENABLE_ZSL] as a request key. */
@RequiresApi(26)
fun CameraCharacteristics.supportsZsl(): Boolean {
    return availableCaptureRequestKeys.contains(CaptureRequest.CONTROL_ENABLE_ZSL)
}

/** True when [mode] is one of the modes the camera lists for [key]; false when it lists none. */
@RequiresApi(21)
fun CameraCharacteristics.supportsMode(key: CameraCharacteristics.Key<IntArray>, mode: Int): Boolean {
    return get(key)?.contains(mode) == true
}

/** Exposure compensation indices the camera accepts; 0..0 when it reports no range. */
@RequiresApi(21)
fun CameraCharacteristics.getExposureCompensationRange(): IntRange {
    val range = get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: return 0..0
    return range.lower..range.upper
}

/** EV per exposure compensation index (typically 1/3 or 1/2); 0 when the camera reports none. */
@RequiresApi(21)
fun CameraCharacteristics.getExposureCompensationStep(): Float {
    val step = get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP) ?: return 0f
    return step.toFloat()
}
