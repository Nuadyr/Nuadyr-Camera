package com.camerakit.api.camera2.ext

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraExtensionCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import com.camerakit.type.CameraExtension
import com.camerakit.type.CameraSize
import kotlin.math.abs

// Camera2 extensions need Android 12 (API 31); the module's minSdk is 35, so no version guards are needed here.

/** Preview and photo aspect ratios closer than this are treated as the same ratio. */
private const val ASPECT_RATIO_TOLERANCE = 0.02f

fun CameraExtension.toPlatformId(): Int = when (this) {
    CameraExtension.AUTOMATIC -> CameraExtensionCharacteristics.EXTENSION_AUTOMATIC
    CameraExtension.FACE_RETOUCH -> CameraExtensionCharacteristics.EXTENSION_FACE_RETOUCH
    CameraExtension.BOKEH -> CameraExtensionCharacteristics.EXTENSION_BOKEH
    CameraExtension.HDR -> CameraExtensionCharacteristics.EXTENSION_HDR
    CameraExtension.NIGHT -> CameraExtensionCharacteristics.EXTENSION_NIGHT
}

/** Null for extension ids this library has no [CameraExtension] for (vendor-specific or newer ones). */
fun Int.toCameraExtension(): CameraExtension? = when (this) {
    CameraExtensionCharacteristics.EXTENSION_AUTOMATIC -> CameraExtension.AUTOMATIC
    CameraExtensionCharacteristics.EXTENSION_FACE_RETOUCH -> CameraExtension.FACE_RETOUCH
    CameraExtensionCharacteristics.EXTENSION_BOKEH -> CameraExtension.BOKEH
    CameraExtensionCharacteristics.EXTENSION_HDR -> CameraExtension.HDR
    CameraExtensionCharacteristics.EXTENSION_NIGHT -> CameraExtension.NIGHT
    else -> null
}

/** Null when the OEM extension service is missing or refuses to answer, which callers treat as "no extensions". */
fun CameraManager.getExtensionCharacteristicsOrNull(cameraId: String): CameraExtensionCharacteristics? {
    return try {
        getCameraExtensionCharacteristics(cameraId)
    } catch (e: Exception) {
        null
    }
}

/**
 * The extensions this camera advertises that a session can actually be built for: known to [CameraExtension] and
 * offering at least one preview (SurfaceTexture) size and one JPEG size.
 */
fun CameraExtensionCharacteristics.getUsableExtensions(): Array<CameraExtension> {
    val ids = try {
        supportedExtensions
    } catch (e: Exception) {
        return emptyArray()
    }

    return ids
            .mapNotNull { id ->
                val extension = id.toCameraExtension()
                if (extension != null && hasPreviewAndPhotoSizes(id)) extension else null
            }
            .toTypedArray()
}

private fun CameraExtensionCharacteristics.hasPreviewAndPhotoSizes(extensionId: Int): Boolean {
    return try {
        getExtensionPreviewSizes(extensionId).isNotEmpty() && getExtensionPhotoSizes(extensionId).isNotEmpty()
    } catch (e: Exception) {
        false
    }
}

fun CameraExtensionCharacteristics.getExtensionPreviewSizes(extensionId: Int): List<CameraSize> {
    return getExtensionSupportedSizes(extensionId, SurfaceTexture::class.java)
            .map { CameraSize(it.width, it.height) }
}

fun CameraExtensionCharacteristics.getExtensionPhotoSizes(extensionId: Int): List<CameraSize> {
    return getExtensionSupportedSizes(extensionId, ImageFormat.JPEG)
            .map { CameraSize(it.width, it.height) }
}

/** The only [CaptureRequest] keys an extension session accepts; setting any other key can fail the request. */
fun CameraExtensionCharacteristics.getExtensionRequestKeys(extensionId: Int): Set<CaptureRequest.Key<*>> {
    return getAvailableCaptureRequestKeys(extensionId)
}

/** Sets [key] only if the session being built advertises it in [supportedKeys]. */
fun <T> CaptureRequest.Builder.setIfSupported(supportedKeys: Set<CaptureRequest.Key<*>>,
                                              key: CaptureRequest.Key<T>,
                                              value: T) {
    if (supportedKeys.contains(key)) {
        set(key, value)
    }
}

/**
 * Picks the sizes for an extension session: a preview size with the same aspect ratio as [previewTarget] (the
 * viewfinder is laid out for that ratio) and the closest area to it, and a JPEG size closest in area to
 * [photoTarget], preferring the preview's aspect ratio. Null if no preview size has the target's aspect ratio, in
 * which case the extension cannot be shown without distorting the viewfinder.
 */
fun pickExtensionSizes(previewSizes: List<CameraSize>,
                       photoSizes: List<CameraSize>,
                       previewTarget: CameraSize,
                       photoTarget: CameraSize): Pair<CameraSize, CameraSize>? {
    val preview = previewSizes
            .filter { it.hasSameAspectRatioAs(previewTarget) }
            .minByOrNull { abs(it.area() - previewTarget.area()) }
            ?: return null

    val matchingPhotoSizes = photoSizes.filter { it.hasSameAspectRatioAs(preview) }
    val photo = (if (matchingPhotoSizes.isNotEmpty()) matchingPhotoSizes else photoSizes)
            .minByOrNull { abs(it.area() - photoTarget.area()) }
            ?: return null

    return Pair(preview, photo)
}

private fun CameraSize.hasSameAspectRatioAs(other: CameraSize): Boolean {
    return abs(aspectRatio() - other.aspectRatio()) < ASPECT_RATIO_TOLERANCE
}
