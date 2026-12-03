package com.camerakit.type

/**
 * A rectangle around a face. The unit depends on where it is used: active array pixels when it goes to the camera as
 * an autofocus region, or a share of the visible frame (0 to 1 on both axes) when it is reported to the app.
 */
data class FaceBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {

    val width: Float get() = right - left

    val height: Float get() = bottom - top
}
