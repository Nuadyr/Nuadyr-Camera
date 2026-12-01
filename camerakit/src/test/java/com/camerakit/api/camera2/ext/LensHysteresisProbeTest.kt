package com.camerakit.api.camera2.ext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LensHysteresisProbeTest {

    /** Feeds [frames] results showing [id] at [ratio]; returns the last step. */
    private fun LensHysteresisProbe.feed(id: String?, ratio: Float?, frames: Int): LensHysteresisProbe.Step {
        var step: LensHysteresisProbe.Step = LensHysteresisProbe.Step.Wait
        repeat(frames) { step = onResult(id, ratio) }
        return step
    }

    @Test
    fun aLensThatIsKeptUntilTheFloorReportsTheFloor() {
        val probe = LensHysteresisProbe(startRatio = 3.5f, expectedPhysicalId = "3", floor = 3.3f)

        var step = probe.feed("3", 3.5f, LensHysteresisProbe.SETTLE_FRAMES)
        assertTrue(step is LensHysteresisProbe.Step.Lower)
        assertEquals(3.4f, (step as LensHysteresisProbe.Step.Lower).ratio, 0.0001f)

        step = probe.feed("3", 3.4f, LensHysteresisProbe.SETTLE_FRAMES)
        assertEquals(3.3f, (step as LensHysteresisProbe.Step.Lower).ratio, 0.0001f)

        step = probe.feed("3", 3.3f, LensHysteresisProbe.SETTLE_FRAMES)
        assertTrue(step is LensHysteresisProbe.Step.Found)
        assertEquals(3.3f, (step as LensHysteresisProbe.Step.Found).ratio, 0.0001f)
        assertTrue(step.reachedFloor)
    }

    @Test
    fun theAnswerIsTheLowestRatioTheLensWasKeptAt() {
        val probe = LensHysteresisProbe(3.5f, "3", floor = 2.9f)
        probe.feed("3", 3.5f, LensHysteresisProbe.SETTLE_FRAMES) // lowers to 3.4
        probe.feed("3", 3.4f, LensHysteresisProbe.SETTLE_FRAMES) // lowers to 3.3

        // At 3.3x the main lens shows up and stays: the telephoto was kept down to 3.4x.
        val step = probe.feed("0", 3.3f, LensHysteresisProbe.SWITCH_FRAMES)

        assertTrue(step is LensHysteresisProbe.Step.Found)
        assertEquals(3.4f, (step as LensHysteresisProbe.Step.Found).ratio, 0.0001f)
        assertFalse(step.reachedFloor)
    }

    @Test
    fun aSwitchAtTheSameRatioMeansNoHysteresis() {
        val probe = LensHysteresisProbe(3.5f, "3", floor = 2.9f)
        val lowered = probe.feed("3", 3.5f, LensHysteresisProbe.SETTLE_FRAMES)
        assertEquals(3.4f, (lowered as LensHysteresisProbe.Step.Lower).ratio, 0.0001f)

        // The very first step down already shows the main lens: the telephoto was only kept at 3.5x.
        val step = probe.feed("0", 3.4f, LensHysteresisProbe.SWITCH_FRAMES)

        assertEquals(3.5f, (step as LensHysteresisProbe.Step.Found).ratio, 0.0001f)
    }

    @Test
    fun oneOddFrameIsNotASwitch() {
        val probe = LensHysteresisProbe(3.5f, "3", floor = 2.9f)
        probe.feed("3", 3.5f, LensHysteresisProbe.SETTLE_FRAMES) // lowers to 3.4

        assertTrue(probe.onResult("0", 3.4f) is LensHysteresisProbe.Step.Wait)
        // The telephoto is back: the glitch is forgotten and the search goes on.
        val step = probe.feed("3", 3.4f, LensHysteresisProbe.SETTLE_FRAMES)
        assertTrue(step is LensHysteresisProbe.Step.Lower)
    }

    @Test
    fun aResultFromBeforeTheNewRatioIsIgnored() {
        val probe = LensHysteresisProbe(3.5f, "3", floor = 2.9f)
        probe.feed("3", 3.5f, LensHysteresisProbe.SETTLE_FRAMES) // lowers to 3.4

        assertTrue(probe.onResult("0", 3.5f) is LensHysteresisProbe.Step.Wait)
        assertTrue(probe.onResult("0", 3.5f) is LensHysteresisProbe.Step.Wait)
        assertEquals(3.4f, probe.candidate, 0.0001f)
    }

    @Test
    fun givesUpWhenTheStartRatioNeverShowsTheLens() {
        val probe = LensHysteresisProbe(3.5f, "3", floor = 3.0f)

        assertTrue(probe.feed("0", 3.5f, LensHysteresisProbe.MAX_START_FRAMES) is LensHysteresisProbe.Step.GiveUp)
    }

    @Test
    fun givesUpWhenTheCameraDoesNotReportItsLens() {
        val probe = LensHysteresisProbe(3.5f, "3", floor = 3.0f)

        assertTrue(probe.feed(null, 3.5f, LensHysteresisProbe.MAX_FRAMES_WITHOUT_LENS_ID) is LensHysteresisProbe.Step.GiveUp)
    }
}
