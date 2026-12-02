package io.github.nuadyr.camera

/**
 * A finished shot as the camera delivered it: a JPEG.
 */
sealed interface Shot {
    /** The shot's bytes: the camera's own JPEG. */
    val bytes: ByteArray

    /** The camera's own JPEG, already turned upright. */
    data class Jpeg(override val bytes: ByteArray) : Shot
}
