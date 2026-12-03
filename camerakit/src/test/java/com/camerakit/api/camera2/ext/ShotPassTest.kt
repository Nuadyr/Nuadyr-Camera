package com.camerakit.api.camera2.ext

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ShotPassTest {

    private val none = ShotPass.Options(microContrast = false, poissonNoise = false, chroma422 = false, seed = 1L)
    private val contrastOnly = none.copy(microContrast = true)
    private val noiseOnly = none.copy(poissonNoise = true)
    private val chromaOnly = none.copy(chroma422 = true)

    private fun image(width: Int, height: Int, pixel: (x: Int, y: Int) -> IntArray): ByteArray {
        val rgba = ByteArray(width * height * 4)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val (r, g, b) = pixel(x, y)
                val p = (y * width + x) * 4
                rgba[p] = r.toByte()
                rgba[p + 1] = g.toByte()
                rgba[p + 2] = b.toByte()
                rgba[p + 3] = 0xFF.toByte()
            }
        }
        return rgba
    }

    private fun ByteArray.channel(width: Int, x: Int, y: Int, c: Int): Int = this[(y * width + x) * 4 + c].toInt() and 0xFF

    private fun grey(v: Int) = intArrayOf(v, v, v)

    @Test
    fun theDefaultsRunEveryStageAndTheMasterSwitchIsOn() {
        assertTrue(ShotPass.ENABLED)
        val options = ShotPass.Options()
        assertTrue(options.microContrast)
        assertTrue(options.poissonNoise)
        assertTrue(options.chroma422)
    }

    @Test
    fun withEveryStageOffNothingChanges() {
        val rgba = image(8, 8) { x, y -> intArrayOf(x * 30, y * 30, 7) }
        val before = rgba.copyOf()
        assertTrue(ShotPass.apply(rgba, 8, 8, none))
        assertArrayEquals(before, rgba)
    }

    @Test
    fun aSizeThatDoesNotFitTheArrayIsRefusedAndLeavesTheArrayAlone() {
        val rgba = ByteArray(16) { 100 }
        val before = rgba.copyOf()
        assertFalse(ShotPass.apply(rgba, 3, 3))
        assertFalse(ShotPass.apply(rgba, 0, 4))
        assertFalse(ShotPass.apply(rgba, 4, -1))
        assertArrayEquals(before, rgba)
    }

    // ---- micro contrast ----------------------------------------------------------------------------------------

    @Test
    fun microContrastLeavesFlatAreasAlone() {
        val rgba = image(20, 20) { _, _ -> intArrayOf(90, 120, 150) }
        val before = rgba.copyOf()
        ShotPass.apply(rgba, 20, 20, contrastOnly)
        assertArrayEquals(before, rgba)
    }

    @Test
    fun microContrastSteepensAnEdgeAndLeavesTheFarSidesAlone() {
        val width = 40
        val rgba = image(width, 12) { x, _ -> grey(if (x < 20) 100 else 140) }
        ShotPass.apply(rgba, width, 12, contrastOnly)

        // Beside the edge the dark side gets darker and the bright side brighter.
        assertTrue(rgba.channel(width, 19, 6, 0) < 100)
        assertTrue(rgba.channel(width, 20, 6, 0) > 140)
        // Further than the radius from the edge nothing moved.
        assertEquals(100, rgba.channel(width, 10, 6, 0))
        assertEquals(140, rgba.channel(width, 30, 6, 0))
    }

    @Test
    fun microContrastNeverMovesALumaValueByMoreThanTheLimit() {
        val width = 30
        val rgba = image(width, 10) { x, _ -> grey(if (x < 15) 20 else 230) }
        ShotPass.apply(rgba, width, 10, contrastOnly)
        for (x in 0 until width) {
            val expected = if (x < 15) 20 else 230
            assertTrue(abs(rgba.channel(width, x, 5, 0) - expected) <= ShotPass.MICRO_CONTRAST_MAX_DELTA)
        }
    }

    @Test
    fun microContrastMovesRedGreenAndBlueTogetherAndKeepsAlpha() {
        val width = 30
        val rgba = image(width, 10) { x, _ -> if (x < 15) intArrayOf(80, 100, 120) else intArrayOf(120, 140, 160) }
        val before = rgba.copyOf()
        ShotPass.apply(rgba, width, 10, contrastOnly)
        for (x in 0 until width) {
            val dr = rgba.channel(width, x, 5, 0) - before.channel(width, x, 5, 0)
            assertEquals(dr, rgba.channel(width, x, 5, 1) - before.channel(width, x, 5, 1))
            assertEquals(dr, rgba.channel(width, x, 5, 2) - before.channel(width, x, 5, 2))
            assertEquals(255, rgba.channel(width, x, 5, 3))
        }
    }

    @Test
    fun microContrastNeverLeavesTheByteRange() {
        val width = 24
        val rgba = image(width, 8) { x, _ -> grey(if (x % 2 == 0) 0 else 255) }
        assertTrue(ShotPass.apply(rgba, width, 8, contrastOnly))
        for (x in 0 until width) {
            val v = rgba.channel(width, x, 4, 0)
            assertTrue(v in 0..255)
        }
    }

    @Test
    fun microContrastWorksOnAnImageSmallerThanItsWindow() {
        val rgba = image(2, 2) { x, y -> grey(50 + 100 * ((x + y) % 2)) }
        assertTrue(ShotPass.apply(rgba, 2, 2, contrastOnly))
        val single = image(1, 1) { _, _ -> grey(77) }
        assertTrue(ShotPass.apply(single, 1, 1, contrastOnly))
        assertEquals(77, single.channel(1, 0, 0, 0))
    }

    // ---- Poisson noise -----------------------------------------------------------------------------------------

    @Test
    fun poissonNoiseOfAUniformPictureHasTheValueAsMeanAndVariance() {
        val width = 100
        val height = 100
        val level = 100
        val rgba = image(width, height) { _, _ -> grey(level) }
        assertTrue(ShotPass.apply(rgba, width, height, noiseOnly))

        var sum = 0.0
        var sumSquares = 0.0
        var count = 0
        for (i in 0 until width * height) {
            for (c in 0 until 3) {
                val v = (rgba[i * 4 + c].toInt() and 0xFF).toDouble()
                sum += v
                sumSquares += v * v
                count++
            }
        }
        val mean = sum / count
        val variance = sumSquares / count - mean * mean
        assertEquals(level.toDouble(), mean, 0.5)
        assertEquals(level.toDouble(), variance, 15.0)
    }

    @Test
    fun poissonNoiseSpreadGrowsWithTheValue() {
        fun spread(level: Int): Double {
            val rgba = image(80, 80) { _, _ -> grey(level) }
            ShotPass.apply(rgba, 80, 80, noiseOnly)
            val values = (0 until 80 * 80).map { (rgba[it * 4].toInt() and 0xFF).toDouble() }
            val mean = values.average()
            return Math.sqrt(values.map { (it - mean) * (it - mean) }.average())
        }
        val dim = spread(16)
        val mid = spread(64)
        val bright = spread(200)
        assertTrue(dim < mid && mid < bright)
        assertEquals(4.0, dim, 0.5)
        assertEquals(8.0, mid, 0.8)
    }

    @Test
    fun poissonNoiseKeepsBlackBlackAndAlphaOpaqueAndStaysInRange() {
        val rgba = image(30, 30) { x, _ -> if (x < 15) grey(0) else grey(255) }
        assertTrue(ShotPass.apply(rgba, 30, 30, noiseOnly))
        for (y in 0 until 30) {
            for (x in 0 until 30) {
                if (x < 15) {
                    for (c in 0 until 3) assertEquals(0, rgba.channel(30, x, y, c))
                }
                assertEquals(255, rgba.channel(30, x, y, 3))
            }
        }
        // 255 is cut off, never wrapped to something small: the bright half stays bright.
        var bright = 0.0
        var n = 0
        for (y in 0 until 30) for (x in 15 until 30) { bright += rgba.channel(30, x, y, 0); n++ }
        assertTrue(bright / n > 235)
    }

    @Test
    fun theSameSeedGivesTheSamePictureAndAnotherSeedAnotherOne() {
        fun run(seed: Long): ByteArray {
            val rgba = image(32, 32) { x, y -> grey(40 + x + y) }
            ShotPass.apply(rgba, 32, 32, noiseOnly.copy(seed = seed))
            return rgba
        }
        assertArrayEquals(run(7L), run(7L))
        assertFalse(run(7L).contentEquals(run(8L)))
    }

    // ---- 4:2:2 chroma ------------------------------------------------------------------------------------------

    private fun chromaOf(rgba: ByteArray, width: Int, x: Int, y: Int): Pair<Int, Int> {
        val r = rgba.channel(width, x, y, 0)
        val g = rgba.channel(width, x, y, 1)
        val b = rgba.channel(width, x, y, 2)
        val cb = (((-43 * r - 85 * g + 128 * b + 128) shr 8) + 128).coerceIn(0, 255)
        val cr = (((128 * r - 107 * g - 21 * b + 128) shr 8) + 128).coerceIn(0, 255)
        return cb to cr
    }

    private fun lumaOf(rgba: ByteArray, width: Int, x: Int, y: Int): Int {
        return (77 * rgba.channel(width, x, y, 0) + 150 * rgba.channel(width, x, y, 1) +
                29 * rgba.channel(width, x, y, 2) + 128) shr 8
    }

    @Test
    fun greyStaysExactlyGrey() {
        val rgba = image(6, 4) { x, y -> grey(x * 40 + y) }
        val before = rgba.copyOf()
        ShotPass.apply(rgba, 6, 4, chromaOnly)
        assertArrayEquals(before, rgba)
    }

    @Test
    fun aHorizontalPairSharesOneChromaAndKeepsItsOwnLuma() {
        val rgba = image(4, 2) { x, _ -> if (x % 2 == 0) intArrayOf(220, 30, 30) else intArrayOf(30, 30, 220) }
        val before = rgba.copyOf()
        ShotPass.apply(rgba, 4, 2, chromaOnly)

        for (y in 0 until 2) {
            for (pairStart in intArrayOf(0, 2)) {
                val a = chromaOf(rgba, 4, pairStart, y)
                val b = chromaOf(rgba, 4, pairStart + 1, y)
                // After the round trip to RGB the two chromas agree to within the rounding of 8-bit arithmetic.
                assertTrue(abs(a.first - b.first) <= 2 && abs(a.second - b.second) <= 2)
            }
            for (x in 0 until 4) {
                assertTrue(abs(lumaOf(rgba, 4, x, y) - lumaOf(before, 4, x, y)) <= 2)
            }
        }
        // The pair really lost its colour difference: red and blue no longer differ in red/blue by much.
        assertTrue(abs(rgba.channel(4, 0, 0, 0) - rgba.channel(4, 1, 0, 0)) < 40)
    }

    @Test
    fun chromaKeepsFullVerticalResolution() {
        val rgba = image(4, 2) { _, y -> if (y == 0) intArrayOf(220, 30, 30) else intArrayOf(30, 30, 220) }
        ShotPass.apply(rgba, 4, 2, chromaOnly)
        // Two rows of different colour stay different, within every column.
        for (x in 0 until 4) {
            assertTrue(rgba.channel(4, x, 0, 0) > 150)
            assertTrue(rgba.channel(4, x, 1, 2) > 150)
        }
    }

    @Test
    fun anOddWidthKeepsItsLastColumn() {
        val rgba = image(3, 1) { x, _ -> if (x == 2) intArrayOf(200, 40, 40) else intArrayOf(40, 40, 200) }
        val ok = ShotPass.apply(rgba, 3, 1, chromaOnly)
        assertTrue(ok)
        // The lone last pixel keeps its own chroma, so it stays clearly red.
        assertTrue(rgba.channel(3, 2, 0, 0) > rgba.channel(3, 2, 0, 2) + 100)
    }

    @Test
    fun theWholePassRunsOnARealisticSizeAndKeepsAlpha() {
        val width = 257
        val height = 193
        val rgba = image(width, height) { x, y -> intArrayOf((x * 3) and 0xFF, (y * 5) and 0xFF, (x + y) and 0xFF) }
        assertTrue(ShotPass.apply(rgba, width, height, ShotPass.Options(seed = 42L)))
        for (i in 0 until width * height) assertEquals(255, rgba[i * 4 + 3].toInt() and 0xFF)
        assertNotEquals(0, rgba.count { it.toInt() != 0 })
    }

    // ---- parallel bands and the separable blur ----------------------------------------------------------------

    /** The micro contrast as one direct 2D convolution, as the pass was first written: the reference. */
    private fun directMicroContrast(rgba: ByteArray, width: Int, height: Int): ByteArray {
        val radius = ShotPass.MICRO_CONTRAST_RADIUS
        val size = 2 * radius + 1
        val sigma = ShotPass.MICRO_CONTRAST_SIGMA
        val kernel = FloatArray(size * size)
        var total = 0f
        for (ky in -radius..radius) for (kx in -radius..radius) {
            val w = Math.exp((-(kx * kx + ky * ky) / (2f * sigma * sigma)).toDouble()).toFloat()
            kernel[(ky + radius) * size + kx + radius] = w
            total += w
        }
        for (i in kernel.indices) kernel[i] /= total
        val luma = FloatArray(width * height) { i ->
            val p = i * 4
            (77f * (rgba[p].toInt() and 0xFF) + 150f * (rgba[p + 1].toInt() and 0xFF) + 29f * (rgba[p + 2].toInt() and 0xFF)) / 256f
        }
        val out = rgba.copyOf()
        for (y in 0 until height) for (x in 0 until width) {
            var sum = 0f
            for (ky in -radius..radius) for (kx in -radius..radius) {
                sum += kernel[(ky + radius) * size + kx + radius] *
                        luma[(y + ky).coerceIn(0, height - 1) * width + (x + kx).coerceIn(0, width - 1)]
            }
            val delta = ((luma[y * width + x] - sum) * ShotPass.MICRO_CONTRAST_AMOUNT).toInt()
                .coerceIn(-ShotPass.MICRO_CONTRAST_MAX_DELTA, ShotPass.MICRO_CONTRAST_MAX_DELTA)
            val p = (y * width + x) * 4
            for (c in 0 until 3) out[p + c] = ((out[p + c].toInt() and 0xFF) + delta).coerceIn(0, 255).toByte()
        }
        return out
    }

    @Test
    fun theSeparableBlurMatchesTheDirectConvolutionAcrossBandBoundaries() {
        // 150 rows is three bands, so rows 63/64 and 127/128 are band edges; the picture is rough on purpose.
        val width = 37
        val height = 150
        val rgba = image(width, height) { x, y ->
            val v = ((x * 73 + y * 151 + (x * y) % 17 * 29) % 256)
            intArrayOf(v, (v * 3) % 256, (255 - v))
        }
        val expected = directMicroContrast(rgba, width, height)
        ShotPass.apply(rgba, width, height, contrastOnly)
        // Float rounding may move a value by one level where the boost sits on a whole number; never more.
        for (i in rgba.indices) {
            assertTrue("byte $i", abs((rgba[i].toInt() and 0xFF) - (expected[i].toInt() and 0xFF)) <= 1)
        }
    }

    @Test
    fun theNoiseOfASeedDoesNotDependOnHowTheBandsAreScheduled() {
        fun run(): ByteArray {
            val rgba = image(16, 200) { x, y -> grey(30 + (x + y) % 200) }
            ShotPass.apply(rgba, 16, 200, ShotPass.Options(seed = 99L))
            return rgba
        }
        assertArrayEquals(run(), run())
    }
}
