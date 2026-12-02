package io.github.nuadyr.camera

/**
 * A finished shot as the camera delivered it: a JPEG.
 */
sealed interface Shot {
    /** The camera's own JPEG, already turned upright. */
    data class Jpeg(val bytes: ByteArray) : Shot
}
