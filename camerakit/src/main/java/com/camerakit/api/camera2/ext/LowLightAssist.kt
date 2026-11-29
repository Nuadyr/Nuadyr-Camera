package com.camerakit.api.camera2.ext

/**
 * The rules of the low light still assist, kept apart from [com.camerakit.api.camera2.Camera2] so they can be
 * tested without a camera.
 *
 * The assist changes WHEN a still is taken (it waits for autofocus to settle and for the phone to stop shaking) and
 * WHICH frame of a short burst is kept. It never changes what a frame contains: the capture request, resolution and
 * JPEG quality are the ones a single shot uses, and the saved file is one of the camera's own JPEGs, untouched. In
 * every case that is not a dark rear camera shot without flash, nothing here applies and the capture is the same as
 * it was before the assist existed.
 */
object LowLightAssist {

    /** Master switch. Off restores the single-shot capture in every scene. */
    const val ENABLED = true

    /** Frames taken in a burst; the sharpest is kept. */
    const val BURST_FRAMES = 3

    /** In the dark, how long autofocus may search for a lock before the shot is taken anyway. */
    const val AF_WAIT_MILLIS = 2_000L

    /** How long to wait for the phone to be steady before the shot is taken anyway. */
    const val STEADY_WAIT_MILLIS = 600L

    /** How often the wait for steadiness is checked. */
    const val STEADY_POLL_MILLIS = 20L

    /** The longest the camera gets to deliver one frame of the burst (capture result and JPEG). */
    const val FRAME_TIMEOUT_MILLIS = 3_000L

    /** The longest the whole burst may take once the first frame is fired; the frames in hand are used after it. */
    const val BURST_TIMEOUT_MILLIS = 8_000L

    /** True when this shot uses the assist. Any other case takes the unchanged single-shot path. */
    fun shouldAssist(enabled: Boolean = ENABLED,
                     veryLowLight: Boolean,
                     flashOn: Boolean,
                     extensionActive: Boolean,
                     rearCamera: Boolean): Boolean {
        return enabled && veryLowLight && !flashOn && !extensionActive && rearCamera
    }
}
