package com.camerakit.api.camera2.ext

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.util.Log
import androidx.annotation.RequiresApi
import com.camerakit.type.CameraFacing

@RequiresApi(21)
fun CameraManager.getCameraId(facing: CameraFacing): String? {
    val targetFacingCharacteristic = when (facing) {
        CameraFacing.BACK -> CameraCharacteristics.LENS_FACING_BACK
        CameraFacing.FRONT -> CameraCharacteristics.LENS_FACING_FRONT
    }

    return cameraIdList.find { cameraId ->
        val characteristics = getCameraCharacteristics(cameraId)
        val facingCharacteristic = characteristics.get(CameraCharacteristics.LENS_FACING)
        facingCharacteristic == targetFacingCharacteristic
    }
}

@RequiresApi(21)
fun CameraManager.whenDeviceAvailable(targetCameraId: String, handler: Handler, callback: () -> Unit) {
    registerAvailabilityCallback(object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) {
            if (cameraId == targetCameraId) {
                unregisterAvailabilityCallback(this)
                callback()
            }
        }

        override fun onCameraUnavailable(cameraId: String) {
            if (cameraId == targetCameraId) {
            }
        }
    }, handler)
}

/** Diagonal of a 35 mm frame, the reference for an equivalent focal length. */
private const val FULL_FRAME_DIAGONAL_MM = 43.27f

/**
 * The zoom stops of the camera [cameraId] (see [ZoomStops]). The lenses are the physical cameras behind it; a camera
 * that is not a logical multi-camera, or whose physical cameras do not report a focal length and sensor size, has
 * the single stop 1x.
 */
@RequiresApi(30)
fun CameraManager.getZoomStops(cameraId: String, characteristics: CameraCharacteristics): ZoomStops {
    val range = characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) ?: return ZoomStops.SINGLE
    val lenses = characteristics.physicalCameraIds.mapNotNull { physicalId ->
        runCatching { getCameraCharacteristics(physicalId) }.getOrNull()?.let { physical ->
            val focalLength = physical.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
            val sensor = physical.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            if (focalLength == null || sensor == null || sensor.width <= 0f || sensor.height <= 0f) {
                null
            } else {
                val diagonal = kotlin.math.hypot(sensor.width, sensor.height)
                ZoomStops.Lens(physicalId, focalLength * FULL_FRAME_DIAGONAL_MM / diagonal)
            }
        }
    }
    val stops = ZoomStops.from(lenses, range.lower, range.upper)
    Log.i("Camera2", "Camera $cameraId zoom stops ${stops.ratios} on lenses ${stops.physicalIds}")
    return stops
}

/**
 * The profile of every lens behind the camera [cameraId], by physical camera id, each read from the lens's own
 * characteristics. A lens whose characteristics cannot be read is left out. A camera that is not a logical
 * multi-camera has no physical ids and gives an empty map; its own profile comes from
 * [CameraCharacteristics.toLensProfile] with its own id.
 */
@RequiresApi(31)
fun CameraManager.getLensProfiles(characteristics: CameraCharacteristics): Map<String, LensProfile> {
    val profiles = LinkedHashMap<String, LensProfile>()
    for (physicalId in characteristics.physicalCameraIds) {
        val physical = runCatching { getCameraCharacteristics(physicalId) }.getOrNull() ?: continue
        profiles[physicalId] = physical.toLensProfile(physicalId)
    }
    return profiles
}
