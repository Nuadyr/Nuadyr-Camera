package com.camerakit.api

import android.graphics.SurfaceTexture
import com.camerakit.type.CameraExtension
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
     * Selects the extension the next preview session is built with, or null for the regular session. It takes effect
     * when the preview is (re)started; an extension the camera does not support falls back to the regular session.
     */
    fun setExtension(extension: CameraExtension?)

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
     * Takes a photo. [callback] is called once, on the camera thread, with the JPEG, or with null as soon as the
     * shot is known to have failed (the preview was not running, the camera refused or failed the still, the camera
     * was released mid-shot), so the caller does not have to wait for a timeout to find out.
     */
    fun capturePhoto(callback: (jpeg: ByteArray?) -> Unit)

    /**
     * Tags the next [capturePhoto] with [shotId] and tells it the clockwise [orientationDegrees] the photo must be
     * turned to be upright, for the RAW (DNG) file that may come with it (see [CameraEvents.onRawPhoto]).
     * Camera2 only.
     */
    fun setNextShot(shotId: Long, orientationDegrees: Int) {}

    /**
     * Touch to focus: focuses on, and meters exposure for, the point ([x], [y]) of the camera's own image as the sensor
     * delivers it (both 0..1 from its top left corner, not rotated or mirrored). The point is held for a few seconds.
     * Camera2 only.
     */
    fun setFocusPoint(x: Float, y: Float) {}

    /** Drops the point set with [setFocusPoint] at once, so the camera meters and focuses by itself again. */
    fun clearFocusPoint() {}


}