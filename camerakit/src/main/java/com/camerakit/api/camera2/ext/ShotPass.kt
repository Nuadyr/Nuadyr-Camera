package com.camerakit.api.camera2.ext

import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * The pass every shot goes through on its way from the camera's JPEG to the saved JPEG. Pure arithmetic on 8-bit RGBA
 * bytes, so it runs on the JVM in unit tests; the app decodes the photo, hands the pixels in and writes them back.
 *
 * Three stages, always in this order:
 *  1. **Automatic denoise**: nothing is set by hand, every shot measures its own noise first.
 *      - *Noise model*: shot noise is Poisson, its spread grows with the square root of the brightness. The Anscombe
 *        transform `2 * sqrt(v + 3/8)` makes that spread the same in every tone, so one number describes the whole
 *        photo. Everything below is measured in that stabilised domain.
 *      - *Noise level*: the stabilised luma is run through a 3 x 3 Laplacian that cancels flat areas and slopes
 *        (Immerkaer's mask), the absolute responses go into a histogram, and the **median** of that histogram gives
 *        the level (sigma = median / 0.6745 / 6). The median is not moved by the few strong responses of real edges
 *        and texture. Clipped pixels (pure black or white) are left out, since they have no noise to measure.
 *      - *Weights*: a bilateral filter on luma. A neighbour counts by its distance (a small Gaussian over a 5 x 5
 *        window) and by how close its stabilised luma is, in units of [DENOISE_RANGE_FACTOR] times the measured level.
 *        A difference far above the noise is detail and gets no weight, so edges stay. The same weights average red,
 *        green and blue, so colour noise goes with luma noise and no fringes appear.
 *      - *ISO*: a shot's gain is its ISO over its lens's lowest ISO. Shot noise grows with the square root of the
 *        gain, so a shot at gain g is expected to sit at [CLEAN_SIGMA] times sqrt(g) (a clean one at gain 1). The photo
 *        is denoised at the larger of that and the measured level: the ISO covers a smooth photo whose noise the
 *        measurement under-reads, the measurement covers a photo noisier than its ISO says.
 *      - *Strength*: from that level. A clean photo ([CLEAN_SIGMA] or less) is not touched and costs nothing;
 *        the blend rises to [DENOISE_MAX_AMOUNT] at [FULL_SIGMA] and stays there.
 *     It runs first, so the micro contrast sharpens the picture and not its noise.
 *  2. **Micro contrast**: a luma-only local contrast boost. The luma, kept as a float for every pixel, is compared
 *     with a Gaussian blur of itself ([MICRO_CONTRAST_SIGMA], a window [MICRO_CONTRAST_RADIUS] pixels each way) and
 *     the difference, scaled by [MICRO_CONTRAST_AMOUNT] and limited to +/-[MICRO_CONTRAST_MAX_DELTA] levels so an edge
 *     does not grow a halo, is added to red, green and blue alike.
 *  3. **8-bit 4:2:2 chroma**: each pixel becomes 8-bit Y'CbCr (BT.601, full range), the two chroma values of every
 *     horizontal pair are averaged so chroma has half the horizontal resolution of luma and full vertical resolution,
 *     and the result is converted back to RGB. Luma keeps its full resolution.
 *
 * No random numbers: the same picture always gives the same output. Each stage has its own switch, and [ENABLED]
 * turns the whole pass off.
 *
 * The work is cut into bands of [BAND_ROWS] rows that run in parallel; the bands do not depend on the number of cores.
 */
object ShotPass {

    /** Master switch. Off saves the photo's decoded pixels exactly as the camera made them. */
    const val ENABLED = true

    const val DENOISE = true
    const val MICRO_CONTRAST = true
    const val CHROMA_422 = true

    /** Pixels each way the denoise looks around a pixel: a 5 x 5 window. */
    const val DENOISE_RADIUS = 2

    /** Width of the Gaussian that weights a neighbour by its distance, in pixels. */
    const val DENOISE_SPATIAL_SIGMA = 1.2f

    /** A neighbour's luma may differ by this many measured noise levels before it loses its weight (a Gaussian's sigma). */
    const val DENOISE_RANGE_FACTOR = 2f

    /** The most of the filtered picture that is blended in; the rest stays as it was so fine texture is not waxed. */
    const val DENOISE_MAX_AMOUNT = 0.9f

    /** Measured noise level (stabilised units) at or under which a photo counts as clean and is left alone. */
    const val CLEAN_SIGMA = 0.08f

    /** Measured noise level at which the denoise reaches [DENOISE_MAX_AMOUNT]. */
    const val FULL_SIGMA = 0.35f

    /** The measured level is never taken above this: a photo of pure texture must not turn into a smear. */
    const val MAX_SIGMA = 1.0f

    /** Pixels each way the micro contrast looks around a pixel: a 7 x 7 window. Small, so only fine detail moves. */
    const val MICRO_CONTRAST_RADIUS = 3

    /** Width of the Gaussian the luma is blurred with, in pixels. */
    const val MICRO_CONTRAST_SIGMA = 1.5f

    /** How much of the difference to the local mean is added back (0.6 = a 60 % boost of the fine detail). */
    const val MICRO_CONTRAST_AMOUNT = 0.6f

    /** The most one pixel's luma may move, in 8-bit levels. */
    const val MICRO_CONTRAST_MAX_DELTA = 24

    /**
     * Which stages run. [noiseSigma] is a noise level already measured (see [estimateNoise]); null measures this
     * picture. A picture passed in strips shares one level, since the stabilised noise is the same all over it.
     * [isoGain] is the shot's gain (see [isoGain]); null when the ISO or the lens's lowest ISO is unknown, and the
     * denoise then goes by the measurement alone.
     */
    data class Options(
        val denoise: Boolean = DENOISE,
        val microContrast: Boolean = MICRO_CONTRAST,
        val chroma422: Boolean = CHROMA_422,
        val noiseSigma: Float? = null,
        val isoGain: Float? = null,
    )

    /** The noise level the last denoise measured, for the log; null when none was measured. */
    @Volatile
    var lastNoiseSigma: Float? = null
        private set

    /** The noise level the last denoise expected from the ISO, for the log; null when the gain was unknown. */
    @Volatile
    var lastIsoSigma: Float? = null
        private set

    /** The noise level the last denoise worked with: the larger of the measured and the ISO level, null when neither. */
    @Volatile
    var lastUsedSigma: Float? = null
        private set

    /** A shot's gain: its [iso] over the [lowestIso] of the lens that took it. Null when either is not above 0. */
    fun isoGain(iso: Int, lowestIso: Int): Float? = if (iso > 0 && lowestIso > 0) iso.toFloat() / lowestIso else null

    /** The noise level a shot at [isoGain] is expected to have (stabilised units), at most [MAX_SIGMA]. */
    internal fun isoNoiseSigma(isoGain: Float): Float? = if (isoGain.isFinite() && isoGain > 0f) (CLEAN_SIGMA * sqrt(isoGain)).coerceAtMost(MAX_SIGMA) else null

    /** The level to denoise at: the larger of what was measured and what the ISO expects, null when neither exists. */
    internal fun usedSigma(measured: Float?, expected: Float?): Float? = if (measured == null) {
        expected
    } else if (expected == null) {
        measured
    } else {
        maxOf(measured, expected)
    }

    /**
     * Runs the pass in place on [rgba] (red, green, blue, alpha, one byte each, rows of [width] pixels with no padding).
     * Returns true when it ran, and false, with [rgba] untouched, when the size does not fit the array.
     */
    fun apply(rgba: ByteArray, width: Int, height: Int, options: Options = Options()): Boolean {
        if (width <= 0 || height <= 0) return false
        val pixelCount = width.toLong() * height
        if (pixelCount > Int.MAX_VALUE / BYTES_PER_PIXEL || rgba.size < pixelCount * BYTES_PER_PIXEL) return false

        if (options.denoise) denoise(rgba, width, height, options.noiseSigma, options.isoGain)
        if (options.microContrast) microContrast(rgba, width, height)
        if (options.chroma422) {
            forEachBand(height) { startRow, endRow, _ ->
                for (row in startRow until endRow) chromaRow(rgba, row, width)
            }
        }
        return true
    }

    /**
     * The noise level of a picture in stabilised units (see the class comment), or null when too few pixels are
     * unclipped to tell. About 0.1 is a clean photo, 0.3 a noticeable grain, 0.6 and above a dark, high ISO one.
     * Does not change [rgba].
     */
    fun estimateNoise(rgba: ByteArray, width: Int, height: Int): Float? {
        if (width < 3 || height < 3) return null
        if (width.toLong() * height > Int.MAX_VALUE / BYTES_PER_PIXEL || rgba.size < width.toLong() * height * BYTES_PER_PIXEL) return null
        return noiseLevelOf(lumaPlane(rgba, width, height), width, height)
    }

    /** Runs [body] for every band of [BAND_ROWS] rows of a picture [rows] high, the bands in parallel. */
    private inline fun forEachBand(rows: Int, crossinline body: (startRow: Int, endRow: Int, band: Int) -> Unit) {
        val bands = (rows + BAND_ROWS - 1) / BAND_ROWS
        if (bands <= 1) {
            body(0, rows, 0)
            return
        }
        IntStream.range(0, bands).parallel().forEach { band ->
            val start = band * BAND_ROWS
            body(start, minOf(rows, start + BAND_ROWS), band)
        }
    }

    // ---- Stage 2: micro contrast -------------------------------------------------------------------------------

    private fun microContrast(rgba: ByteArray, width: Int, height: Int) {
        val n = width * height
        val luma = FloatArray(n)
        forEachBand(height) { startRow, endRow, _ ->
            for (i in startRow * width until endRow * width) {
                val p = i * BYTES_PER_PIXEL
                val red = rgba[p].toInt() and 0xFF
                val green = rgba[p + 1].toInt() and 0xFF
                val blue = rgba[p + 2].toInt() and 0xFF
                // Rec. 601 weights, not rounded.
                luma[i] = (77f * red + 150f * green + 29f * blue) / 256f
            }
        }

        val kernel = gaussianKernel()
        val across = blurAcross(luma, width, height, kernel)

        // The vertical pass finishes the blur one pixel at a time and puts the difference straight onto the pixel,
        // so the blurred picture is never held in full.
        val radius = MICRO_CONTRAST_RADIUS
        val size = 2 * radius + 1
        forEachBand(height) { startRow, endRow, _ ->
            val rowBase = IntArray(size)
            for (y in startRow until endRow) {
                for (ky in 0 until size) rowBase[ky] = (y + ky - radius).coerceIn(0, height - 1) * width
                val own = y * width
                for (x in 0 until width) {
                    var sum = 0f
                    for (ky in 0 until size) sum += kernel[ky] * across[rowBase[ky] + x]
                    val delta = ((luma[own + x] - sum) * MICRO_CONTRAST_AMOUNT).toInt()
                        .coerceIn(-MICRO_CONTRAST_MAX_DELTA, MICRO_CONTRAST_MAX_DELTA)
                    if (delta == 0) continue
                    val p = (own + x) * BYTES_PER_PIXEL
                    rgba[p] = clamp255((rgba[p].toInt() and 0xFF) + delta).toByte()
                    rgba[p + 1] = clamp255((rgba[p + 1].toInt() and 0xFF) + delta).toByte()
                    rgba[p + 2] = clamp255((rgba[p + 2].toInt() and 0xFF) + delta).toByte()
                }
            }
        }
    }

    /** The one-dimensional Gaussian ([MICRO_CONTRAST_SIGMA], [MICRO_CONTRAST_RADIUS] each way), weights adding up to 1. */
    private fun gaussianKernel(): FloatArray {
        val radius = MICRO_CONTRAST_RADIUS
        val kernel = FloatArray(2 * radius + 1)
        var total = 0f
        for (k in -radius..radius) {
            val weight = exp(-(k * k) / (2f * MICRO_CONTRAST_SIGMA * MICRO_CONTRAST_SIGMA))
            kernel[k + radius] = weight
            total += weight
        }
        for (i in kernel.indices) kernel[i] /= total
        return kernel
    }

    /** [src] blurred along each row with [kernel], the edge pixel repeated past the edge, in floats. */
    private fun blurAcross(src: FloatArray, width: Int, height: Int, kernel: FloatArray): FloatArray {
        val radius = MICRO_CONTRAST_RADIUS
        val size = kernel.size
        val dst = FloatArray(src.size)
        forEachBand(height) { startRow, endRow, _ ->
            for (y in startRow until endRow) {
                val row = y * width
                for (x in 0 until width) {
                    var sum = 0f
                    if (x >= radius && x < width - radius) {
                        val first = row + x - radius
                        for (k in 0 until size) sum += kernel[k] * src[first + k]
                    } else {
                        for (k in 0 until size) sum += kernel[k] * src[row + (x + k - radius).coerceIn(0, width - 1)]
                    }
                    dst[row + x] = sum
                }
            }
        }
        return dst
    }

    // ---- Stage 1: automatic denoise ----------------------------------------------------------------------------

    /** The 8-bit luma of every pixel (Rec. 601, rounded). */
    private fun lumaPlane(rgba: ByteArray, width: Int, height: Int): ByteArray {
        val luma = ByteArray(width * height)
        forEachBand(height) { startRow, endRow, _ ->
            for (i in startRow * width until endRow * width) {
                val p = i * BYTES_PER_PIXEL
                luma[i] = lumaOf(rgba[p].toInt() and 0xFF, rgba[p + 1].toInt() and 0xFF, rgba[p + 2].toInt() and 0xFF).toByte()
            }
        }
        return luma
    }

    /**
     * Measures the noise level: the median of the histogram of absolute Laplacian responses on the stabilised luma.
     * For Gaussian noise of level sigma the response has a spread of 6 sigma, and the median of its absolute value is
     * 0.6745 of that. Pixels with a clipped neighbour are skipped. Null when fewer than [MIN_NOISE_SAMPLES] remain.
     */
    private fun noiseLevelOf(luma: ByteArray, width: Int, height: Int): Float? {
        val bands = (height + BAND_ROWS - 1) / BAND_ROWS
        val histograms = Array(bands) { IntArray(HISTOGRAM_BINS + 1) }
        forEachBand(height) { startRow, endRow, band ->
            val histogram = histograms[band]
            for (y in maxOf(startRow, 1) until minOf(endRow, height - 1)) {
                val above = (y - 1) * width
                val own = y * width
                val below = (y + 1) * width
                for (x in 1 until width - 1) {
                    val tl = luma[above + x - 1].toInt() and 0xFF
                    val tc = luma[above + x].toInt() and 0xFF
                    val tr = luma[above + x + 1].toInt() and 0xFF
                    val ml = luma[own + x - 1].toInt() and 0xFF
                    val mc = luma[own + x].toInt() and 0xFF
                    val mr = luma[own + x + 1].toInt() and 0xFF
                    val bl = luma[below + x - 1].toInt() and 0xFF
                    val bc = luma[below + x].toInt() and 0xFF
                    val br = luma[below + x + 1].toInt() and 0xFF
                    if (clipped(tl) ||
                        clipped(tc) ||
                        clipped(tr) ||
                        clipped(ml) ||
                        clipped(mc) ||
                        clipped(mr) ||
                        clipped(bl) ||
                        clipped(bc) ||
                        clipped(br)
                    ) {
                        continue
                    }
                    val response = STABILISED[tl] + STABILISED[tr] + STABILISED[bl] + STABILISED[br] -
                        2f * (STABILISED[tc] + STABILISED[ml] + STABILISED[mr] + STABILISED[bc]) + 4f * STABILISED[mc]
                    histogram[minOf(HISTOGRAM_BINS, (abs(response) * BINS_PER_UNIT).toInt())]++
                }
            }
        }
        val merged = LongArray(HISTOGRAM_BINS + 1)
        for (histogram in histograms) for (i in histogram.indices) merged[i] += histogram[i].toLong()
        val total = merged.sum()
        if (total < MIN_NOISE_SAMPLES) return null

        var seen = 0L
        var median = HISTOGRAM_BINS
        for (i in merged.indices) {
            seen += merged[i]
            if (seen * 2 >= total) {
                median = i
                break
            }
        }
        val response = (median + 0.5f) / BINS_PER_UNIT
        return (response / (LAPLACIAN_MEDIAN_FACTOR * LAPLACIAN_SPREAD)).coerceIn(0f, MAX_SIGMA)
    }

    private fun clipped(luma: Int) = luma <= CLIP_LOW || luma >= CLIP_HIGH

    /** How much of the filtered picture a photo of this noise level gets, 0 for a clean one. */
    internal fun denoiseAmount(sigma: Float): Float = ((sigma - CLEAN_SIGMA) / (FULL_SIGMA - CLEAN_SIGMA)).coerceIn(0f, 1f) * DENOISE_MAX_AMOUNT

    /**
     * The bilateral denoise, in place. Weights come from the stabilised luma, the same for red, green and blue.
     * Reads from a copy, so the result does not depend on the order the bands run in.
     */
    private fun denoise(rgba: ByteArray, width: Int, height: Int, knownSigma: Float?, isoGain: Float?) {
        val luma = lumaPlane(rgba, width, height)
        val measured = knownSigma?.coerceIn(0f, MAX_SIGMA) ?: noiseLevelOf(luma, width, height)
        val expected = isoGain?.let { isoNoiseSigma(it) }
        val sigma = usedSigma(measured, expected)
        lastNoiseSigma = measured
        lastIsoSigma = expected
        lastUsedSigma = sigma
        if (sigma == null) return
        val amount = denoiseAmount(sigma)
        if (amount <= 0f) return

        val source = rgba.copyOf(width * height * BYTES_PER_PIXEL)
        val radius = DENOISE_RADIUS
        val size = 2 * radius + 1
        val spatial = FloatArray(size * size)
        for (dy in -radius..radius) {
            for (dx in -radius..radius) {
                spatial[(dy + radius) * size + dx + radius] =
                    exp(-(dx * dx + dy * dy) / (2f * DENOISE_SPATIAL_SIGMA * DENOISE_SPATIAL_SIGMA))
            }
        }
        // exp(-u^2 / 2) for a luma difference of u range units, in steps of 1 / RANGE_STEPS_PER_UNIT.
        val range = DENOISE_RANGE_FACTOR * maxOf(sigma, MIN_RANGE_SIGMA)
        val rangeWeights = FloatArray(RANGE_LIMIT_STEPS) { i ->
            val u = i.toFloat() / RANGE_STEPS_PER_UNIT
            exp(-u * u / 2f)
        }
        val stepsPerLevel = RANGE_STEPS_PER_UNIT / range

        forEachBand(height) { startRow, endRow, _ ->
            for (y in startRow until endRow) {
                for (x in 0 until width) {
                    val centre = y * width + x
                    val centreLuma = STABILISED[luma[centre].toInt() and 0xFF]
                    var weightSum = 0f
                    var red = 0f
                    var green = 0f
                    var blue = 0f
                    for (dy in -radius..radius) {
                        val row = (y + dy).coerceIn(0, height - 1) * width
                        for (dx in -radius..radius) {
                            val i = row + (x + dx).coerceIn(0, width - 1)
                            val step = (abs(STABILISED[luma[i].toInt() and 0xFF] - centreLuma) * stepsPerLevel).toInt()
                            if (step >= RANGE_LIMIT_STEPS) continue
                            val weight = spatial[(dy + radius) * size + dx + radius] * rangeWeights[step]
                            val p = i * BYTES_PER_PIXEL
                            weightSum += weight
                            red += weight * (source[p].toInt() and 0xFF)
                            green += weight * (source[p + 1].toInt() and 0xFF)
                            blue += weight * (source[p + 2].toInt() and 0xFF)
                        }
                    }
                    // The pixel itself always counts (a difference of 0), so weightSum is never 0.
                    val p = centre * BYTES_PER_PIXEL
                    rgba[p] = blend(source[p].toInt() and 0xFF, red / weightSum, amount)
                    rgba[p + 1] = blend(source[p + 1].toInt() and 0xFF, green / weightSum, amount)
                    rgba[p + 2] = blend(source[p + 2].toInt() and 0xFF, blue / weightSum, amount)
                }
            }
        }
    }

    private fun blend(original: Int, filtered: Float, amount: Float): Byte = clamp255((original + amount * (filtered - original) + 0.5f).toInt()).toByte()

    // ---- Stage 3: 8-bit 4:2:2 chroma ---------------------------------------------------------------------------

    /**
     * Y'CbCr 4:2:2 and back for one row, in place. The two chroma values of a pair of pixels (columns 0 and 1, 2 and
     * 3, ...) are averaged and shared; a last column without a partner keeps its own. Luma is not shared.
     */
    private fun chromaRow(rgba: ByteArray, row: Int, width: Int) {
        var x = 0
        while (x < width) {
            val first = (row * width + x) * BYTES_PER_PIXEL
            val hasPartner = x + 1 < width
            val second = first + BYTES_PER_PIXEL

            val r0 = rgba[first].toInt() and 0xFF
            val g0 = rgba[first + 1].toInt() and 0xFF
            val b0 = rgba[first + 2].toInt() and 0xFF
            val y0 = lumaOf(r0, g0, b0)
            var cb = blueDifferenceOf(r0, g0, b0)
            var cr = redDifferenceOf(r0, g0, b0)

            var y1 = 0
            if (hasPartner) {
                val r1 = rgba[second].toInt() and 0xFF
                val g1 = rgba[second + 1].toInt() and 0xFF
                val b1 = rgba[second + 2].toInt() and 0xFF
                y1 = lumaOf(r1, g1, b1)
                cb = (cb + blueDifferenceOf(r1, g1, b1) + 1) shr 1
                cr = (cr + redDifferenceOf(r1, g1, b1) + 1) shr 1
            }

            writeRgb(rgba, first, y0, cb, cr)
            if (hasPartner) writeRgb(rgba, second, y1, cb, cr)
            x += 2
        }
    }

    private fun lumaOf(r: Int, g: Int, b: Int) = (77 * r + 150 * g + 29 * b + 128) shr 8

    private fun blueDifferenceOf(r: Int, g: Int, b: Int) = clamp255(((-43 * r - 85 * g + 128 * b + 128) shr 8) + 128)

    private fun redDifferenceOf(r: Int, g: Int, b: Int) = clamp255(((128 * r - 107 * g - 21 * b + 128) shr 8) + 128)

    private fun writeRgb(rgba: ByteArray, at: Int, y: Int, cb: Int, cr: Int) {
        val blueShift = cb - 128
        val redShift = cr - 128
        rgba[at] = clamp255(y + ((359 * redShift + 128) shr 8)).toByte()
        rgba[at + 1] = clamp255(y - ((88 * blueShift + 183 * redShift + 128) shr 8)).toByte()
        rgba[at + 2] = clamp255(y + ((454 * blueShift + 128) shr 8)).toByte()
    }

    // ---- Shared ------------------------------------------------------------------------------------------------

    private fun clamp255(value: Int): Int = if (value < 0) {
        0
    } else if (value > MAX_VALUE) {
        MAX_VALUE
    } else {
        value
    }

    /** Rows per parallel band. Fixed, so the output does not depend on the number of cores. */
    private const val BAND_ROWS = 64

    private const val BYTES_PER_PIXEL = 4
    private const val MAX_VALUE = 255

    /** Luma at or under / at or over these counts as clipped: there is no noise left in it to measure. */
    private const val CLIP_LOW = 2
    private const val CLIP_HIGH = 253

    /** The Laplacian mask [1 -2 1; -2 4 -2; 1 -2 1] turns noise of level s into a response of spread 6 s. */
    private const val LAPLACIAN_SPREAD = 6f

    /** Median of the absolute value of a zero-mean Gaussian, in units of its spread. */
    private const val LAPLACIAN_MEDIAN_FACTOR = 0.6745f

    /** Histogram of absolute responses: [BINS_PER_UNIT] bins to a stabilised unit, up to 16 units, then one overflow bin. */
    private const val BINS_PER_UNIT = 256f
    private const val HISTOGRAM_BINS = 4096

    /** Fewer unclipped pixels than this and the level is not trusted. */
    private const val MIN_NOISE_SAMPLES = 256L

    /** The range of the weights never goes narrower than this, so a nearly clean photo cannot divide by about 0. */
    private const val MIN_RANGE_SIGMA = 0.02f

    /** Weight table: 16 steps to a range unit, out to 3.5 units (past that the weight is under 0.5 %, and is 0). */
    private const val RANGE_STEPS_PER_UNIT = 16f
    private const val RANGE_LIMIT_STEPS = 56

    /** The Anscombe transform of every 8-bit value: 2 * sqrt(v + 3/8), so Poisson noise has the same spread in every tone. */
    private val STABILISED = FloatArray(MAX_VALUE + 1) { 2f * sqrt(it + 0.375f) }
}
