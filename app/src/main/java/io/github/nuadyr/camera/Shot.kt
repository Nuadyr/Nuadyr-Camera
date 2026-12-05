package io.github.nuadyr.camera

/**
 * A finished shot as the camera delivered it: a JPEG.
 */
sealed interface Shot {
    /** The shot's bytes: the camera's own JPEG. */
    val bytes: ByteArray

    /**
     * The camera's own JPEG, already turned upright. [lowestIso] is the lowest ISO of the lens that took it (0 when
     * unknown, for example a shot recovered after the app was killed); with the ISO in the JPEG's EXIF it gives the
     * shot's gain for the denoise.
     */
    data class Jpeg(override val bytes: ByteArray, val lowestIso: Int = 0) : Shot
}
