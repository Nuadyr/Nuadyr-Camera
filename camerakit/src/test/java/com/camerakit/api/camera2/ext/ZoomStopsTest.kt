package com.camerakit.api.camera2.ext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomStopsTest {

    private val ultrawide = ZoomStops.Lens("2", 13f)
    private val main = ZoomStops.Lens("0", 24f)
    private val tele = ZoomStops.Lens("3", 120f)

    @Test
    fun threeLensesGiveUltrawideMainAndTele() {
        val stops = ZoomStops.from(listOf(tele, main, ultrawide), rangeLower = 0.5f, rangeUpper = 30f)

        // The widest stop is the range's own lower bound, the others are focal length ratios to the main lens.
        assertEquals(listOf(0.5f, 1f, 5f), stops.ratios)
        assertEquals(listOf<String?>("2", "0", "3"), stops.physicalIds)
        assertTrue(stops.hasChoice)
    }

    @Test
    fun mainAndTeleWithoutUltrawideStartAtOne() {
        val stops = ZoomStops.from(listOf(main, ZoomStops.Lens("3", 72f)), rangeLower = 1f, rangeUpper = 10f)

        assertEquals(listOf(1f, 3f), stops.ratios)
    }

    @Test
    fun theTeleRatioIsRoundedToOneDecimal() {
        val stops = ZoomStops.from(listOf(main, ZoomStops.Lens("3", 82f)), rangeLower = 1f, rangeUpper = 10f)

        assertEquals(listOf(1f, 3.4f), stops.ratios)
    }

    @Test
    fun theSameLensListedTwiceIsOneStop() {
        val stops = ZoomStops.from(listOf(main, ZoomStops.Lens("1", 24.5f), tele), rangeLower = 1f, rangeUpper = 10f)

        assertEquals(listOf(1f, 5f), stops.ratios)
    }

    @Test
    fun aLensOutsideTheZoomRangeIsDropped() {
        val stops = ZoomStops.from(listOf(main, tele), rangeLower = 1f, rangeUpper = 3f)

        assertSame(ZoomStops.SINGLE, stops)
    }

    @Test
    fun aSingleLensOrNoDataIsTheSingleStop() {
        assertSame(ZoomStops.SINGLE, ZoomStops.from(listOf(main), rangeLower = 1f, rangeUpper = 8f))
        assertSame(ZoomStops.SINGLE, ZoomStops.from(emptyList(), rangeLower = 1f, rangeUpper = 8f))
        assertSame(ZoomStops.SINGLE, ZoomStops.from(listOf(ZoomStops.Lens("0", 0f)), rangeLower = 1f, rangeUpper = 8f))
        assertFalse(ZoomStops.SINGLE.hasChoice)
        assertEquals(listOf(1f), ZoomStops.SINGLE.ratios)
    }

    @Test
    fun nearestOnlyEverReturnsAStop() {
        val stops = ZoomStops(listOf(0.5f, 1f, 3f))

        assertEquals(0.5f, stops.nearest(0.4f), 0f)
        assertEquals(1f, stops.nearest(1.9f), 0f)
        assertEquals(3f, stops.nearest(2.1f), 0f)
        assertEquals(3f, stops.nearest(10f), 0f)
    }

    @Test
    fun nearestOnATieTakesTheWiderStop() {
        assertEquals(1f, ZoomStops(listOf(1f, 3f)).nearest(2f), 0f)
    }

    @Test
    fun physicalIdFollowsTheResolvedStop() {
        val stops = ZoomStops(listOf(0.5f, 1f), listOf("2", "0"))

        assertEquals("2", stops.physicalIdOf(0.6f))
        assertEquals("0", stops.physicalIdOf(1f))
    }

    @Test
    fun withRatioMovesOnlyThatStop() {
        val stops = ZoomStops(listOf(0.5f, 1f, 3.4f), listOf("2", "0", "3"))
        val moved = stops.withRatio(stops.teleIndex, 3.5f)

        assertEquals(listOf(0.5f, 1f, 3.5f), moved.ratios)
        assertEquals(listOf<String?>("2", "0", "3"), moved.physicalIds)
        assertEquals(2, moved.teleIndex)
    }

    @Test
    fun noTelephotoWhenTheLongestStopIsTheMainLens() {
        assertEquals(-1, ZoomStops.SINGLE.teleIndex)
        assertEquals(-1, ZoomStops(listOf(0.5f, 1f)).teleIndex)
    }
}
