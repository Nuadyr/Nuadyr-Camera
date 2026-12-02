package io.github.nuadyr.camera

/**
 * A finished shot as the camera delivered it. A lens that supports RAW delivers [Raw] (a DNG, no JPEG); any other
 * lens delivers [Jpeg]. See [com.camerakit.api.camera2.ext.RawCapture.useRaw].
 */
sealed interface Shot {
    /** The camera's own JPEG, already turned upright. */
    class Jpeg(val bytes: ByteArray) : Shot

    /** The DNG of a RAW shot, with its orientation tag set. */
    class Raw(val dng: ByteArray) : Shot
}
