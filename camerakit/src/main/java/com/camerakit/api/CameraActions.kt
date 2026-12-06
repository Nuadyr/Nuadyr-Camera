package com.camerakit.api

import android.graphics.SurfaceTexture
import com.camerakit.type.CameraFacing
import com.camerakit.type.CameraFlash
import com.camerakit.type.CameraSize

interface CameraActions {

    fun open(facing: CameraFacing)
    fun release()

    fun setPreviewOrientation(degrees: Int)
    fun setPreviewSize(size: CameraSize)
    fun startPreview(surfaceTexture: SurfaceTexture)
    fun stopPreview()

    fun setFlash(flash: CameraFlash)
    fun setPhotoSize(size: CameraSize)

    /**
     * Sets exposure compensation as an index in [CameraAttributes.exposureCompensationRange] (EV = index * step). It
     * applies to the running preview and to later photos, and is clamped to the open camera's range.
     */
    fun setExposureCompensation(index: Int)

    /**
     * Moves to the lens stop closest to [ratio] (see [CameraAttributes.zoomStops]). Anything between two stops is
     * resolved to one of them, so the camera is never asked for a cropped ratio. It applies to the running preview and
     * to later photos, and is kept across preview restarts.
     */
    fun setZoomStop(ratio: Float)

    /**
     * Switches the full-resolution still on or off (see [CameraAttributes.highResolutionPhotoSize]). It only has an
     * effect while the main lens (1x) is selected on a camera that offers it; anywhere else photos stay binned. It is
     * kept across preview restarts and cameras. Camera2 only.
     */
    fun setHighResolution(on: Boolean)

    /**
     * Takes a photo. [callback] is called once, on the camera thread, with the JPEG, or with null as soon as the
     * shot is known to have failed (the preview was not running, the camera refused or failed the still, the camera
     * was released mid-shot), so the caller does not have to wait for a timeout to find out.
     */
    fun capturePhoto(callback: (jpeg: ByteArray?) -> Unit)
}
