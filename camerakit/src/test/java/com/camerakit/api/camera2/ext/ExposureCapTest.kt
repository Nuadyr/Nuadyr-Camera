package com.camerakit.api.camera2.ext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExposureCapTest {

    private val cap = ExposureCap.HANDHELD_SHUTTER_CAP_NS
    private val isoMin = 50
    private val isoMax = 6400
    private val expMin = 10_000L
    private val expMax = 1_000_000_000L

    private fun plan(exposureNs: Long, iso: Int, isoMax: Int = this.isoMax) =
            ExposureCap.plan(exposureNs, iso, cap, isoMin, isoMax, expMin, expMax)

    @Test
    fun leavesAutoExposureAloneWhenTheShutterIsAlreadyFast() {
        assertNull(plan(exposureNs = 8_000_000L, iso = 200))
        assertNull(plan(exposureNs = cap, iso = 200))
    }

    @Test
    fun leavesAutoExposureAloneBeforeAnythingWasMetered() {
        assertNull(plan(exposureNs = 0L, iso = 0))
    }

    @Test
    fun capsTheShutterAndRaisesIsoAtTheSameBrightness() {
        val result = plan(exposureNs = 33_333_333L, iso = 400)
        assertNotNull(result)
        result!!
        assertEquals(cap, result.exposureNs)
        // 33.3 ms x ISO 400 is 2x the light of 16.7 ms, so the ISO doubles.
        assertTrue(result.iso in 800..801)
    }

    @Test
    fun lengthensTheShutterJustEnoughWhenIsoRunsOut() {
        val result = plan(exposureNs = 100_000_000L, iso = 3200, isoMax = 6400)
        assertNotNull(result)
        result!!
        assertEquals(6400, result.iso)
        assertEquals(50_000_000L, result.exposureNs)
    }

    @Test
    fun givesUpWhenThereIsNoIsoHeadroomAtAll() {
        assertNull(plan(exposureNs = 100_000_000L, iso = 6400, isoMax = 6400))
    }

    @Test
    fun neverLeavesTheSensorRanges() {
        val result = plan(exposureNs = 33_333_333L, iso = 4000)
        assertNotNull(result)
        result!!
        assertTrue(result.iso in isoMin..isoMax)
        assertTrue(result.exposureNs in expMin..expMax)
    }

    @Test
    fun givesUpWhenTheShutterCannotKeepTheBrightness() {
        // Out of ISO, and the lengthened shutter would pass the sensor's longest one: it must not be cut short.
        assertNull(ExposureCap.plan(100_000_000L, 12_800, cap, isoMin, 6400, expMin, 150_000_000L))
    }

    @Test
    fun givesUpWhenTheIsoWouldFallBelowTheRange() {
        assertNull(ExposureCap.plan(33_333_333L, 20, cap, 50, isoMax, expMin, expMax))
    }

    @Test
    fun boostedMeteredIsoBeyondTheAnalogRangeKeepsAutoExposure() {
        // Metered with a post-RAW boost: holding the brightness at ISO 6400 needs 100 ms, longer than the 50 ms AE
        // metered, so any plan is darker or more blurred than AE and the cap stands down.
        assertNull(plan(exposureNs = 50_000_000L, iso = 12_800, isoMax = 6400))
    }

    @Test
    fun boostedMeteringDrivesTheOrdinaryTradeWhenTheAnalogRangeCanPayForIt() {
        val result = plan(exposureNs = 33_333_333L, iso = 800)
        assertNotNull(result)
        result!!
        assertEquals(cap, result.exposureNs)
        assertTrue(result.iso in 1600..1601)
    }
}
