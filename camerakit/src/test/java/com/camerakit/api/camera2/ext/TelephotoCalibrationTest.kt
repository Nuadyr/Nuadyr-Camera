package com.camerakit.api.camera2.ext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TelephotoCalibrationTest {

    private fun TelephotoCalibration.feed(id: String?, ratio: Float?, frames: Int): TelephotoCalibration.Step {
        var step: TelephotoCalibration.Step = TelephotoCalibration.Step.Wait
        repeat(frames) { step = onResult(id, ratio) }
        return step
    }

    @Test
    fun stepsUpOneTenthAtATimeUntilTheTelephotoIsActive() {
        val calibration = TelephotoCalibration(estimate = 3.4f, expectedPhysicalId = "3", limit = 4.4f)

        // At 3.4x the main lens is still in use: wait for the camera to settle, then raise by 0.1.
        val step = calibration.feed("0", 3.4f, TelephotoCalibration.SETTLE_FRAMES)
        assertTrue(step is TelephotoCalibration.Step.Raise)
        assertEquals(3.5f, (step as TelephotoCalibration.Step.Raise).ratio, 0.0001f)

        // At 3.5x the camera reports the telephoto.
        val found = calibration.onResult("3", 3.5f)
        assertTrue(found is TelephotoCalibration.Step.Found)
        assertEquals(3.5f, (found as TelephotoCalibration.Step.Found).ratio, 0.0001f)
    }

    @Test
    fun aResultFromBeforeTheNewRatioIsIgnored() {
        val calibration = TelephotoCalibration(3.4f, "3", 4.4f)
        calibration.feed("0", 3.4f, TelephotoCalibration.SETTLE_FRAMES) // raised to 3.5

        // A late frame still at 3.4x says nothing, even when it shows the telephoto.
        assertTrue(calibration.onResult("3", 3.4f) is TelephotoCalibration.Step.Wait)
        assertEquals(3.5f, calibration.candidate, 0.0001f)
    }

    @Test
    fun theTelephotoAlreadyActiveAtTheEstimateIsKept() {
        val calibration = TelephotoCalibration(3.4f, "3", 4.4f)

        val found = calibration.onResult("3", 3.4f)
        assertEquals(3.4f, (found as TelephotoCalibration.Step.Found).ratio, 0.0001f)
    }

    @Test
    fun givesUpAtTheLimit() {
        val calibration = TelephotoCalibration(3.4f, "3", 3.5f)

        assertTrue(calibration.feed("0", 3.4f, TelephotoCalibration.SETTLE_FRAMES) is TelephotoCalibration.Step.Raise)
        assertTrue(calibration.feed("0", 3.5f, TelephotoCalibration.SETTLE_FRAMES) is TelephotoCalibration.Step.GiveUp)
    }

    @Test
    fun givesUpWhenTheCameraDoesNotReportTheActiveLens() {
        val calibration = TelephotoCalibration(3.4f, "3", 4.4f)

        val step = calibration.feed(null, null, TelephotoCalibration.MAX_FRAMES_WITHOUT_LENS_ID)
        assertTrue(step is TelephotoCalibration.Step.GiveUp)
        assertEquals(3.4f, calibration.candidate, 0f)
    }
}
