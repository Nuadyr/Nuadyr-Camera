package com.camerakit.api.camera2.ext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LatencyTrackerTest {

    private val frame30 = 33_333_333L

    private fun LatencyTracker.preview(frames: Int, intervalNs: Long = frame30) {
        var ts = 1_000_000_000L
        repeat(frames) {
            onFrame(ts)
            ts += intervalNs
        }
    }

    @Test
    fun timeToFirstFrameIsReportedOncePerOpen() {
        val tracker = LatencyTracker()
        tracker.onOpenStart(1_000)

        assertEquals(420L, tracker.onFirstFrame(1_420))
        assertNull(tracker.onFirstFrame(1_500))
        assertEquals(420L, tracker.timeToFirstFrameMillis)

        tracker.onOpenStart(5_000)
        assertEquals(300L, tracker.onFirstFrame(5_300))
    }

    @Test
    fun theFrameIntervalFollowsTheSensorTimestamps() {
        val tracker = LatencyTracker()
        tracker.preview(30)
        assertEquals(33.3f, tracker.frameIntervalMillis, 0.5f)

        // The viewfinder slows down in the dark.
        tracker.preview(40, intervalNs = 100_000_000L)
        assertEquals(100f, tracker.frameIntervalMillis, 3f)
    }

    @Test
    fun aStallOrALongExposureIsNotTheFrameCadence() {
        val tracker = LatencyTracker()
        tracker.preview(10)
        val before = tracker.frameIntervalMillis

        tracker.onFrame(10_000_000_000L)
        tracker.onFrame(12_000_000_000L) // two seconds later

        assertEquals(before, tracker.frameIntervalMillis, 0.001f)
    }

    @Test
    fun theShutterLagIsSplitIntoItsSteps() {
        val tracker = LatencyTracker()
        tracker.onShutterPressed(10_000)
        tracker.onStillFired(10_300)
        tracker.onStillFired(10_350) // a second call in the same shot does not move it
        tracker.onStillResult(10_450)
        val lag = tracker.onJpegDelivered(10_520)!!

        assertEquals(1, lag.shotNumber)
        assertEquals(300L, lag.pressToFire)
        assertEquals(150L, lag.fireToResult)
        assertEquals(70L, lag.resultToJpeg)
        assertEquals(520L, lag.total)
        // Nothing is timed until the next press.
        assertNull(tracker.onJpegDelivered(11_000))
        tracker.onShutterPressed(12_000)
        assertEquals(2, tracker.onJpegDelivered(12_100)!!.shotNumber)
    }

    @Test
    fun withNothingLearnedTheTimeoutIsTheOldFrameCountInTime() {
        val tracker = LatencyTracker()
        // No frames seen: 40 frames at 30 fps.
        assertEquals(1_320L, tracker.precaptureTimeoutMillis())

        // In the dark at 10 fps the same 40 frames are 4 seconds, as before.
        tracker.preview(30, intervalNs = 100_000_000L)
        assertTrue(tracker.precaptureTimeoutMillis() in 3_500L..4_000L)
    }

    @Test
    fun aCameraThatAnswersQuicklyGetsAShortTimeout() {
        val tracker = LatencyTracker()
        tracker.preview(30)
        repeat(3) {
            tracker.onPrecaptureTriggered(1_000)
            tracker.onPrecaptureAck(1_080)
        }

        val timeout = tracker.precaptureTimeoutMillis()
        assertTrue("was $timeout", timeout in 250L..400L)
        assertTrue(timeout < 1_320L)
    }

    @Test
    fun theLearnedTimeoutIsNeverLongerThanTheStartingOne() {
        val tracker = LatencyTracker()
        tracker.preview(30)
        val starting = tracker.precaptureTimeoutMillis()
        repeat(3) {
            tracker.onPrecaptureTriggered(0)
            tracker.onPrecaptureAck(2_000) // a very slow camera
        }

        assertEquals(starting, tracker.precaptureTimeoutMillis())
    }

    @Test
    fun aCameraThatNeverAnswersWhileSettledIsNotWaitedFor() {
        val tracker = LatencyTracker()
        tracker.preview(30)
        val starting = tracker.precaptureTimeoutMillis()

        tracker.onPrecaptureTimeout(settled = true)
        assertEquals("one miss is not yet trusted", starting, tracker.precaptureTimeoutMillis())
        tracker.onPrecaptureTimeout(settled = true)

        val timeout = tracker.precaptureTimeoutMillis()
        assertTrue("was $timeout", timeout in 250L..250L + 100L)
    }

    @Test
    fun aTimeoutWhileTheExposureWasStillSearchingMakesTheNextOneLonger() {
        val tracker = LatencyTracker()
        tracker.preview(30)
        val starting = tracker.precaptureTimeoutMillis()

        tracker.onPrecaptureTimeout(settled = false)
        assertEquals(starting * 2, tracker.precaptureTimeoutMillis())
        tracker.onPrecaptureTimeout(settled = false)
        assertEquals(minOf(starting * 4, LatencyTracker.SLOW_MAX_MILLIS), tracker.precaptureTimeoutMillis())
        tracker.onPrecaptureTimeout(settled = false)
        // Two doublings at most, and never beyond the ceiling.
        assertEquals(minOf(starting * 4, LatencyTracker.SLOW_MAX_MILLIS), tracker.precaptureTimeoutMillis())
    }

    @Test
    fun anAnswerClearsWhatWasLearnedFromMisses() {
        val tracker = LatencyTracker()
        tracker.preview(30)
        val starting = tracker.precaptureTimeoutMillis()
        tracker.onPrecaptureTimeout(true)
        tracker.onPrecaptureTimeout(true)

        tracker.onPrecaptureTriggered(0)
        assertEquals(50L, tracker.onPrecaptureAck(50))

        assertEquals(starting, tracker.precaptureTimeoutMillis())
    }

    @Test
    fun anAnswerWithoutATriggerIsIgnored() {
        assertNull(LatencyTracker().onPrecaptureAck(100))
    }

    @Test
    fun whatWasLearnedSurvivesAnotherLaunch() {
        val tracker = LatencyTracker()
        tracker.preview(30)
        repeat(3) {
            tracker.onPrecaptureTriggered(0)
            tracker.onPrecaptureAck(70)
        }
        tracker.onPrecaptureTimeout(true)

        val restored = LatencyTracker()
        restored.restore(tracker.snapshot())

        assertEquals(tracker.frameIntervalMillis, restored.frameIntervalMillis, 0.001f)
        assertEquals(tracker.precaptureTimeoutMillis(), restored.precaptureTimeoutMillis())
        assertEquals(tracker.snapshot(), restored.snapshot())
    }

    @Test
    fun aDamagedSnapshotIsIgnored() {
        val tracker = LatencyTracker()
        tracker.preview(30)
        val before = tracker.snapshot()

        tracker.restore("garbage")
        tracker.restore("v1;frame=abc;skip=x")
        tracker.restore(null)
        tracker.restore("")

        assertNotNull(tracker.snapshot())
        assertEquals(before.substringAfter("frame="), tracker.snapshot().substringAfter("frame="))
    }
}
