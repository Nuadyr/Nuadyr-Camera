package com.camerakit.api.camera2.ext

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LowLightDetectorTest {

    private fun LowLightDetector.feed(frames: Int, iso: Int?, exposureNs: Long?, boost: Boolean = false) {
        repeat(frames) { update(iso, exposureNs, boost) }
    }

    @Test
    fun startsBright() {
        assertFalse(LowLightDetector().isLowLight)
    }

    @Test
    fun highIsoSwitchesToLowLightOnlyAfterSeveralFrames() {
        val detector = LowLightDetector(framesToSwitch = 6)
        detector.feed(5, 1600, 10_000_000L)
        assertFalse(detector.isLowLight)
        detector.feed(1, 1600, 10_000_000L)
        assertTrue(detector.isLowLight)
    }

    @Test
    fun longExposureAloneCountsAsDark() {
        val detector = LowLightDetector()
        detector.feed(6, 100, 66_000_000L)
        assertTrue(detector.isLowLight)
    }

    @Test
    fun singleBrightFrameDoesNotFlipBack() {
        val detector = LowLightDetector()
        detector.feed(6, 1600, 50_000_000L)
        detector.feed(1, 100, 5_000_000L)
        detector.feed(1, 1600, 50_000_000L)
        assertTrue(detector.isLowLight)
    }

    @Test
    fun betweenTheThresholdsKeepsTheCurrentState() {
        val detector = LowLightDetector()
        detector.feed(6, 1600, 50_000_000L)
        // ISO 300 is below the enter limit but above the exit limit: still dark.
        detector.feed(30, 300, 30_000_000L)
        assertTrue(detector.isLowLight)
    }

    @Test
    fun leavesLowLightWhenBrightForLongEnough() {
        val detector = LowLightDetector()
        detector.feed(6, 1600, 50_000_000L)
        detector.feed(6, 100, 5_000_000L)
        assertFalse(detector.isLowLight)
    }

    @Test
    fun boostReportCountsAsDarkAndHoldsTheState() {
        val detector = LowLightDetector()
        detector.feed(6, 100, 5_000_000L, boost = true)
        assertTrue(detector.isLowLight)
        detector.feed(30, 100, 5_000_000L, boost = true)
        assertTrue(detector.isLowLight)
    }

    @Test
    fun isoScaleMovesTheIsoLimits() {
        val detector = LowLightDetector(enterIso = 1600, exitIso = 1000, framesToSwitch = 1)
        detector.isoScale = 0.5f
        detector.feed(1, 800, 10_000_000L)
        assertTrue(detector.isLowLight)
    }

    @Test
    fun unscaledDetectorDoesNotTreatHalfTheEnterIsoAsDark() {
        val detector = LowLightDetector(enterIso = 1600, exitIso = 1000, framesToSwitch = 1)
        detector.feed(1, 800, 10_000_000L)
        assertFalse(detector.isLowLight)
    }

    @Test
    fun missingMeteringChangesNothing() {
        val detector = LowLightDetector()
        detector.feed(6, 1600, null)
        detector.feed(30, null, null)
        assertTrue(detector.isLowLight)
    }

    @Test
    fun rescalingKeepsTheStateButRestartsTheRunOfFrames() {
        val detector = LowLightDetector(framesToSwitch = 6)
        detector.feed(5, 1600, 10_000_000L)
        detector.rescale(2f)
        detector.feed(1, 1600, 10_000_000L)
        assertFalse(detector.isLowLight)
        detector.feed(6, 3200, 10_000_000L)
        assertTrue(detector.isLowLight)
        detector.rescale(1f)
        assertTrue(detector.isLowLight)
    }
}
