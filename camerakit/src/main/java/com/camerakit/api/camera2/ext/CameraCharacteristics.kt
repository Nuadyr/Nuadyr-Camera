package com.camerakit.api.camera2.ext

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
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

/** True when the lens has optical image stabilisation (OIS) that can be switched on. */
@RequiresApi(21)
fun CameraCharacteristics.supportsOpticalStabilization(): Boolean {
    return supportsMode(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION,
            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
}

/** True when the camera offers electronic (video) stabilisation. */
@RequiresApi(21)
fun CameraCharacteristics.supportsVideoStabilization(): Boolean {
    return supportsMode(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES,
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)
}

/**
 * True when the camera lists [CaptureRequest.SENSOR_PIXEL_MODE] (Android 12+), i.e. it can be told explicitly whether
 * to read the sensor binned (default) or at full resolution. Quad-Bayer sensors bin 2x2 / 3x3 / 4x4 pixels into one
 * for the default mode, which is what gives the clean low-light output.
 */
@RequiresApi(31)
fun CameraCharacteristics.supportsSensorPixelMode(): Boolean {
    return availableCaptureRequestKeys.contains(CaptureRequest.SENSOR_PIXEL_MODE)
}

/** True when the camera has the Android 15 low light boost auto-exposure mode. */
@RequiresApi(35)
fun CameraCharacteristics.supportsLowLightBoost(): Boolean {
    return supportsMode(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES,
            CameraMetadata.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY)
}

/** The first mode in [preferred] this camera lists for [key], or null when it lists none of them. */
@RequiresApi(21)
fun CameraCharacteristics.firstSupportedMode(key: CameraCharacteristics.Key<IntArray>, vararg preferred: Int): Int? {
    val available = get(key) ?: return null
    return preferred.firstOrNull { available.contains(it) }
}

/**
 * The binned readout of this camera (see [BinnedStream]). The full-resolution array is only read from cameras that
 * list the ultra high resolution capability, where the key is defined.
 */
@RequiresApi(31)
fun CameraCharacteristics.getBinnedStream(): BinnedStream {
    val active = get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            ?.let { CameraSize(it.width(), it.height()) }

    val hasMaxResolution = get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR) == true
    val full = if (hasMaxResolution) {
        get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION)
                ?.let { CameraSize(it.width(), it.height()) }
    } else {
        null
    }

    return if (active == null || active.area() <= 0) BinnedStream.UNKNOWN else BinnedStream(active, full)
}
