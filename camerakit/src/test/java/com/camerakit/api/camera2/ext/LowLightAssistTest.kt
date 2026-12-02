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
    fun theBurstHasMoreThanOneFrameAndEveryWaitIsBounded() {
        assertTrue(LowLightAssist.BURST_FRAMES >= 2)
        assertTrue(LowLightAssist.AF_WAIT_MILLIS in 1..5_000)
        assertTrue(LowLightAssist.STEADY_WAIT_MILLIS in 1..2_000)
        assertTrue(LowLightAssist.STEADY_POLL_MILLIS in 1..100)
        assertTrue(LowLightAssist.FRAME_TIMEOUT_MILLIS < LowLightAssist.BURST_TIMEOUT_MILLIS)
        // The assist's own steps stay well inside the app's 20 s capture timeout.
        val worstCase = LowLightAssist.AF_WAIT_MILLIS + LowLightAssist.STEADY_WAIT_MILLIS + LowLightAssist.BURST_TIMEOUT_MILLIS
        assertTrue(worstCase <= 12_000)
    }
}
