package com.camerakit.api.camera2.ext

import java.util.stream.IntStream
import kotlin.math.exp

/**
 * The pass every shot goes through on its way from the camera's JPEG to the saved JPEG. Pure arithmetic on 8-bit RGBA
 * bytes, so it runs on the JVM in unit tests; the app decodes the photo, hands the pixels in and writes them back.
 *
 * Three stages, always in this order:
 *  1. **Micro contrast**: a luma-only local contrast boost. The luma, kept as a float for every pixel, is compared
 *     with a Gaussian blur of itself ([MICRO_CONTRAST_SIGMA], a window [MICRO_CONTRAST_RADIUS] pixels each way, one
 *     direct 2D convolution at full precision) and the difference, scaled by [MICRO_CONTRAST_AMOUNT] and limited to
 *     +/-[MICRO_CONTRAST_MAX_DELTA] levels so an edge does not grow a halo, is added to red, green and blue alike. Fine
 *     texture and edges gain a little bite; flat areas and hue stay as they were. It runs first, on the clean
 *     picture, so it sharpens detail and not the noise of the next stage.
 *  2. **Poisson shot noise**: every red, green and blue value I(x, y) is replaced by a draw I'(x, y) ~ Poisson(I(x, y)),
 *     cut off at 255. The mean stays I and the variance is I, so the grain is stronger in bright areas (about 16
 *     levels of spread at 255, 7 at 50) and a pure 0 stays 0. Alpha is not touched.
 *  3. **8-bit 4:2:2 chroma**: each pixel becomes 8-bit Y'CbCr (BT.601, full range), the two chroma values of every
 *     horizontal pair are averaged so chroma has half the horizontal resolution of luma and full vertical resolution,
 *     and the result is converted back to RGB, because the pass works on RGB pixels. Luma keeps its full resolution.
 *
 * Each stage has its own switch, and [ENABLED] turns the whole pass off.
 *
 * The work is cut into bands of [BAND_ROWS] rows that run in parallel. The bands do not depend on the number of cores,
 * so a fixed seed still gives the same output on any phone. The Gaussian is applied as a horizontal and a vertical
 * pass (the 2D Gaussian is the product of two 1D ones, edges repeated either way), which is the same blur as the
 * direct 2D convolution up to float rounding at about a quarter of the work. The noise and the chroma stage run
 * together row by row, so each row is read from memory once for both.
 */
object ShotPass {

    /** Master switch. Off saves the photo's decoded pixels exactly as the camera made them. */
    const val ENABLED = true

    const val MICRO_CONTRAST = true
    const val POISSON_NOISE = true
    const val CHROMA_422 = true

    /** Pixels each way the micro contrast looks around a pixel: a 7 x 7 window. Small, so only fine detail moves. */
    const val MICRO_CONTRAST_RADIUS = 3

    /** Width of the Gaussian the luma is blurred with, in pixels. */
    const val MICRO_CONTRAST_SIGMA = 1.5f

    /** How much of the difference to the local mean is added back (0.6 = a 60 % boost of the fine detail). */
    const val MICRO_CONTRAST_AMOUNT = 0.6f

    /** The most one pixel's luma may move, in 8-bit levels. */
    const val MICRO_CONTRAST_MAX_DELTA = 24

    /** Which stages run and which seed the noise draws from. A fixed seed makes the output repeatable. */
    data class Options(val microContrast: Boolean = MICRO_CONTRAST,
                       val poissonNoise: Boolean = POISSON_NOISE,
                       val chroma422: Boolean = CHROMA_422,
                       val seed: Long = System.nanoTime())

