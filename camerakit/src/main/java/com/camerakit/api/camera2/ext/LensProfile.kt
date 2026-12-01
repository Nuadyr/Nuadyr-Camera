package com.camerakit.api.camera2.ext

import com.camerakit.type.CameraExtension
import com.camerakit.type.CameraSize
import com.camerakit.type.LensInfo

/**
 * What one physical lens reports about itself, read once from its own characteristics (not from the logical camera that
 * contains it) and kept for as long as the camera is open. Reading it needs no frames.
 *
 * @param physicalId the camera id the characteristics were read from
 * @param focalLengthMm the real focal length, 0 when the lens reports none
 * @param equivalentFocalLength the 35 mm equivalent focal length, 0 when the sensor size is unknown
 * @param sensorWidthMm width of the active sensor area in millimetres, 0 when unknown
 * @param sensorHeightMm height of the active sensor area in millimetres, 0 when unknown
 * @param hasOpticalStabilisation the lens lists optical image stabilisation as available
 * @param hasFlash the lens reports a flash unit
 * @param minFocusDiopters closest focus as the characteristics give it (1 over metres), 0 for fixed focus
 * @param binned the binned readout of this lens's own sensor
 */
class LensProfile(
        val physicalId: String,
        val focalLengthMm: Float,
        val equivalentFocalLength: Float,
        val sensorWidthMm: Float,
        val sensorHeightMm: Float,
        val hasOpticalStabilisation: Boolean,
        val hasFlash: Boolean,
        val minFocusDiopters: Float,
        val binned: BinnedStream
) {

    /** The closest focus distance in metres, null for a fixed-focus lens. */
    val closestFocusMetres: Float?
        get() = ClosestFocus.metres(minFocusDiopters)
}

/** Puts the per-lens facts, the zoom stops and the measurements together into what the app is told, see [LensInfo]. */
object LensInfoBuilder {

    /**
     * @param stops the zoom stops, with their switch-down ratios
     * @param profiles every lens that could be read, by camera id
     * @param ownProfile the profile of the camera itself, used for a stop without a physical lens (a camera that is
     *     not a logical multi-camera)
     * @param logicalFlash whether the camera that is open reports a flash; a lens can only lose it, never gain it
     * @param logicalStabilisation whether the camera that is open lists optical stabilisation
     * @param stabilisationFromLens whether a lens's own optical stabilisation counts when the camera that is open does
     *     not list it; the same switch the capture requests use
     * @param photoSize the JPEG size taken on a lens (by its profile), null when the size is not decided yet
     * @param extensionStatus per stop index, the extensions that were tried there
     */
    fun build(
            stops: ZoomStops,
            profiles: Map<String, LensProfile>,
            ownProfile: LensProfile?,
            logicalFlash: Boolean,
            logicalStabilisation: Boolean,
            stabilisationFromLens: Boolean,
            photoSize: (LensProfile?) -> CameraSize?,
            extensionStatus: (stopIndex: Int) -> Map<CameraExtension, Boolean>
    ): List<LensInfo> {
        val lenses: List<LensProfile?> = stops.ratios.indices.map { index ->
            val id = stops.physicalIds.getOrNull(index)
            if (id == null) ownProfile else profiles[id]
        }
        val flashByLens = flashPerLens(lenses, logicalFlash)

        return stops.ratios.indices.map { index ->
            val lens = lenses[index]
            LensInfo(
                    zoomRatio = stops.ratios[index],
                    physicalId = stops.physicalIds.getOrNull(index),
                    focalLengthMm = lens?.focalLengthMm ?: 0f,
                    sensorWidthMm = lens?.sensorWidthMm ?: 0f,
                    sensorHeightMm = lens?.sensorHeightMm ?: 0f,
                    opticalStabilisation = stabilisationAt(lens, logicalStabilisation, stabilisationFromLens),
                    flash = flashByLens[index],
                    closestFocusMetres = lens?.closestFocusMetres,
                    photoSize = photoSize(lens),
                    switchDownRatio = if (index == 0) null else stops.downRatios.getOrNull(index),
                    extensions = extensionStatus(index))
        }
    }

    /** Optical stabilisation at a lens: its own flag, or the camera's when the lens could not be read. */
    fun stabilisationAt(lens: LensProfile?, logicalStabilisation: Boolean, stabilisationFromLens: Boolean): Boolean =
            when {
                lens == null -> logicalStabilisation
                stabilisationFromLens -> lens.hasOpticalStabilisation || logicalStabilisation
                else -> logicalStabilisation
            }

    /**
     * Whether the flash can be used at each stop. The camera that is open says whether there is a flash at all. When
     * its lenses disagree (some report one and some do not) each lens is taken at its word. When they all report the
     * same, which includes all of them reporting none because the characteristics of a hidden lens often leave the
     * flash out, the camera's answer is used for every lens, so a flash is never taken away on a guess.
     */
    fun flashPerLens(lenses: List<LensProfile?>, logicalFlash: Boolean): List<Boolean> {
        if (!logicalFlash) return lenses.map { false }
        val known = lenses.filterNotNull()
        val disagree = known.any { it.hasFlash } && known.any { !it.hasFlash }
        return lenses.map { lens -> if (disagree && lens != null) lens.hasFlash else true }
    }
}
