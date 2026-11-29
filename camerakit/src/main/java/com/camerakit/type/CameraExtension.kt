package com.camerakit.type

/**
 * Camera2 vendor extensions (Android 12+) that a camera can offer for photo capture. An extension session runs the
 * vendor's own multi-frame processing (HDR merge, night stacking, ...), so it accepts fewer request keys than the
 * regular session. The ones the open camera supports are listed in [com.camerakit.api.CameraAttributes.extensions].
 */
enum class CameraExtension {
    AUTOMATIC,
    FACE_RETOUCH,
    BOKEH,
    HDR,
    NIGHT;
}
