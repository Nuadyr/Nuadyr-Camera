package com.camerakit.api.camera2.ext

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PixelTurnTest {

    /** A 3 x 2 picture, each pixel's four bytes naming it: [id, id, id, id]. Row 0: 1 2 3, row 1: 4 5 6. */
    private fun picture(): ByteArray {
        val bytes = ByteArray(3 * 2 * 4)
        for (p in 0 until 6) for (c in 0 until 4) bytes[p * 4 + c] = (p + 1).toByte()
        return bytes
    }

    private fun ids(t: PixelTurn.Turned): List<Int> = (0 until t.width * t.height).map { t.pixels[it * 4].toInt() }

    @Test
    fun zeroGivesTheSameArray() {
        val src = picture()
        assertSame(src, PixelTurn.clockwise(src, 3, 2, 0).pixels)
        assertSame(src, PixelTurn.clockwise(src, 3, 2, 360).pixels)
        assertSame(src, PixelTurn.clockwise(src, 3, 2, 45).pixels) // not a multiple of 90 counts as 0
    }

    @Test
    fun quarterTurnClockwise() {
        val t = PixelTurn.clockwise(picture(), 3, 2, 90)
        assertEquals(2, t.width)
        assertEquals(3, t.height)
        // 1 2 3 / 4 5 6 turned clockwise: 4 1 / 5 2 / 6 3
        assertEquals(listOf(4, 1, 5, 2, 6, 3), ids(t))
    }

    @Test
    fun halfTurn() {
        val t = PixelTurn.clockwise(picture(), 3, 2, 180)
        assertEquals(3, t.width)
        assertEquals(2, t.height)
        assertEquals(listOf(6, 5, 4, 3, 2, 1), ids(t))
    }

    @Test
    fun threeQuarterTurnClockwise() {
        val t = PixelTurn.clockwise(picture(), 3, 2, 270)
        assertEquals(2, t.width)
        assertEquals(3, t.height)
        // 3 6 / 2 5 / 1 4
        assertEquals(listOf(3, 6, 2, 5, 1, 4), ids(t))
    }

    @Test
    fun negativeAnglesCountTheOtherWay() {
        assertEquals(ids(PixelTurn.clockwise(picture(), 3, 2, 270)), ids(PixelTurn.clockwise(picture(), 3, 2, -90)))
    }

    @Test
    fun fourQuarterTurnsGiveTheOriginalAndAllFourBytesOfAPixelStayTogether() {
        var t = PixelTurn.Turned(picture(), 3, 2)
        repeat(4) { t = PixelTurn.clockwise(t.pixels, t.width, t.height, 90) }
        assertArrayEquals(picture(), t.pixels)
        assertEquals(3, t.width)
        val once = PixelTurn.clockwise(picture(), 3, 2, 90)
        for (p in 0 until 6) for (c in 1 until 4) assertEquals(once.pixels[p * 4], once.pixels[p * 4 + c])
    }

    @Test
    fun theSourceIsNotChanged() {
        val src = picture()
        PixelTurn.clockwise(src, 3, 2, 90)
        assertArrayEquals(picture(), src)
    }

    @Test
    fun aPictureLargerThanOneTileTurnsLikeTheDefinition() {
        // 70 x 45 is more than two tiles each way and ends in partial tiles.
        val width = 70
        val height = 45
        val src = ByteArray(width * height * 4)
        for (p in 0 until width * height) {
            src[p * 4] = (p % 251).toByte()
            src[p * 4 + 1] = (p / 251).toByte()
            src[p * 4 + 2] = 7
            src[p * 4 + 3] = 9
        }
        fun pixel(bytes: ByteArray, w: Int, x: Int, y: Int) = (0 until 4).map { bytes[(y * w + x) * 4 + it] }
        for (degrees in intArrayOf(90, 180, 270)) {
            val t = PixelTurn.clockwise(src, width, height, degrees)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val (toX, toY) = when (degrees) {
                        90 -> (height - 1 - y) to x
                        180 -> (width - 1 - x) to (height - 1 - y)
                        else -> y to (width - 1 - x)
                    }
                    assertEquals(pixel(src, width, x, y), pixel(t.pixels, t.width, toX, toY))
                }
            }
        }
    }
}
