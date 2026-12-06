package com.camerakit.api.camera2.ext

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ShotPassTest {

    private val none = ShotPass.Options(denoise = false, microContrast = false, chroma422 = false)
    private val contrastOnly = none.copy(microContrast = true)
    private val denoiseOnly = none.copy(denoise = true)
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
        assertTrue(options.denoise)
        assertTrue(options.microContrast)
        assertEquals(null, options.noiseSigma)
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

    // ---- Automatic denoise -------------------------------------------------------------------------------------

    /** A small deterministic noise source (no java.util.Random state shared between tests). */
    private class Noise(seed: Long) {
        private val random = java.util.Random(seed)
        fun gaussian() = random.nextGaussian()
    }

    /** Smooth grey ramp with Gaussian noise whose spread follows the square root of the level (Poisson-like). */
    private fun noisyRamp(width: Int, height: Int, spreadAt128: Double, seed: Long): Pair<ByteArray, ByteArray> {
        val noise = Noise(seed)
        val clean = image(width, height) { x, _ -> grey(50 + 150 * x / width) }
        val noisy = clean.copyOf()
        for (i in 0 until width * height) {
            val level = clean[i * 4].toInt() and 0xFF
            val delta = noise.gaussian() * spreadAt128 * Math.sqrt(level / 128.0)
            for (c in 0 until 3) {
                noisy[i * 4 + c] = Math.round(level + delta).toInt().coerceIn(0, 255).toByte()
            }
        }
        return clean to noisy
    }

    private fun rmse(a: ByteArray, b: ByteArray, count: Int): Double {
        var sum = 0.0
        for (i in 0 until count) {
            val d = (a[i * 4].toInt() and 0xFF) - (b[i * 4].toInt() and 0xFF)
            sum += d * d
        }
        return Math.sqrt(sum / count)
    }

    @Test
    fun theNoiseLevelIsMeasuredFromTheLaplacianMedianAndFollowsTheRealNoise() {
        // Stabilised level = spread / sqrt(128) at mid grey: 2 -> 0.18, 4 -> 0.35, 8 -> 0.71.
        for ((spread, expected) in listOf(2.0 to 0.177, 4.0 to 0.354, 8.0 to 0.707)) {
            val (_, noisy) = noisyRamp(200, 150, spread, 3L)
            val level = ShotPass.estimateNoise(noisy, 200, 150)!!.toDouble()
            assertEquals(expected, level, expected * 0.15)
        }
    }

    @Test
    fun edgesAndTextureDoNotInflateTheMeasuredLevel() {
        val (_, plain) = noisyRamp(200, 150, 4.0, 5L)
        val busy = plain.copyOf()
        for (y in 0 until 150) {
            for (x in 0 until 200) {
                // A sparse hard vertical line on top of the noise: strong responses, but only a few of them.
                if (x % 40 == 0) {
                    for (c in 0 until 3) {
                        busy[(y * 200 + x) * 4 + c] = ((busy[(y * 200 + x) * 4 + c].toInt() and 0xFF) + 60).coerceIn(0, 255).toByte()
                    }
                }
            }
        }
        val a = ShotPass.estimateNoise(plain, 200, 150)!!.toDouble()
        val b = ShotPass.estimateNoise(busy, 200, 150)!!.toDouble()
        assertEquals(a, b, a * 0.1)
    }

    @Test
    fun aPictureWithNothingToMeasureHasNoLevelAndIsLeftAlone() {
        val white = image(40, 40) { _, _ -> grey(255) }
        val before = white.copyOf()
        assertEquals(null, ShotPass.estimateNoise(white, 40, 40))
        assertTrue(ShotPass.apply(white, 40, 40, denoiseOnly))
        assertArrayEquals(before, white)
        assertEquals(null, ShotPass.estimateNoise(ByteArray(2 * 2 * 4), 2, 2))
    }

    @Test
    fun aCleanPictureIsNotTouched() {
        val clean = image(60, 40) { x, y -> grey(40 + x + y) }
        val before = clean.copyOf()
        assertTrue(ShotPass.apply(clean, 60, 40, denoiseOnly))
        assertArrayEquals(before, clean)
    }

    @Test
    fun theStrengthRisesWithTheMeasuredLevelAndIsCapped() {
        assertEquals(0f, ShotPass.denoiseAmount(0f), 0f)
        assertEquals(0f, ShotPass.denoiseAmount(ShotPass.CLEAN_SIGMA), 0f)
        val mid = ShotPass.denoiseAmount((ShotPass.CLEAN_SIGMA + ShotPass.FULL_SIGMA) / 2)
        assertTrue(mid > 0f && mid < ShotPass.DENOISE_MAX_AMOUNT)
        assertEquals(ShotPass.DENOISE_MAX_AMOUNT, ShotPass.denoiseAmount(ShotPass.FULL_SIGMA), 1e-6f)
        assertEquals(ShotPass.DENOISE_MAX_AMOUNT, ShotPass.denoiseAmount(5f), 1e-6f)
    }

    @Test
    fun aNoisyPictureComesOutCloserToTheCleanOneOnEveryTone() {
        val (clean, noisy) = noisyRamp(200, 150, 6.0, 9L)
        val out = noisy.copyOf()
        assertTrue(ShotPass.apply(out, 200, 150, denoiseOnly))
        assertTrue(rmse(clean, out, 200 * 150) < rmse(clean, noisy, 200 * 150) * 0.7)
        // Both a dark and a bright column improve, so the model is not tuned to one tone.
        for (x in listOf(20, 180)) {
            var before = 0.0
            var after = 0.0
            for (y in 0 until 150) {
                val c = clean.channel(200, x, y, 0)
                before += Math.pow((noisy.channel(200, x, y, 0) - c).toDouble(), 2.0)
                after += Math.pow((out.channel(200, x, y, 0) - c).toDouble(), 2.0)
            }
            assertTrue(after < before)
        }
    }

    @Test
    fun aHardEdgeKeepsItsStepWhileTheNoiseOnEachSideIsReduced() {
        val noise = Noise(11L)
        val width = 120
        val height = 80
        val rgba = image(width, height) { x, _ -> grey(if (x < 60) 60 else 190) }
        for (i in 0 until width * height) {
            val d = Math.round(noise.gaussian() * 6.0).toInt()
            for (c in 0 until 3) rgba[i * 4 + c] = ((rgba[i * 4 + c].toInt() and 0xFF) + d).coerceIn(0, 255).toByte()
        }
        assertTrue(ShotPass.apply(rgba, width, height, denoiseOnly))
        var left = 0.0
        var right = 0.0
        for (y in 10 until 70) {
            left += rgba.channel(width, 56, y, 0)
            right += rgba.channel(width, 63, y, 0)
        }
        // Next to the edge, neither side is pulled toward the other.
        assertEquals(60.0, left / 60, 4.0)
        assertEquals(190.0, right / 60, 4.0)
    }

    @Test
    fun aFinePatternMuchStrongerThanTheNoiseSurvives() {
        val (_, noisy) = noisyRamp(200, 150, 3.0, 13L)
        for (y in 0 until 150) {
            for (x in 0 until 200) {
                if (y / 2 % 2 == 0) {
                    for (c in 0 until 3) {
                        noisy[(y * 200 + x) * 4 + c] = ((noisy[(y * 200 + x) * 4 + c].toInt() and 0xFF) + 40).coerceIn(0, 255).toByte()
                    }
                }
            }
        }
        val out = noisy.copyOf()
        ShotPass.apply(out, 200, 150, denoiseOnly)
        var lines = 0.0
        var gaps = 0.0
        for (y in 20 until 130) {
            for (x in 20 until 180) {
                if (y / 2 % 2 == 0) lines += out.channel(200, x, y, 0) else gaps += out.channel(200, x, y, 0)
            }
        }
        // About half of the 40 level pattern is left on a smooth ramp: it is detail, not noise.
        assertTrue((lines - gaps) / (110 * 160 / 2.0) > 15.0)
    }

    @Test
    fun aGivenLevelIsUsedAsIsAndTheSameInputAlwaysGivesTheSameOutput() {
        val (_, noisy) = noisyRamp(100, 80, 6.0, 17L)
        val first = noisy.copyOf()
        val second = noisy.copyOf()
        ShotPass.apply(first, 100, 80, denoiseOnly)
        ShotPass.apply(second, 100, 80, denoiseOnly)
        assertArrayEquals(first, second)

        val measured = ShotPass.estimateNoise(noisy, 100, 80)
        val shared = noisy.copyOf()
        ShotPass.apply(shared, 100, 80, denoiseOnly.copy(noiseSigma = measured))
        assertArrayEquals(first, shared)

        val off = noisy.copyOf()
        ShotPass.apply(off, 100, 80, denoiseOnly.copy(noiseSigma = 0f))
        assertArrayEquals(noisy, off)
    }

    @Test
    fun theGainIsTheShotsIsoOverTheLowestIsoOfItsLensAndUnknownWhenEitherIsMissing() {
        assertEquals(8.8f, ShotPass.isoGain(880, 100)!!, 1e-4f)
        assertEquals(17.6f, ShotPass.isoGain(880, 50)!!, 1e-4f)
        assertNull(ShotPass.isoGain(0, 100))
        assertNull(ShotPass.isoGain(880, 0))
        assertNull(ShotPass.isoGain(-1, 100))
    }

    @Test
    fun theIsoLevelIsCleanAtGainOneGrowsWithTheSquareRootAndIsCapped() {
        assertEquals(ShotPass.CLEAN_SIGMA, ShotPass.isoNoiseSigma(1f)!!, 1e-6f)
        assertEquals(ShotPass.CLEAN_SIGMA * 2f, ShotPass.isoNoiseSigma(4f)!!, 1e-6f)
        assertEquals(ShotPass.MAX_SIGMA, ShotPass.isoNoiseSigma(1_000_000f)!!, 0f)
        assertNull(ShotPass.isoNoiseSigma(0f))
        assertNull(ShotPass.isoNoiseSigma(Float.NaN))
        assertNull(ShotPass.isoNoiseSigma(Float.POSITIVE_INFINITY))
    }

    @Test
    fun theLevelUsedIsTheLargerOfTheMeasuredAndTheIsoLevel() {
        assertEquals(0.3f, ShotPass.usedSigma(0.3f, 0.1f)!!, 0f)
        assertEquals(0.3f, ShotPass.usedSigma(0.1f, 0.3f)!!, 0f)
        assertEquals(0.1f, ShotPass.usedSigma(0.1f, null)!!, 0f)
        assertEquals(0.3f, ShotPass.usedSigma(null, 0.3f)!!, 0f)
        assertNull(ShotPass.usedSigma(null, null))
    }

    @Test
    fun aHighIsoDenoisesAPictureThatMeasuresCleanAndALowIsoLeavesItAlone() {
        val (_, quiet) = noisyRamp(200, 150, 0.4, 23L)
        assertTrue(ShotPass.estimateNoise(quiet, 200, 150)!! <= ShotPass.CLEAN_SIGMA)

        val withoutIso = quiet.copyOf()
        ShotPass.apply(withoutIso, 200, 150, denoiseOnly)
        assertArrayEquals(quiet, withoutIso)

        val lowIso = quiet.copyOf()
        ShotPass.apply(lowIso, 200, 150, denoiseOnly.copy(isoGain = 1f))
        assertArrayEquals(quiet, lowIso)

        val highIso = quiet.copyOf()
        ShotPass.apply(highIso, 200, 150, denoiseOnly.copy(isoGain = 16f))
        assertNotEquals(quiet.toList(), highIso.toList())
        assertEquals(ShotPass.CLEAN_SIGMA * 4f, ShotPass.lastIsoSigma!!, 1e-6f)
        assertEquals(ShotPass.lastIsoSigma!!, ShotPass.lastUsedSigma!!, 0f)
    }

    @Test
    fun aNoisierPictureThanItsIsoSaysIsDenoisedAtTheMeasuredLevel() {
        val (_, noisy) = noisyRamp(200, 150, 8.0, 29L)
        ShotPass.apply(noisy.copyOf(), 200, 150, denoiseOnly.copy(isoGain = 1f))
        assertEquals(ShotPass.lastNoiseSigma!!, ShotPass.lastUsedSigma!!, 0f)
        assertTrue(ShotPass.lastNoiseSigma!! > ShotPass.lastIsoSigma!!)
    }

    @Test
    fun denoiseKeepsAlphaOpaqueAndBlackBlack() {
        val (_, noisy) = noisyRamp(60, 40, 8.0, 19L)
        for (y in 0 until 40) for (x in 0 until 10) for (c in 0 until 3) noisy[(y * 60 + x) * 4 + c] = 0
        assertTrue(ShotPass.apply(noisy, 60, 40, denoiseOnly))
        for (y in 0 until 40) for (x in 0 until 60) assertEquals(255, noisy.channel(60, x, y, 3))
        for (y in 0 until 40) for (x in 0 until 6) for (c in 0 until 3) assertEquals(0, noisy.channel(60, x, y, c))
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

    private fun lumaOf(rgba: ByteArray, width: Int, x: Int, y: Int): Int = (
        77 * rgba.channel(width, x, y, 0) + 150 * rgba.channel(width, x, y, 1) +
            29 * rgba.channel(width, x, y, 2) + 128
        ) shr 8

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
        assertTrue(ShotPass.apply(rgba, width, height, ShotPass.Options()))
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
        for (ky in -radius..radius) {
            for (kx in -radius..radius) {
                val w = Math.exp((-(kx * kx + ky * ky) / (2f * sigma * sigma)).toDouble()).toFloat()
                kernel[(ky + radius) * size + kx + radius] = w
                total += w
            }
        }
        for (i in kernel.indices) kernel[i] /= total
        val luma = FloatArray(width * height) { i ->
            val p = i * 4
            (77f * (rgba[p].toInt() and 0xFF) + 150f * (rgba[p + 1].toInt() and 0xFF) + 29f * (rgba[p + 2].toInt() and 0xFF)) / 256f
        }
        val out = rgba.copyOf()
        for (y in 0 until height) {
            for (x in 0 until width) {
                var sum = 0f
                for (ky in -radius..radius) {
                    for (kx in -radius..radius) {
                        sum += kernel[(ky + radius) * size + kx + radius] *
                            luma[(y + ky).coerceIn(0, height - 1) * width + (x + kx).coerceIn(0, width - 1)]
                    }
                }
                val delta = ((luma[y * width + x] - sum) * ShotPass.MICRO_CONTRAST_AMOUNT).toInt()
                    .coerceIn(-ShotPass.MICRO_CONTRAST_MAX_DELTA, ShotPass.MICRO_CONTRAST_MAX_DELTA)
                val p = (y * width + x) * 4
                for (c in 0 until 3) out[p + c] = ((out[p + c].toInt() and 0xFF) + delta).coerceIn(0, 255).toByte()
            }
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
    fun theOutputDoesNotDependOnHowTheBandsAreScheduled() {
        fun run(): ByteArray {
            val rgba = image(16, 200) { x, y -> grey(30 + (x + y) % 200) }
            ShotPass.apply(rgba, 16, 200, ShotPass.Options())
            return rgba
        }
        assertArrayEquals(run(), run())
    }
}
