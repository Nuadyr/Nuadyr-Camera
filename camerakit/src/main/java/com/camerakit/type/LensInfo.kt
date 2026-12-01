package com.camerakit.type

/**
 * Everything the camera knows about the lens behind one zoom stop (see [com.camerakit.api.CameraAttributes.lenses]).
 * The values come from the lens's own characteristics, not from the logical camera, which only describes the lens it
 * opens on. Anything the camera does not report is zero or null.
 *
 * @param zoomRatio the stop, as a ratio of the main lens (for example 0.5, 1 or 3.5)
 * @param physicalId the physical camera behind the stop, null for a camera that is not a logical multi-camera
 * @param focalLengthMm the real focal length, 0 when unknown
 * @param sensorWidthMm width of the sensor area a frame is cut from, 0 when unknown
 * @param sensorHeightMm height of that area
 * @param opticalStabilisation true when the lens has optical image stabilisation that can be switched on
 * @param flash true when the flash can be used with this lens
 * @param closestFocusMetres the closest distance the lens can focus at, null for a fixed-focus lens
 * @param photoSize the JPEG size taken on this lens, null until the app has asked for a photo size
 * @param switchDownRatio the zoom ratio at which the camera moves from this lens back to the next wider one when the
 *     ratio falls; null when it was not measured. Never above [zoomRatio]; below it when the camera has hysteresis.
 * @param extensions per extension, whether a session with it really starts on this lens. An extension that is not in
 *     the map has not been tried (yet), see [supportsExtension].
 */
data class LensInfo(
        val zoomRatio: Float,
        val physicalId: String? = null,
        val focalLengthMm: Float = 0f,
        val sensorWidthMm: Float = 0f,
        val sensorHeightMm: Float = 0f,
        val opticalStabilisation: Boolean = false,
        val flash: Boolean = false,
        val closestFocusMetres: Float? = null,
        val photoSize: CameraSize? = null,
        val switchDownRatio: Float? = null,
        val extensions: Map<CameraExtension, Boolean> = emptyMap()
) {

    /**
     * False only for an extension that was tried on this lens and fell back to the regular session (or failed to
     * start). An extension that was never tried counts as working, so nothing is hidden on a guess.
     */
    fun supportsExtension(extension: CameraExtension): Boolean = extensions[extension] != false

    /** The field of view of a frame with [aspectRatio] (width over height), null when the sensor or focal length is unknown. */
    @JvmOverloads
    fun fieldOfView(aspectRatio: Float = DEFAULT_ASPECT_RATIO): FieldOfView? =
            FieldOfView.ofCrop(sensorWidthMm, sensorHeightMm, focalLengthMm, aspectRatio)

    /** The hysteresis of the lens switch in zoom ratio, 0 when there is none or it was not measured. */
    val switchHysteresis: Float
        get() = switchDownRatio?.let { (zoomRatio - it).coerceAtLeast(0f) } ?: 0f

    companion object {
        /** The frame shape of the photos (4:3), used when no aspect ratio is given. */
        const val DEFAULT_ASPECT_RATIO = 4f / 3f
    }
}
