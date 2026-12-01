package com.camerakit.type

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FieldOfViewTest {

    @Test
    fun aKnownSensorAndFocalLengthGiveTheTextbookAngle() {
        // A 36 mm wide frame behind a 50 mm lens sees 39.6 degrees across.
        val fov = FieldOfView.of(36f, 24f, 50f)!!

        assertEquals(39.6f, fov.longSideDegrees, 0.05f)
        assertEquals(27.0f, fov.shortSideDegrees, 0.05f)
        assertEquals(46.8f, fov.diagonalDegrees, 0.05f)
    }

    @Test
    fun nothingIsGivenWhenAnythingIsUnknown() {
        assertNull(FieldOfView.of(0f, 24f, 50f))
        assertNull(FieldOfView.of(36f, 24f, 0f))
        assertNull(FieldOfView.ofCrop(0f, 0f, 5f, 4f / 3f))
    }

    @Test
    fun aFrameIsCutFromTheSensorAtItsOwnAspectRatio() {
        // A 16:9 sensor area (8 x 4.5 mm) cut to 4:3 keeps its full height and loses width: 6 x 4.5 mm.
        val cut = FieldOfView.ofCrop(8f, 4.5f, 5f, 4f / 3f)!!
        val direct = FieldOfView.of(6f, 4.5f, 5f)!!

        assertEquals(direct.longSideDegrees, cut.longSideDegrees, 0.01f)
        assertEquals(direct.shortSideDegrees, cut.shortSideDegrees, 0.01f)
    }

    @Test
    fun aWiderSensorThanTheFrameKeepsItsLongSide() {
        // A 4:3 area cut to 16:9: the full width, less height.
        val cut = FieldOfView.ofCrop(6f, 4.5f, 5f, 16f / 9f)!!
        val direct = FieldOfView.of(6f, 6f * 9f / 16f, 5f)!!

        assertEquals(direct.longSideDegrees, cut.longSideDegrees, 0.01f)
        assertEquals(direct.shortSideDegrees, cut.shortSideDegrees, 0.01f)
    }

    @Test
    fun theAspectRatioMayBeGivenEitherWayRound() {
        val landscape = FieldOfView.ofCrop(6.4f, 4.8f, 5f, 4f / 3f)!!
        val portrait = FieldOfView.ofCrop(6.4f, 4.8f, 5f, 3f / 4f)!!

        assertEquals(landscape.longSideDegrees, portrait.longSideDegrees, 0.001f)
    }

    @Test
    fun theNextLensCoversAFractionOfTheFrameThatMatchesItsRatio() {
        // Real optics: the same sensor behind lenses of 5 mm and 15 mm. The longer one sees a third of the width.
        val wide = FieldOfView.of(6.4f, 4.8f, 5f)!!
        val tele = FieldOfView.of(6.4f, 4.8f, 15f)!!

        assertEquals(1f / 3f, wide.frameFractionOf(tele), 0.001f)
        // The other way round the frame is three times the size.
        assertEquals(3f, tele.frameFractionOf(wide), 0.001f)
        assertEquals(1f, wide.frameFractionOf(wide), 0.0001f)
    }

    @Test
    fun lensInfoGivesItsOwnFieldOfViewAndTreatsUntriedExtensionsAsWorking() {
        val lens = LensInfo(
                zoomRatio = 3.5f, focalLengthMm = 9f, sensorWidthMm = 6.4f, sensorHeightMm = 4.8f,
                extensions = mapOf(CameraExtension.NIGHT to false, CameraExtension.HDR to true))

        assertNotNull(lens.fieldOfView())
        assertTrue(lens.supportsExtension(CameraExtension.HDR))
        assertTrue(!lens.supportsExtension(CameraExtension.NIGHT))
        // Never tried: counts as working, so nothing is hidden on a guess.
        assertTrue(lens.supportsExtension(CameraExtension.BOKEH))
    }

    @Test
    fun theSwitchHysteresisIsTheGapBelowTheStop() {
        assertEquals(0.2f, LensInfo(zoomRatio = 3.5f, switchDownRatio = 3.3f).switchHysteresis, 0.0001f)
        assertEquals(0f, LensInfo(zoomRatio = 3.5f, switchDownRatio = null).switchHysteresis, 0f)
        assertEquals(0f, LensInfo(zoomRatio = 3.5f, switchDownRatio = 3.6f).switchHysteresis, 0f)
    }
}