    /**
     * Runs the pass in place on [rgba] (red, green, blue, alpha, one byte each, rows of [width] pixels with no padding).
     * Returns true when it ran, and false, with [rgba] untouched, when the size does not fit the array. Memory is not
     * economised: the stages allocate whatever they need at full precision.
     */
    fun apply(rgba: ByteArray, width: Int, height: Int, options: Options = Options()): Boolean {
        if (width <= 0 || height <= 0) return false
        val pixelCount = width.toLong() * height
        if (pixelCount > Int.MAX_VALUE / BYTES_PER_PIXEL || rgba.size < pixelCount * BYTES_PER_PIXEL) return false

        if (options.microContrast) microContrast(rgba, width, height)
        if (options.poissonNoise || options.chroma422) {
            val cdf = if (options.poissonNoise) buildPoissonTable() else null
            val seed = options.seed
            // Noise first, then chroma, as ever; both only look at the row they are on, so a row can go through
            // both while it is still in the cache.
            forEachBand(height) { startRow, endRow, band ->
                var state = if (cdf != null) scrambleSeed(seed + band) else 0L
                for (row in startRow until endRow) {
                    if (cdf != null) state = poissonNoiseRow(rgba, row * width, width, cdf, state)
                    if (options.chroma422) chromaRow(rgba, row, width)
                }
            }
        }
        return true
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

    // ---- Stage 1: micro contrast -------------------------------------------------------------------------------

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

    // ---- Stage 2: Poisson shot noise ---------------------------------------------------------------------------

    /**
     * Replaces every colour value v of the [count] pixels from pixel [firstPixel] by a draw from Poisson(v), cut off at
     * 255. A draw is one uniform number looked up in the cumulative distribution of that v (see [buildPoissonTable]):
     * exact, and a few comparisons per value. Returns the generator state to carry on with.
     */
    private fun poissonNoiseRow(rgba: ByteArray, firstPixel: Int, count: Int, cdf: IntArray, seedState: Long): Long {
        var state = seedState
        for (i in firstPixel until firstPixel + count) {
            val p = i * BYTES_PER_PIXEL
            for (channel in 0 until COLOUR_CHANNELS) {
                val value = rgba[p + channel].toInt() and 0xFF
                if (value == 0) continue // Poisson(0) is always 0

                // xorshift64*: the top 31 bits of the product are the uniform number.
                state = state xor (state ushr 12)
                state = state xor (state shl 25)
                state = state xor (state ushr 27)
                val uniform = ((state * XORSHIFT_MULTIPLIER) ushr 33).toInt()

                val base = value * TABLE_WIDTH
                var low = 0
                var high = MAX_VALUE
                while (low < high) {
                    val mid = (low + high) ushr 1
                    if (uniform < cdf[base + mid]) high = mid else low = mid + 1
                }
                rgba[p + channel] = low.toByte()
            }
        }
        return state
    }

    /**
     * Row v holds P(X <= k) for k = 0 until 255 when X ~ Poisson(v), scaled to 0..Int.MAX_VALUE. A draw is the first k
     * whose entry is above the uniform number, or 255 when none is (the cut-off). Row 0 is never read.
     */
    private fun buildPoissonTable(): IntArray {
        val table = IntArray((MAX_VALUE + 1) * TABLE_WIDTH)
        for (lambda in 1..MAX_VALUE) {
            var probability = exp(-lambda.toDouble())
            var cumulative = probability
            table[lambda * TABLE_WIDTH] = scaled(cumulative)
            for (k in 1 until TABLE_WIDTH) {
                probability = probability * lambda / k
                cumulative += probability
                table[lambda * TABLE_WIDTH + k] = scaled(cumulative)
            }
        }
        return table
    }

    private fun scaled(probability: Double): Int = (minOf(probability, 1.0) * Int.MAX_VALUE).toInt()

    /** SplitMix64 step, so that neighbouring seeds (nanoTime, nanoTime + 1) give unrelated streams; never zero. */
    private fun scrambleSeed(seed: Long): Long {
        var z = seed + -7046029254386353131L
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        z = z xor (z ushr 31)
        return if (z == 0L) 1L else z
    }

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

    private fun clamp255(value: Int): Int = if (value < 0) 0 else if (value > MAX_VALUE) MAX_VALUE else value

    /** Rows per parallel band. Fixed, so the noise of a given seed does not depend on the number of cores. */
    private const val BAND_ROWS = 64

    private const val BYTES_PER_PIXEL = 4
    private const val COLOUR_CHANNELS = 3
    private const val MAX_VALUE = 255

    /** Entries per row of the Poisson table: the probabilities of 0 to 254; 255 is what is left over. */
    private const val TABLE_WIDTH = MAX_VALUE
    private const val XORSHIFT_MULTIPLIER = 2685821657736338717L
}
