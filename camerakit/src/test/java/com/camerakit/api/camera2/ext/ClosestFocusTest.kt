package com.camerakit.api.camera2.ext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClosestFocusTest {

    @Test
    fun dioptersBecomeMetres() {
        assertEquals(0.1f, ClosestFocus.metres(10f)!!, 0.0001f)
        assertEquals(0.03f, ClosestFocus.metres(33.3f)!!, 0.001f)
        assertNull(ClosestFocus.metres(0f))
        assertNull(ClosestFocus.metres(null))
    }

    @Test
    fun aLensIsAtItsClosestEndNearTheLimitOfItsRange() {
        assertTrue(ClosestFocus.atClosest(focusDiopters = 10f, minFocusDiopters = 10f))
        assertTrue(ClosestFocus.atClosest(9.2f, 10f))
        assertFalse(ClosestFocus.atClosest(5f, 10f))
        assertFalse(ClosestFocus.atClosest(null, 10f))
        // A fixed-focus lens never runs out of range.
        assertFalse(ClosestFocus.atClosest(0f, 0f))
    }

    @Test
    fun theUltrawideIsTheBetterLensForACloseSubjectOnTheMain() {
        // Ultrawide 3 cm, main 10 cm, telephoto 40 cm.
        val closest = listOf(0.03f, 0.10f, 0.40f)

        assertEquals(0, ClosestFocus.betterStop(closest, currentIndex = 1))
        assertEquals(0, ClosestFocus.betterStop(closest, currentIndex = 2))
        // Nothing focuses closer than the ultrawide.
        assertNull(ClosestFocus.betterStop(closest, currentIndex = 0))
    }

    @Test
    fun aLensThatIsOnlySlightlyCloserIsNotWorthASwitch() {
        assertNull(ClosestFocus.betterStop(listOf(0.09f, 0.10f), currentIndex = 1))
    }

    @Test
    fun fixedFocusAndUnknownLensesAreNeverSuggestedOrCompared() {
        assertNull(ClosestFocus.betterStop(listOf(null, 0.10f), currentIndex = 1))
        assertNull(ClosestFocus.betterStop(listOf(0.03f, null), currentIndex = 1))
        assertNull(ClosestFocus.betterStop(listOf(0.03f), currentIndex = 5))
    }

    @Test
    fun theHintNeedsAStreakOfFramesToSwitchOn() {
        val detector = TooCloseDetector(enterFrames = 3, exitFrames = 2)

        assertNull(detector.onFrame(unfocused = true, atClosest = true))
        assertNull(detector.onFrame(true, true))
        assertEquals(true, detector.onFrame(true, true))
        assertTrue(detector.tooClose)
        // Already on: more of the same changes nothing.
        assertNull(detector.onFrame(true, true))
    }

    @Test
    fun aFrameThatIsFocusedBreaksTheStreak() {
        val detector = TooCloseDetector(enterFrames = 3, exitFrames = 2)

        detector.onFrame(true, true)
        detector.onFrame(true, true)
        assertNull(detector.onFrame(unfocused = false, atClosest = true))
        assertNull(detector.onFrame(true, true))
        assertNull(detector.onFrame(true, true))
        assertFalse(detector.tooClose)
        assertEquals(true, detector.onFrame(true, true))
    }

    @Test
    fun anUnfocusedFrameWithTheLensAwayFromItsClosestEndIsNotTooClose() {
        val detector = TooCloseDetector(enterFrames = 2, exitFrames = 2)

        repeat(10) { assertNull(detector.onFrame(unfocused = true, atClosest = false)) }
        assertFalse(detector.tooClose)
    }

    @Test
    fun theHintGoesOffAfterAFewGoodFrames() {
        val detector = TooCloseDetector(enterFrames = 2, exitFrames = 3)
        detector.onFrame(true, true)
        assertEquals(true, detector.onFrame(true, true))

        assertNull(detector.onFrame(false, false))
        assertNull(detector.onFrame(false, false))
        assertEquals(false, detector.onFrame(false, false))
        assertFalse(detector.tooClose)
    }

    @Test
    fun resetSwitchesTheHintOffAndStartsTheStreakOver() {
        val detector = TooCloseDetector(enterFrames = 2, exitFrames = 2)
        detector.onFrame(true, true)
        detector.onFrame(true, true)
        detector.reset()

        assertFalse(detector.tooClose)
        assertNull(detector.onFrame(true, true))
    }
}
