package com.camerakit.api.camera2.ext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LensCalibrationTest {

    private fun LensCalibration.feed(id: String?, ratio: Float?, frames: Int): LensCalibration.Step {
        var step: LensCalibration.Step = LensCalibration.Step.Wait
        repeat(frames) { step = onResult(id, ratio) }
        return step
    }

    @Test
    fun stepsUpOneTenthAtATimeUntilTheTelephotoIsActive() {
        val calibration = LensCalibration(estimate = 3.4f, expectedPhysicalId = "3", limit = 4.4f)

        // At 3.4x the main lens is still in use: wait for the camera to settle, then raise by 0.1.
        val step = calibration.feed("0", 3.4f, LensCalibration.SETTLE_FRAMES)
        assertTrue(step is LensCalibration.Step.Raise)
        assertEquals(3.5f, (step as LensCalibration.Step.Raise).ratio, 0.0001f)

        // At 3.5x the camera reports the telephoto.
        val found = calibration.onResult("3", 3.5f)
        assertTrue(found is LensCalibration.Step.Found)
        assertEquals(3.5f, (found as LensCalibration.Step.Found).ratio, 0.0001f)
    }

    @Test
    fun aResultFromBeforeTheNewRatioIsIgnored() {
        val calibration = LensCalibration(3.4f, "3", 4.4f)
        calibration.feed("0", 3.4f, LensCalibration.SETTLE_FRAMES) // raised to 3.5

        // A late frame still at 3.4x says nothing, even when it shows the telephoto.
        assertTrue(calibration.onResult("3", 3.4f) is LensCalibration.Step.Wait)
        assertEquals(3.5f, calibration.candidate, 0.0001f)
    }

    @Test
    fun theTelephotoAlreadyActiveAtTheEstimateIsKept() {
        val calibration = LensCalibration(3.4f, "3", 4.4f)

        val found = calibration.onResult("3", 3.4f)
        assertEquals(3.4f, (found as LensCalibration.Step.Found).ratio, 0.0001f)
    }

    @Test
    fun givesUpAtTheLimit() {
        val calibration = LensCalibration(3.4f, "3", 3.5f)

        assertTrue(calibration.feed("0", 3.4f, LensCalibration.SETTLE_FRAMES) is LensCalibration.Step.Raise)
        assertTrue(calibration.feed("0", 3.5f, LensCalibration.SETTLE_FRAMES) is LensCalibration.Step.GiveUp)
    }

    @Test
    fun aCheckOnlyLensNeverMoves() {
        val calibration = LensCalibration(estimate = 1f, expectedPhysicalId = "0", limit = 1f)

        assertTrue(calibration.onResult("0", 1f) is LensCalibration.Step.Found)

        val other = LensCalibration(1f, "0", 1f)
        assertTrue(other.feed("2", 1f, LensCalibration.SETTLE_FRAMES) is LensCalibration.Step.GiveUp)
        assertEquals(1f, other.candidate, 0f)
    }

    @Test
    fun givesUpWhenTheCameraDoesNotReportTheActiveLens() {
        val calibration = LensCalibration(3.4f, "3", 4.4f)

        val step = calibration.feed(null, null, LensCalibration.MAX_FRAMES_WITHOUT_LENS_ID)
        assertTrue(step is LensCalibration.Step.GiveUp)
        assertEquals(3.4f, calibration.candidate, 0f)
    }
}
