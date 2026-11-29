package com.camerakit.api.camera2.ext

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SteadinessGateTest {

    private val ms = 1_000_000L

    // 50 Hz samples, 20 ms apart, starting at [startMs].
    private fun SteadinessGate.feed(startMs: Long, count: Int, radPerSec: Float) {
        for (i in 0 until count) onSample((startMs + i * 20L) * ms, radPerSec)
    }

    @Test
    fun startsNotSteady() {
        assertFalse(SteadinessGate().isSteady)
    }

    @Test
    fun needsTheWholeHoldTime() {
        val gate = SteadinessGate(maxRadPerSec = 0.08f, holdNanos = 100 * ms)
        gate.feed(0, 5, 0.02f) // 0 to 80 ms
        assertFalse(gate.isSteady)
        gate.feed(100, 1, 0.02f) // the sample at 100 ms completes the hold
        assertTrue(gate.isSteady)
    }

    @Test
    fun aJoltBreaksTheHoldAndTheClockStartsAgain() {
        val gate = SteadinessGate(maxRadPerSec = 0.08f, holdNanos = 100 * ms)
        gate.feed(0, 7, 0.02f)
        assertTrue(gate.isSteady)

        gate.feed(140, 1, 0.5f)
        assertFalse(gate.isSteady)

        gate.feed(160, 5, 0.02f) // 160 to 240 ms: only 80 ms since the jolt
        assertFalse(gate.isSteady)
        gate.feed(260, 1, 0.02f)
        assertTrue(gate.isSteady)
    }

    @Test
    fun theLimitItselfCountsAsSteady() {
        val gate = SteadinessGate(maxRadPerSec = 0.08f, holdNanos = 20 * ms)
        gate.feed(0, 2, 0.08f)
        assertTrue(gate.isSteady)
    }

    @Test
    fun anUnreadableSampleCountsAsAJolt() {
        val gate = SteadinessGate(maxRadPerSec = 0.08f, holdNanos = 20 * ms)
        gate.feed(0, 3, 0.01f)
        assertTrue(gate.isSteady)
        gate.onSample(60 * ms, Float.NaN)
        assertFalse(gate.isSteady)
    }

    @Test
    fun resetForgetsEarlierSamples() {
        val gate = SteadinessGate(maxRadPerSec = 0.08f, holdNanos = 20 * ms)
        gate.feed(0, 3, 0.01f)
        assertTrue(gate.isSteady)
        gate.reset()
        assertFalse(gate.isSteady)
        // One quiet sample is not enough after a reset: the hold starts again.
        gate.feed(1000, 1, 0.01f)
        assertFalse(gate.isSteady)
    }
}
