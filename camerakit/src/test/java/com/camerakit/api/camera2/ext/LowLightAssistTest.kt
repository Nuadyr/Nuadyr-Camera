package com.camerakit.api.camera2.ext

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The assist must be off in every case where a single shot was taken before: it is the guarantee that bright scenes,
 * flash shots and the front camera save exactly what they always saved.
 */
class LowLightAssistTest {

    private fun assist(veryLowLight: Boolean = true,
                       flashOn: Boolean = false,
                       rearCamera: Boolean = true,
                       enabled: Boolean = true): Boolean {
        return LowLightAssist.shouldAssist(enabled, veryLowLight, flashOn, rearCamera)
    }

    @Test
    fun appliesToADarkRearShotWithoutFlash() {
        assertTrue(assist())
    }

    @Test
    fun neverAppliesInBrightOrDimLight() {
        assertFalse(assist(veryLowLight = false))
    }

    @Test
    fun neverAppliesWithFlash() {
        assertFalse(assist(flashOn = true))
    }

    @Test
    fun neverAppliesToTheFrontCamera() {
        assertFalse(assist(rearCamera = false))
    }

    @Test
    fun theMasterSwitchTurnsItOffEverywhere() {
        assertFalse(assist(enabled = false))
    }

    @Test
    fun theDefaultMasterSwitchFollowsTheConstant() {
        val byDefault = LowLightAssist.shouldAssist(
                veryLowLight = true, flashOn = false, rearCamera = true)
        assertTrue(byDefault == LowLightAssist.ENABLED)
    }

    @Test
    fun theBurstHasMoreThanOneFrameAndItsWaitsAreBounded() {
        assertTrue(LowLightAssist.BURST_FRAMES >= 2)
        assertTrue(LowLightAssist.FRAME_TIMEOUT_MILLIS < LowLightAssist.BURST_TIMEOUT_MILLIS)
        // The assist's own step stays well inside the app's 20 s capture timeout.
        assertTrue(LowLightAssist.BURST_TIMEOUT_MILLIS <= 10_000)
    }

    @Test
    fun theAssistHasNoWaitForAutofocusOrForASteadyHand() {
        // The wait constants are gone from the object; the only timings left are the burst's own limits.
        val timings = LowLightAssist::class.java.declaredFields.map { it.name }.filter { it.endsWith("MILLIS") }.toSet()
        assertTrue(timings == setOf("FRAME_TIMEOUT_MILLIS", "BURST_TIMEOUT_MILLIS"))
    }
}
