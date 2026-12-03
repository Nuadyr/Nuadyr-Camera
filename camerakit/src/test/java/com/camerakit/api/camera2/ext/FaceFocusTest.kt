package com.camerakit.api.camera2.ext

import com.camerakit.type.FaceBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceFocusTest {

    private val array = FaceBox(0f, 0f, 4000f, 3000f)

    @Test
    fun picksTheLargestFaceThatScoresEnough() {
        val small = FaceFocus.Candidate(FaceBox(0f, 0f, 100f, 100f), 90)
        val large = FaceFocus.Candidate(FaceBox(0f, 0f, 300f, 300f), 60)
        val unsure = FaceFocus.Candidate(FaceBox(0f, 0f, 900f, 900f), FaceFocus.MIN_SCORE - 1)
        assertEquals(large.box, FaceFocus.pick(listOf(small, large, unsure)))
        assertNull(FaceFocus.pick(listOf(unsure)))
        assertNull(FaceFocus.pick(emptyList()))
    }

    @Test
    fun clampsToTheArrayAndDropsAFaceOutsideIt() {
        assertEquals(FaceBox(0f, 10f, 100f, 200f), FaceFocus.clamp(FaceBox(-50f, 10f, 100f, 200f), array))
        assertNull(FaceFocus.clamp(FaceBox(-50f, -50f, -10f, -10f), array))
    }

    @Test
    fun theVisibleRegionShrinksWithZoomAndFollowsTheStreamShape() {
        val zoomed = FaceFocus.visibleRegion(array, 2f, 0f)
        assertEquals(FaceBox(1000f, 750f, 3000f, 2250f), zoomed)
        val wide = FaceFocus.visibleRegion(array, 0.5f, 0f)
        assertEquals(array, wide)
        val square = FaceFocus.visibleRegion(array, 1f, 1f)
        assertEquals(3000f, square.width, 0.01f)
        assertEquals(3000f, square.height, 0.01f)
    }

    @Test
    fun reportsTheFaceAsAShareOfTheVisibleFrame() {
        val visible = FaceBox(1000f, 750f, 3000f, 2250f)
        val share = FaceFocus.inFrame(FaceBox(1000f, 750f, 2000f, 1500f), visible)
        assertNotNull(share)
        assertEquals(FaceBox(0f, 0f, 0.5f, 0.5f), share)
        assertNull(FaceFocus.inFrame(FaceBox(0f, 0f, 500f, 500f), visible))
    }

    @Test
    fun movesSmallerThanTheFractionDoNotCount() {
        val before = FaceBox(100f, 100f, 200f, 200f)
        val nudged = FaceBox(110f, 100f, 210f, 200f)
        val moved = FaceBox(400f, 100f, 500f, 200f)
        assertFalse(FaceFocus.differs(before, nudged, FaceFocus.REGION_MOVE_FRACTION, array.width))
        assertTrue(FaceFocus.differs(before, moved, FaceFocus.REGION_MOVE_FRACTION, array.width))
        assertTrue(FaceFocus.differs(null, before, FaceFocus.REPORT_MOVE_FRACTION))
        assertTrue(FaceFocus.differs(before, null, FaceFocus.REPORT_MOVE_FRACTION))
        assertFalse(FaceFocus.differs(null, null, FaceFocus.REPORT_MOVE_FRACTION))
    }

    @Test
    fun theTrackerKeepsAMissedFaceForAWhileThenDropsIt() {
        val tracker = FaceTracker(maxMissedFrames = 3)
        val face = FaceBox(1f, 1f, 2f, 2f)
        assertEquals(face, tracker.onFrame(face))
        assertEquals(face, tracker.onFrame(null))
        assertEquals(face, tracker.onFrame(null))
        assertNull(tracker.onFrame(null))
        assertNull(tracker.onFrame(null))
    }

    @Test
    fun resettingTheTrackerForgetsTheFace() {
        val tracker = FaceTracker()
        tracker.onFrame(FaceBox(1f, 1f, 2f, 2f))
        tracker.reset()
        assertNull(tracker.onFrame(null))
    }
}
