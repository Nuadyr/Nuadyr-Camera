package com.camerakit.api.camera2.ext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JpegWarmupTest {

    @Test
    fun theFirstJpegAfterTheWarmupStartedIsTheWarmupsAndOnlyThat() {
        val warmup = JpegWarmup()
        warmup.begin(nowMillis = 1_000)

        assertTrue(warmup.isRunning)
        assertTrue(warmup.expectsImage)
        assertTrue(warmup.onImage(1_200))
        // Every later JPEG is a real shot's, delivered as usual.
        assertFalse(warmup.expectsImage)
        assertFalse(warmup.onImage(1_300))
    }

    @Test
    fun itIsOverWhenBothTheResultAndTheJpegHaveArrivedInEitherOrder() {
        val first = JpegWarmup()
        first.begin(0)
        first.onResult(true, 100)
        assertTrue(first.isRunning)
        first.onImage(150)
        assertFalse(first.isRunning)
        assertEquals(150L, first.durationMillis)

        val second = JpegWarmup()
        second.begin(0)
        second.onImage(100)
        assertTrue(second.isRunning)
        second.onResult(true, 180)
        assertFalse(second.isRunning)
        assertEquals(180L, second.durationMillis)
    }

    @Test
    fun aFailedWarmupStillWaitsForNoJpeg() {
        val warmup = JpegWarmup()
        warmup.begin(0)

        warmup.onResult(succeeded = false, nowMillis = 90)

        assertFalse(warmup.isRunning)
        assertFalse(warmup.expectsImage)
        assertFalse(warmup.onImage(100))
    }

    @Test
    fun abandoningLetsAShotGoAheadAndDropsNothingElse() {
        val warmup = JpegWarmup()
        warmup.begin(0)
        warmup.abandon(4_000)

        assertFalse(warmup.isRunning)
        assertFalse(warmup.expectsImage)
        assertFalse(warmup.onImage(4_100))
        assertEquals(4_000L, warmup.durationMillis)
    }

    @Test
    fun itRunsOncePerSessionUntilItIsReset() {
        val warmup = JpegWarmup()
        assertFalse(warmup.hasRun)
        warmup.begin(0)
        warmup.onResult(true, 10)
        warmup.onImage(20)
        assertTrue(warmup.hasRun)

        warmup.reset()

        assertFalse(warmup.hasRun)
        assertFalse(warmup.isRunning)
        assertFalse(warmup.onImage(30))
    }

    @Test
    fun aResetInTheMiddleForgetsTheOldWarmup() {
        val warmup = JpegWarmup()
        warmup.begin(0)
        warmup.reset()

        // The JPEG of a warm-up from the session that is gone is not recognised: nothing is dropped by mistake.
        assertFalse(warmup.onImage(50))
    }

    @Test
    fun aResultOrImageOutsideAWarmupChangesNothing() {
        val warmup = JpegWarmup()
        warmup.onResult(true, 5)
        assertFalse(warmup.onImage(6))
        assertFalse(warmup.isRunning)
        assertFalse(warmup.hasRun)
    }
}
