package com.camerakit.api.camera2.ext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BurstFramePickerTest {

    private fun frame(sharpness: Double, luma: Double = 60.0) = FrameStats(sharpness, luma)

    @Test
    fun anEmptyBurstHasNoFrame() {
        assertEquals(-1, BurstFramePicker.pickBest(emptyList()))
    }

    @Test
    fun aSingleFrameIsKept() {
        assertEquals(0, BurstFramePicker.pickBest(listOf(frame(0.1))))
    }

    @Test
    fun theSharpestFrameWins() {
        val frames = listOf(frame(0.10), frame(0.31), frame(0.22))
        assertEquals(1, BurstFramePicker.pickBest(frames))
    }

    @Test
    fun aTieKeepsTheFirstFrame() {
        val frames = listOf(frame(0.2), frame(0.2), frame(0.2))
        assertEquals(0, BurstFramePicker.pickBest(frames))
    }

    @Test
    fun aClearlyDarkerFrameIsNotACandidateEvenWhenSharper() {
        val frames = listOf(frame(0.20, luma = 60.0), frame(0.50, luma = 40.0), frame(0.25, luma = 58.0))
        assertEquals(2, BurstFramePicker.pickBest(frames))
    }

    @Test
    fun aFrameJustInsideTheBrightnessLimitCanStillWin() {
        val brightest = 60.0
        val edge = brightest * BurstFramePicker.MIN_BRIGHTNESS_RATIO
        val frames = listOf(frame(0.20, luma = brightest), frame(0.40, luma = edge))
        assertEquals(1, BurstFramePicker.pickBest(frames))
    }

    @Test
    fun theFirstFrameIsNeverReplacedByAWorseOne() {
        val frames = listOf(frame(0.40), frame(0.10), frame(0.39))
        assertEquals(0, BurstFramePicker.pickBest(frames))
    }

    @Test
    fun framesThatCouldNotBeMeasuredAreNeverPreferred() {
        val frames = listOf(FrameStats(-1.0, -1.0), frame(0.05), FrameStats(Double.NaN, 50.0))
        assertEquals(1, BurstFramePicker.pickBest(frames))
    }

    @Test
    fun ifNothingCouldBeMeasuredTheFirstFrameIsKept() {
        val frames = listOf(FrameStats(-1.0, -1.0), FrameStats(-1.0, -1.0))
        assertEquals(0, BurstFramePicker.pickBest(frames))
    }

    // ---- LumaMetrics

    private fun plane(width: Int, height: Int, value: (Int, Int) -> Int): ByteArray {
        val bytes = ByteArray(width * height)
        for (y in 0 until height) for (x in 0 until width) bytes[y * width + x] = value(x, y).toByte()
        return bytes
    }

    /** One pass of a 3 x 3 box blur, the smear of a shaky exposure in miniature. */
    private fun blur(source: ByteArray, width: Int, height: Int): ByteArray {
        return plane(width, height) { x, y ->
            var sum = 0
            var n = 0
            for (dy in -1..1) for (dx in -1..1) {
                val xx = (x + dx).coerceIn(0, width - 1)
                val yy = (y + dy).coerceIn(0, height - 1)
                sum += source[yy * width + xx].toInt() and 0xFF
                n++
            }
            sum / n
        }
    }

    @Test
    fun aBlurredPlaneScoresLowerThanTheSharpOne() {
        val w = 64
        val h = 48
        // Bars 4 pixels wide: plenty of hard edges.
        val sharp = plane(w, h) { x, _ -> if ((x / 4) % 2 == 0) 40 else 160 }
        val smeared = blur(blur(sharp, w, h), w, h)

        val sharpStats = LumaMetrics.measure(sharp, w, h)
        val smearStats = LumaMetrics.measure(smeared, w, h)

        assertTrue(sharpStats.sharpness > smearStats.sharpness * 2)
        assertEquals(sharpStats.meanLuma, smearStats.meanLuma, 3.0)
    }

    @Test
    fun aFlatPlaneHasNoSharpnessAndItsOwnMeanLuma() {
        val flat = plane(16, 16) { _, _ -> 90 }
        val stats = LumaMetrics.measure(flat, 16, 16)
        assertEquals(0.0, stats.sharpness, 1e-9)
        assertEquals(90.0, stats.meanLuma, 1e-9)
    }

    @Test
    fun sharpnessDoesNotJustFollowBrightness() {
        val w = 32
        val h = 32
        val dim = plane(w, h) { x, _ -> if ((x / 2) % 2 == 0) 20 else 40 }
        val bright = plane(w, h) { x, _ -> if ((x / 2) % 2 == 0) 40 else 80 }
        // Same pattern at twice the level: the normalised score of the two is the same.
        assertEquals(LumaMetrics.measure(dim, w, h).sharpness, LumaMetrics.measure(bright, w, h).sharpness, 0.02)
    }

    @Test
    fun aTinyOrShortPlaneIsMeasuredAsZeros() {
        assertEquals(FrameStats(0.0, 0.0), LumaMetrics.measure(ByteArray(4), 2, 2))
        assertEquals(FrameStats(0.0, 0.0), LumaMetrics.measure(ByteArray(10), 8, 8))
    }

    // ---- JpegBytes

    @Test
    fun jpegHeaderIsRecognised() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
        assertTrue(JpegBytes.hasJpegHeader(jpeg))
    }

    @Test
    fun otherBytesAreNotAJpeg() {
        assertFalse(JpegBytes.hasJpegHeader(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A)))
        assertFalse(JpegBytes.hasJpegHeader(ByteArray(0)))
        assertFalse(JpegBytes.hasJpegHeader(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
    }
}
