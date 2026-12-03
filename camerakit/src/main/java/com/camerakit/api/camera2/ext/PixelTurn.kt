package com.camerakit.api.camera2.ext

import java.nio.ByteBuffer
import java.util.stream.IntStream

/**
 * Turns a picture held as 4-byte pixels (any channel order) by a multiple of 90 degrees, on the bytes themselves: no
 * bitmap, no matrix, no resampling, so every pixel comes out exactly as it went in.
 *
 * Pure arithmetic on bytes, so it runs on the JVM in unit tests.
 */
object PixelTurn {

    /** A turned picture and its size. */
    class Turned(val pixels: ByteArray, val width: Int, val height: Int)

    /**
     * [pixels] ([width] x [height], 4 bytes each, row after row) turned clockwise by [degrees], a multiple of 90 (other
     * values count as 0). For 0 the same array comes back; otherwise a new one, and [pixels] is left as it was. A turn
     * of 90 or 270 swaps the width and the height.
     */
    fun clockwise(pixels: ByteArray, width: Int, height: Int, degrees: Int): Turned {
        require(pixels.size.toLong() == width.toLong() * height * BYTES_PER_PIXEL) { "pixels do not match ${width}x$height" }
        val turn = ((degrees % FULL_TURN) + FULL_TURN) % FULL_TURN
        if (turn != QUARTER && turn != HALF && turn != THREE_QUARTERS) return Turned(pixels, width, height)

        // A pixel is moved as one 32-bit value, whatever its channels mean.
        val source = ByteBuffer.wrap(pixels).asIntBuffer()
        val target = ByteArray(pixels.size)
        val out = ByteBuffer.wrap(target).asIntBuffer()
        val outWidth = if (turn == HALF) width else height
        val outHeight = if (turn == HALF) height else width

        // Reading a row and writing a column would touch a new cache line for almost every pixel, so the picture is
        // moved in TILE x TILE blocks, and the bands of blocks go to several cores (the writes of two bands never
        // meet, and neither buffer's position is used).
        val tileRows = (height + TILE - 1) / TILE
        IntStream.range(0, tileRows).parallel().forEach { tileRow ->
            val y0 = tileRow * TILE
            val y1 = minOf(height, y0 + TILE)
            var x0 = 0
            while (x0 < width) {
                val x1 = minOf(width, x0 + TILE)
                for (y in y0 until y1) {
                    val rowStart = y * width
                    when (turn) {
                        QUARTER -> for (x in x0 until x1) out.put(x * outWidth + (height - 1 - y), source.get(rowStart + x))
                        HALF -> for (x in x0 until x1) out.put((height - 1 - y) * outWidth + (width - 1 - x), source.get(rowStart + x))
                        else -> for (x in x0 until x1) out.put((width - 1 - x) * outWidth + y, source.get(rowStart + x))
                    }
                }
                x0 = x1
            }
        }
        return Turned(target, outWidth, outHeight)
    }

    private const val TILE = 32
    private const val BYTES_PER_PIXEL = 4
    private const val FULL_TURN = 360
    private const val QUARTER = 90
    private const val HALF = 180
    private const val THREE_QUARTERS = 270
}
