package com.camerakit.api.camera2.ext

import android.media.ExifInterface

/** Small rules of the RAW (DNG) capture that need no camera, kept apart so they can be tested. */
object RawCapture {

    /** Master switch. Off keeps the session to preview plus JPEG, as before. */
    const val ENABLED = false

    /** The EXIF orientation that turns a RAW frame upright, from the clockwise [degrees] the JPEG is rotated by. */
    fun exifOrientation(degrees: Int): Int = when (((degrees % FULL_TURN) + FULL_TURN) % FULL_TURN) {
        QUARTER_TURN -> ExifInterface.ORIENTATION_ROTATE_90
        HALF_TURN -> ExifInterface.ORIENTATION_ROTATE_180
        THREE_QUARTER_TURN -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    private const val FULL_TURN = 360
    private const val QUARTER_TURN = 90
    private const val HALF_TURN = 180
    private const val THREE_QUARTER_TURN = 270
}
