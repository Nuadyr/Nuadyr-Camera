package com.camerakit.api.camera2.ext

import android.media.ExifInterface
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DngOrientationTest {

    /**
     * A minimal TIFF: the 8-byte header, then an IFD with a NewSubfileType entry, the orientation entry and an
     * ImageWidth entry, so the tag is found in the middle of the list and not just at its start.
     */
    private fun tiff(littleEndian: Boolean, orientation: Int, type: Int = 3, count: Int = 1): ByteArray {
        val out = ArrayList<Byte>()
        fun u16(v: Int) {
            if (littleEndian) { out.add(v.toByte()); out.add((v shr 8).toByte()) } else { out.add((v shr 8).toByte()); out.add(v.toByte()) }
        }
        fun u32(v: Int) {
            if (littleEndian) { u16(v and 0xFFFF); u16(v ushr 16) } else { u16(v ushr 16); u16(v and 0xFFFF) }
        }
        out.add(if (littleEndian) 0x49 else 0x4D); out.add(if (littleEndian) 0x49 else 0x4D)
        u16(42)
        u32(8)
        u16(3) // three entries
        u16(0x00FE); u16(4); u32(1); u32(0) // NewSubfileType
        u16(0x0112); u16(type); u32(count)
        // A SHORT is left-justified in its 4-byte value field.
        u16(orientation); u16(0)
        u16(0x0100); u16(4); u32(1); u32(4000) // ImageWidth
        u32(0) // no next IFD
        return out.toByteArray()
    }

    @Test
    fun readsTheTagOfALittleEndianFile() {
        assertEquals(ExifInterface.ORIENTATION_ROTATE_90, DngOrientation.read(tiff(littleEndian = true, orientation = 6)))
    }

    @Test
    fun readsTheTagOfABigEndianFile() {
        assertEquals(ExifInterface.ORIENTATION_ROTATE_270, DngOrientation.read(tiff(littleEndian = false, orientation = 8)))
    }

    @Test
    fun writesTheTagInPlaceAndTouchesNothingElse() {
        for (littleEndian in listOf(true, false)) {
            val file = tiff(littleEndian, orientation = 6)
            val expected = tiff(littleEndian, orientation = 1)
            assertTrue(DngOrientation.write(file, ExifInterface.ORIENTATION_NORMAL))
            assertArrayEquals(expected, file)
            assertEquals(ExifInterface.ORIENTATION_NORMAL, DngOrientation.read(file))
        }
    }

    @Test
    fun putsTheOriginalTagBack() {
        val file = tiff(littleEndian = true, orientation = 3)
        val original = file.copyOf()
        val tag = DngOrientation.read(file)!!
        assertTrue(DngOrientation.write(file, ExifInterface.ORIENTATION_NORMAL))
        assertTrue(DngOrientation.write(file, tag))
        assertArrayEquals(original, file)
    }

    @Test
    fun refusesWhatIsNotATiffOrHasNoUsableTag() {
        assertNull(DngOrientation.read(ByteArray(0)))
        assertNull(DngOrientation.read(ByteArray(64)))
        assertNull(DngOrientation.read("JPEG not a tiff at all".toByteArray()))
        // The tag is there but is not a single SHORT.
        assertNull(DngOrientation.read(tiff(littleEndian = true, orientation = 6, type = 4)))
        assertNull(DngOrientation.read(tiff(littleEndian = true, orientation = 6, count = 2)))
        assertFalse(DngOrientation.write(tiff(littleEndian = true, orientation = 6, type = 4), 1))
    }

    @Test
    fun aFileCutOffInsideItsEntryListIsRefusedWithoutAnError() {
        val file = tiff(littleEndian = true, orientation = 6)
        val entryListEnd = 8 + 2 + 3 * 12
        for (length in 0 until entryListEnd) {
            assertNull(DngOrientation.read(file.copyOf(length)))
        }
        assertEquals(6, DngOrientation.read(file.copyOf(entryListEnd)))
    }

    @Test
    fun rejectsAnOrientationOutsideOneToEight() {
        val file = tiff(littleEndian = true, orientation = 6)
        assertFalse(DngOrientation.write(file, 0))
        assertFalse(DngOrientation.write(file, 9))
        assertEquals(6, DngOrientation.read(file))
    }

    @Test
    fun mapsOrientationsToClockwiseDegrees() {
        assertEquals(0, DngOrientation.degrees(ExifInterface.ORIENTATION_NORMAL))
        assertEquals(90, DngOrientation.degrees(ExifInterface.ORIENTATION_ROTATE_90))
        assertEquals(180, DngOrientation.degrees(ExifInterface.ORIENTATION_ROTATE_180))
        assertEquals(270, DngOrientation.degrees(ExifInterface.ORIENTATION_ROTATE_270))
        assertEquals(0, DngOrientation.degrees(ExifInterface.ORIENTATION_UNDEFINED))
    }
}
