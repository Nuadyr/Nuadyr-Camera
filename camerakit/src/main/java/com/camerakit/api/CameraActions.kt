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

    fun capturePhoto(callback: (jpeg: ByteArray) -> Unit)


}