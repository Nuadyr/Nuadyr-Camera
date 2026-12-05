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

/**
 * True when the camera lists [CaptureRequest.SENSOR_PIXEL_MODE] (Android 12+), i.e. it can be told explicitly whether
 * to read the sensor binned (default) or at full resolution. Quad-Bayer sensors bin 2x2 / 3x3 / 4x4 pixels into one
 * for the default mode, which is what gives the clean low-light output.
 */
@RequiresApi(31)
fun CameraCharacteristics.supportsSensorPixelMode(): Boolean {
    return availableCaptureRequestKeys.contains(CaptureRequest.SENSOR_PIXEL_MODE)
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

/**
 * The JPEG size of this camera's full-resolution mode (see [HighResolution]), or null when it has none: it needs the
 * ultra high resolution capability, a binned default readout smaller than the full array, the sensor pixel mode as a
 * request key, and a JPEG size in the maximum-resolution stream map that is clearly larger than the binned readout.
 */
@RequiresApi(31)
fun CameraCharacteristics.getHighResolutionPhotoSize(): CameraSize? {
    val hasMaxResolution = get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR) == true
    if (!hasMaxResolution || !supportsSensorPixelMode()) return null
    val sizes = get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
            ?.getOutputSizes(ImageFormat.JPEG)
            ?.map { CameraSize(it.width, it.height) }
            ?: return null
    return HighResolution.pickSize(sizes, getBinnedStream())
}

/**
 * One line saying which of the conditions of [getHighResolutionPhotoSize] this camera meets, for the log: the
 * capability, the pixel mode request key, the two arrays and the JPEG sizes of the maximum-resolution map.
 */
@RequiresApi(31)
fun CameraCharacteristics.describeHighResolution(): String {
    val capability = get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR) == true
    val active = get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let { "${it.width()}x${it.height()}" }
    val full = get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION)?.let { "${it.width()}x${it.height()}" }
    val sizes = get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
            ?.getOutputSizes(ImageFormat.JPEG)?.joinToString(",") { "${it.width}x${it.height}" }
    return "ultraHighResCapability=$capability pixelModeKey=${supportsSensorPixelMode()} " +
            "activeArray=$active maxResArray=$full maxResJpegSizes=${sizes ?: "none"} " +
            "result=${getHighResolutionPhotoSize()?.let { "${it.width}x${it.height}" } ?: "not offered"}"
}

/** Closest focus distance in diopters (1 over metres); 0 for a fixed-focus lens or when the camera reports none. */
@RequiresApi(21)
fun CameraCharacteristics.getMinimumFocusDiopters(): Float {
    return get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
}

/** True when the camera reports a flash unit. */
@RequiresApi(21)
fun CameraCharacteristics.hasFlashUnit(): Boolean {
    return get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
}

/** True when the camera lists [CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE] as a request key it accepts. */
@RequiresApi(21)
fun CameraCharacteristics.acceptsOpticalStabilizationKey(): Boolean {
    return availableCaptureRequestKeys.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE)
}

/** Diagonal of a 35 mm frame, the reference for an equivalent focal length. */
internal const val FULL_FRAME_DIAGONAL_MM = 43.27f

/**
 * What this camera reports about its own lens, see [LensProfile]. [physicalId] is the id the characteristics belong to.
 * Nothing here needs a frame; a value the camera does not report is zero (or false).
 */
@RequiresApi(31)
fun CameraCharacteristics.toLensProfile(physicalId: String): LensProfile {
    val focalLength = get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f
    val physical = get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
    val pixelArray = get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
    val active = get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)

    // The physical size is that of the whole pixel array; the active area (what frames are cut from) is a share of it.
    var widthMm = physical?.width ?: 0f
    var heightMm = physical?.height ?: 0f
    if (physical != null && pixelArray != null && active != null && pixelArray.width > 0 && pixelArray.height > 0) {
        widthMm = physical.width * active.width() / pixelArray.width
        heightMm = physical.height * active.height() / pixelArray.height
    }
    val diagonal = if (physical != null) kotlin.math.hypot(physical.width, physical.height) else 0f
    val equivalent = if (focalLength > 0f && diagonal > 0f) focalLength * FULL_FRAME_DIAGONAL_MM / diagonal else 0f

    return LensProfile(
            physicalId = physicalId,
            focalLengthMm = focalLength,
            equivalentFocalLength = equivalent,
            sensorWidthMm = widthMm,
            sensorHeightMm = heightMm,
            hasOpticalStabilisation = supportsOpticalStabilization(),
            hasFlash = hasFlashUnit(),
            minFocusDiopters = getMinimumFocusDiopters(),
            binned = getBinnedStream(),
            baseIso = get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.lower ?: 0)
}

/** True when the camera can take a manual shutter time and ISO (auto exposure off). */
@RequiresApi(21)
fun CameraCharacteristics.supportsManualSensor(): Boolean {
    return get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
}

