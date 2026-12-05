package com.camerakit.api.camera2.ext

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExifPatcherTest {

    /** A JPEG header with an Exif segment holding ISO (SHORT), FocalLength (RATIONAL) and the 35 mm tag (SHORT). */
    private fun jpeg(order: ByteOrder, withIso: Boolean = true): ByteArray {
        val subCount = if (withIso) 3 else 2
        val ifd0Size = 2 + 12 + 4
        val subOffset = 8 + ifd0Size
        val rationalOffset = subOffset + 2 + 12 * subCount + 4

        val tiff = ByteBuffer.allocate(rationalOffset + 8).order(order)
        tiff.put(if (order == ByteOrder.LITTLE_ENDIAN) byteArrayOf(0x49, 0x49) else byteArrayOf(0x4D, 0x4D))
        tiff.putShort(42).putInt(8)
        tiff.putShort(1).putShort(0x8769.toShort()).putShort(4).putInt(1).putInt(subOffset).putInt(0)
        tiff.putShort(subCount.toShort())
        if (withIso) tiff.putShort(0x8827.toShort()).putShort(3).putInt(1).putShort(1687).putShort(0)
        tiff.putShort(0x920A.toShort()).putShort(5).putInt(1).putInt(rationalOffset)
        tiff.putShort(0xA405.toShort()).putShort(3).putInt(1).putShort(23).putShort(0)
        tiff.putInt(0)
        tiff.putInt(5900).putInt(1000)

        val segment = ByteArrayOutputStream()
        segment.write(byteArrayOf(0x45, 0x78, 0x69, 0x66, 0, 0))
        segment.write(tiff.array())
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte()))
        out.write((segment.size() + 2) shr 8)
        out.write((segment.size() + 2) and 0xFF)
        out.write(segment.toByteArray())
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 2, 1, 2, 3))
        return out.toByteArray()
    }

    /** The tiff block of [jpeg], for reading values back. */
    private fun tiff(jpeg: ByteArray, order: ByteOrder): ByteBuffer =
            ByteBuffer.wrap(jpeg, 12, jpeg.size - 12).slice().order(order)

    private fun valueOf(jpeg: ByteArray, order: ByteOrder, tag: Int): Int {
        val t = tiff(jpeg, order)
        val sub = t.getInt(8 + 2 + 8)
        val count = t.getShort(sub).toInt()
        for (i in 0 until count) {
            val entry = sub + 2 + i * 12
            if ((t.getShort(entry).toInt() and 0xFFFF) == tag) {
                return if (tag == 0x920A) t.getInt(t.getInt(entry + 8)) else t.getShort(entry + 8).toInt() and 0xFFFF
            }
        }
        throw AssertionError("tag $tag missing")
    }

    @Test
    fun theThreeTagsAreRewrittenInBothByteOrders() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val data = jpeg(order)
            val size = data.size
            val report = ExifPatcher.patch(data, 2400, 5.93f, 24)
            assertEquals(setOf(ExifPatcher.ISO, ExifPatcher.FOCAL_LENGTH_35MM, ExifPatcher.FOCAL_LENGTH), report.patched)
            assertEquals(size, data.size)
            assertEquals(2400, valueOf(data, order, 0x8827))
            assertEquals(24, valueOf(data, order, 0xA405))
            assertEquals(5930, valueOf(data, order, 0x920A))
        }
    }

    @Test
    fun aLargerIsoTheCameraWroteIsKept() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val data = jpeg(order)
            val report = ExifPatcher.patch(data, 300, null, null)
            assertTrue(report.patched.isEmpty())
            assertEquals(setOf(ExifPatcher.ISO), report.kept)
            assertEquals(1687, valueOf(data, order, 0x8827))
        }
    }

    @Test
    fun anEqualIsoIsNotRewritten() {
        val data = jpeg(ByteOrder.LITTLE_ENDIAN)
        assertTrue(ExifPatcher.patch(data, 1687, null, null).patched.isEmpty())
    }

    @Test
    fun aNullValueLeavesItsTagAlone() {
        val data = jpeg(ByteOrder.LITTLE_ENDIAN)
        val report = ExifPatcher.patch(data, null, null, 24)
        assertEquals(setOf(ExifPatcher.FOCAL_LENGTH_35MM), report.patched)
        assertEquals(1687, valueOf(data, ByteOrder.LITTLE_ENDIAN, 0x8827))
        assertEquals(5900, valueOf(data, ByteOrder.LITTLE_ENDIAN, 0x920A))
    }

    @Test
    fun aTagTheCameraDidNotWriteIsNotAdded() {
        val data = jpeg(ByteOrder.LITTLE_ENDIAN, withIso = false)
        val before = data.copyOf()
        val report = ExifPatcher.patch(data, 817, null, null)
        assertTrue(report.patched.isEmpty())
        assertEquals(setOf(ExifPatcher.ISO), report.missing)
        assertArrayEquals(before, data)
    }

    @Test
    fun aJpegWithoutExifIsLeftAlone() {
        val data = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xDA.toByte(), 0, 2, 1, 2)
        val before = data.copyOf()
        assertTrue(ExifPatcher.patch(data, 817, 5.9f, 24).patched.isEmpty())
        assertArrayEquals(before, data)
    }

    @Test
    fun somethingThatIsNotAJpegIsLeftAlone() {
        val data = byteArrayOf(1, 2, 3)
        assertTrue(ExifPatcher.patch(data, 817, 5.9f, 24).patched.isEmpty())
    }

    @Test
    fun aCutOffHeaderDoesNotThrow() {
        val data = jpeg(ByteOrder.LITTLE_ENDIAN).copyOf(30)
        ExifPatcher.patch(data, 817, 5.9f, 24)
    }
}
