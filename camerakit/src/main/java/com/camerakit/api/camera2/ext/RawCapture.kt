package com.camerakit.api.camera2.ext

import android.media.ExifInterface

/** Small rules of the RAW (DNG) capture that need no camera, kept apart so they can be tested. */
object RawCapture {

    /**
     * Master switch. On, a shot on the main lens, when it supports RAW, is taken as RAW (a DNG, no JPEG) and any other shot
     * as a JPEG (see [useRaw]). Off keeps every shot a JPEG and the session to preview plus JPEG.
     */
    const val ENABLED = true

    /**
     * A RAW stream of a multi-camera belongs to the logical camera, and what it delivers is the frame of the main
     * sensor whatever lens the zoom stop selects (RAW is not cropped or switched by the zoom ratio). A shot on the
     * ultrawide or the telephoto taken as RAW is then a 1x frame, described by the wrong lens. With this on, only the
     * main lens (the 1x stop) takes RAW; the other lenses take a JPEG, which the camera makes from the lens that is
     * active, so the photo is what the viewfinder showed. Off allows RAW on every lens that lists it.
     */
    const val MAIN_LENS_ONLY = true

    /**
     * Whether a shot is taken as RAW (saved as a DNG) or as a JPEG (saved as a JPEG).
     *
     * @param rawStreamReady the session has a RAW stream (the camera offers RAW and did not refuse the session with it)
     * @param lensHasRaw whether the lens in use lists RAW itself, null when its own characteristics could not be read,
     *     in which case the camera's RAW stream alone decides
     * @param onMainLens whether the lens in use is the main lens (the 1x stop, or the only one); see [MAIN_LENS_ONLY]
     */
    fun useRaw(rawStreamReady: Boolean, lensHasRaw: Boolean?, onMainLens: Boolean): Boolean =
            ENABLED && rawStreamReady && (lensHasRaw ?: true) && (onMainLens || !MAIN_LENS_ONLY)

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
