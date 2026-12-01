package com.camerakit.api.camera2.ext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ZoomStopsHysteresisTest {

    private val stops = ZoomStops(listOf(0.5f, 1f, 3.5f), listOf("2", "0", "3"))

    @Test
    fun withoutMeasurementsTheSwitchDownRatiosAreTheStopsThemselves() {
        assertEquals(listOf(0.5f, 1f, 3.5f), stops.downRatios)
        assertEquals(0f, stops.hysteresis(2), 0f)
    }

    @Test
    fun aMeasuredSwitchDownRatioIsKeptBetweenTheLensBelowAndTheStop() {
        val measured = stops.withDownRatio(2, 3.3f)

        assertEquals(3.3f, measured.downRatios[2], 0.0001f)
        assertEquals(0.2f, measured.hysteresis(2), 0.0001f)
        // The stops themselves do not move.
        assertEquals(stops.ratios, measured.ratios)
        // Never above the stop, never below the lens under it.
        assertEquals(3.5f, stops.withDownRatio(2, 4f).downRatios[2], 0.0001f)
        assertEquals(1f, stops.withDownRatio(2, 0.2f).downRatios[2], 0.0001f)
    }

    @Test
    fun theWidestLensHasNothingBelowIt() {
        assertSame(stops, stops.withDownRatio(0, 0.3f))
        assertEquals(0f, stops.hysteresis(0), 0f)
    }

    @Test
    fun movingAStopMovesAnUnmeasuredSwitchDownRatioButNotAMeasuredOne() {
        // 3.4x was estimated; the calibration found 3.5x.
        val estimated = ZoomStops(listOf(0.5f, 1f, 3.4f), listOf("2", "0", "3"))
        assertEquals(3.5f, estimated.withRatio(2, 3.5f).downRatios[2], 0.0001f)

        // A measured one (down at 3.3x) stays where it was measured.
        val measured = estimated.withDownRatio(2, 3.3f).withRatio(2, 3.5f)
        assertEquals(3.3f, measured.downRatios[2], 0.0001f)
        assertEquals(3.5f, measured.ratios[2], 0.0001f)
    }

    @Test
    fun theLensAtARatioBetweenTheTwoSwitchesDependsOnTheDirection() {
        val measured = stops.withDownRatio(2, 3.3f)

        // Going up from the main lens, the telephoto only takes over at 3.5x.
        assertEquals(1, measured.activeIndexAt(3.4f, previousIndex = 1))
        assertEquals(2, measured.activeIndexAt(3.5f, previousIndex = 1))
        // Coming down from the telephoto, it stays until the ratio falls below 3.3x.
        assertEquals(2, measured.activeIndexAt(3.4f, previousIndex = 2))
        assertEquals(2, measured.activeIndexAt(3.3f, previousIndex = 2))
        assertEquals(1, measured.activeIndexAt(3.2f, previousIndex = 2))
    }

    @Test
    fun withoutHysteresisTheDirectionDoesNotMatter() {
        assertEquals(1, stops.activeIndexAt(3.4f, previousIndex = 1))
        assertEquals(1, stops.activeIndexAt(3.4f, previousIndex = 2))
        assertEquals(2, stops.activeIndexAt(3.5f, previousIndex = 1))
        assertEquals(2, stops.activeIndexAt(3.5f, previousIndex = 2))
    }

    @Test
    fun aBigJumpPassesSeveralLensesAtOnce() {
        val measured = stops.withDownRatio(2, 3.3f).withDownRatio(1, 0.9f)

        assertEquals(2, measured.activeIndexAt(6f, previousIndex = 0))
        assertEquals(0, measured.activeIndexAt(0.5f, previousIndex = 2))
        // Between the main lens's switch-down ratio and 1x, the main lens is kept when coming down.
        assertEquals(1, measured.activeIndexAt(0.95f, previousIndex = 1))
        assertEquals(0, measured.activeIndexAt(0.95f, previousIndex = 0))
    }
}
