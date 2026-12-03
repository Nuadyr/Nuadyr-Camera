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
    fun faceMustBeWithinTheRestingFocusRadius() {
        val atStart = FaceBox(0.45f, 0.45f, 0.55f, 0.55f)
        val nearStart = FaceBox(0.62f, 0.45f, 0.72f, 0.55f)
        val outsideRadius = FaceBox(0.64f, 0.45f, 0.74f, 0.55f)

        assertTrue(FaceFocus.isNearStartPoint(atStart, aspect = 1f))
        assertTrue(FaceFocus.isNearStartPoint(nearStart, aspect = 1f))
        assertFalse(FaceFocus.isNearStartPoint(outsideRadius, aspect = 1f))
    }

    @Test
    fun startRadiusUsesTheShorterPreviewDimension() {
        val nearTop = FaceBox(0.45f, 0.53f, 0.55f, 0.63f)
        val tooFarTowardTop = FaceBox(0.45f, 0.55f, 0.55f, 0.65f)

        // In a portrait preview (width / height = 0.5), vertical distance is scaled against the shorter width.
        assertTrue(FaceFocus.isNearStartPoint(nearTop, aspect = 0.5f))
        assertFalse(FaceFocus.isNearStartPoint(tooFarTowardTop, aspect = 0.5f))
    }

    @Test
    fun resettingTheTrackerAfterOneMissDropsTheFaceImmediately() {
        val tracker = FaceTracker(maxMissedFrames = 1)
        val face = FaceBox(0.4f, 0.4f, 0.6f, 0.6f)

        assertEquals(face, tracker.onFrame(face))
        assertNull(tracker.onFrame(null))
        assertNull(tracker.onFrame(null))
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

    @Test
    fun aFaceThatOnlyMovesIsHeldBackBetweenRequestsButOneFoundOrLostIsNot() {
        val face = FaceBox(100f, 100f, 200f, 200f)
        val moved = FaceBox(400f, 100f, 500f, 200f)
        assertTrue(FaceFocus.moveTooSoon(face, moved, FaceFocus.REGION_MIN_INTERVAL_MILLIS - 1))
        assertFalse(FaceFocus.moveTooSoon(face, moved, FaceFocus.REGION_MIN_INTERVAL_MILLIS))
        assertFalse(FaceFocus.moveTooSoon(null, moved, 0L))
        assertFalse(FaceFocus.moveTooSoon(face, null, 0L))
    }

    @Test
    fun pickKeepsTheFirstOfTwoFacesOfTheSameSize() {
        val first = FaceFocus.Candidate(FaceBox(0f, 0f, 100f, 100f), 80)
        val second = FaceFocus.Candidate(FaceBox(200f, 0f, 300f, 100f), 90)
        assertEquals(first.box, FaceFocus.pick(listOf(first, second)))
    }

    @Test
    fun theTrackerSaysWhetherItFollowsAFace() {
        val tracker = FaceTracker(maxMissedFrames = 1)
        assertFalse(tracker.hasFace)
        tracker.onFrame(FaceBox(1f, 1f, 2f, 2f))
        assertTrue(tracker.hasFace)
        tracker.onFrame(null)
        assertFalse(tracker.hasFace)
    }
}
