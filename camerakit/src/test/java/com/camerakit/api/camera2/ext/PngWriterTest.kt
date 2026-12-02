package com.camerakit.api.camera2.ext

import java.io.ByteArrayInputStream
import java.util.zip.CRC32
import java.util.zip.Inflater
import javax.imageio.ImageIO
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PngWriterTest {

    private class Chunk(val type: String, val data: ByteArray)

    private fun u32(b: ByteArray, at: Int): Long =
        ((b[at].toLong() and 0xFF) shl 24) or ((b[at + 1].toLong() and 0xFF) shl 16) or
            ((b[at + 2].toLong() and 0xFF) shl 8) or (b[at + 3].toLong() and 0xFF)

    /** Splits a PNG into chunks, checking the signature, every CRC and that nothing is left over. */
    private fun chunks(png: ByteArray): List<Chunk> {
        assertArrayEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A), png.copyOf(8))
        val list = ArrayList<Chunk>()
        var at = 8
        while (at < png.size) {
            val length = u32(png, at).toInt()
            val type = String(png, at + 4, 4, Charsets.US_ASCII)
            val crc = CRC32().apply { update(png, at + 4, 4 + length) }.value
            assertEquals("CRC of $type", crc, u32(png, at + 8 + length))
            list.add(Chunk(type, png.copyOfRange(at + 8, at + 8 + length)))
            at += 12 + length
        }
        assertEquals(png.size, at)
        return list
    }

    /** A picture whose bytes are all different, so a misplaced byte shows. */
    private fun pixels(width: Int, height: Int, opaque: Boolean = true): ByteArray {
        val bytes = ByteArray(width * height * 4)
        for (i in bytes.indices) bytes[i] = ((i * 31 + i / 7) and 0xFF).toByte()
        if (opaque) for (i in 3 until bytes.size step 4) bytes[i] = -1
        return bytes
    }

    @Test
    fun rgbaPictureDecodesToTheSamePixels() {
        val w = 37; val h = 29
        val src = pixels(w, h, opaque = false)
        val png = PngWriter.write(src, w, h, hasAlpha = true, color = null, exif = null)!!
        val image = ImageIO.read(ByteArrayInputStream(png))
        assertEquals(w, image.width); assertEquals(h, image.height)
        for (y in 0 until h) for (x in 0 until w) {
            val i = (y * w + x) * 4
            val argb = ((src[i + 3].toInt() and 0xFF) shl 24) or ((src[i].toInt() and 0xFF) shl 16) or
                ((src[i + 1].toInt() and 0xFF) shl 8) or (src[i + 2].toInt() and 0xFF)
            assertEquals("pixel $x,$y", argb, image.getRGB(x, y))
        }
    }

    @Test
    fun opaquePictureWithoutAlphaIsRgbAndDecodesToTheSameColours() {
        val w = 50; val h = 40
        val src = pixels(w, h)
        val png = PngWriter.write(src, w, h, hasAlpha = false, color = null, exif = null)!!
        val header = chunks(png).first { it.type == "IHDR" }.data
        assertEquals(2, header[9].toInt())
        val image = ImageIO.read(ByteArrayInputStream(png))
        for (y in 0 until h) for (x in 0 until w) {
            val i = (y * w + x) * 4
            val rgb = ((src[i].toInt() and 0xFF) shl 16) or ((src[i + 1].toInt() and 0xFF) shl 8) or (src[i + 2].toInt() and 0xFF)
            assertEquals(rgb, image.getRGB(x, y) and 0xFFFFFF)
        }
    }

    @Test
    fun theImageDataIsNotCompressed() {
        // 300 x 100 RGBA is 120 KB of rows: two full stored blocks and a part. Every block must be of type "stored".
        val w = 300; val h = 100
        val png = PngWriter.write(pixels(w, h), w, h, hasAlpha = true, color = null, exif = null)!!
        val idat = chunks(png).filter { it.type == "IDAT" }
        assertEquals(1, idat.size)
        val z = idat.single().data
        val raw = h * (1 + w * 4)
        assertEquals(0x78, z[0].toInt() and 0xFF)
        assertEquals(0, ((z[0].toInt() and 0xFF) * 256 + (z[1].toInt() and 0xFF)) % 31)
        var at = 2; var seen = 0; var blocks = 0
        while (seen < raw) {
            val header = z[at].toInt() and 0xFF
            assertEquals("block type is stored (00)", 0, (header shr 1) and 3)
            val len = (z[at + 1].toInt() and 0xFF) or ((z[at + 2].toInt() and 0xFF) shl 8)
            val nlen = (z[at + 3].toInt() and 0xFF) or ((z[at + 4].toInt() and 0xFF) shl 8)
            assertEquals(len.inv() and 0xFFFF, nlen)
            assertTrue(len <= 65535)
            seen += len; at += 5 + len; blocks++
            assertEquals("final bit only on the last block", seen >= raw, (header and 1) == 1)
        }
        assertEquals(raw, seen)
        assertTrue(blocks >= 2)
        assertEquals("zlib stream is exactly blocks plus Adler-32", z.size, at + 4)
        // And the file is the raw bytes plus framing, nothing smaller: no compression happened.
        assertTrue(png.size > raw)
        assertTrue(png.size < raw + 400)
    }

    @Test
    fun inflatingTheStreamGivesTheFilterBytesAndTheRows() {
        val w = 33; val h = 20
        val src = pixels(w, h)
        val png = PngWriter.write(src, w, h, hasAlpha = true, color = null, exif = null)!!
        val z = chunks(png).first { it.type == "IDAT" }.data
        val inflater = Inflater()
        inflater.setInput(z)
        val out = ByteArray(h * (1 + w * 4))
        assertEquals(out.size, inflater.inflate(out))
        assertTrue(inflater.finished()) // the Adler-32 was checked by the inflater
        for (y in 0 until h) {
            assertEquals(0, out[y * (1 + w * 4)].toInt())
            assertArrayEquals(src.copyOfRange(y * w * 4, (y + 1) * w * 4), out.copyOfRange(y * (1 + w * 4) + 1, (y + 1) * (1 + w * 4)))
        }
    }

    @Test
    fun aBlockBoundaryInsideARowIsHandled() {
        // Row of 1 + 4 * 20001 bytes: the first block ends in the middle of row 1.
        val w = 20001; val h = 3
        val src = pixels(w, h)
        val png = PngWriter.write(src, w, h, hasAlpha = true, color = null, exif = null)!!
        val image = ImageIO.read(ByteArrayInputStream(png))
        assertEquals(w, image.width)
        val i = ((h - 1) * w + w - 1) * 4
        assertEquals(src[i].toInt() and 0xFF, (image.getRGB(w - 1, h - 1) shr 16) and 0xFF)
    }

    @Test
    fun exifChunkIsWrittenBeforeTheImageData() {
        val exif = byteArrayOf(0x4D, 0x4D, 0x00, 0x2A, 0, 0, 0, 8, 0, 0, 0, 0, 0, 0)
        val png = PngWriter.write(pixels(8, 8), 8, 8, hasAlpha = false, color = PngColor.SRGB, exif = exif)!!
        val list = chunks(png)
        assertEquals(1, list.count { it.type == "eXIf" })
        assertArrayEquals(exif, list.first { it.type == "eXIf" }.data)
        assertTrue(list.indexOfFirst { it.type == "eXIf" } < list.indexOfFirst { it.type == "IDAT" })
        assertEquals("IHDR", list.first().type)
        assertEquals("IEND", list.last().type)
        assertNotNull(ImageIO.read(ByteArrayInputStream(png)))
    }

    @Test
    fun noExifGivesNoExifChunk() {
        val png = PngWriter.write(pixels(4, 4), 4, 4, hasAlpha = false, color = null, exif = null)!!
        assertFalse(chunks(png).any { it.type == "eXIf" })
    }

    @Test
    fun srgbWritesTheSrgbChunkWithItsGammaAndChromaticities() {
        val png = PngWriter.write(pixels(4, 4), 4, 4, hasAlpha = false, color = PngColor.SRGB, exif = null)!!
        val types = chunks(png).map { it.type }
        assertEquals(listOf("IHDR", "sRGB", "gAMA", "cHRM", "IDAT", "IEND"), types)
        val gamma = chunks(png).first { it.type == "gAMA" }.data
        assertEquals(45455L, u32(gamma, 0))
        assertEquals(31270L, u32(chunks(png).first { it.type == "cHRM" }.data, 0))
    }

    @Test
    fun anotherColourSpaceWritesItsOwnChromaticitiesAndGamma() {
        val p3 = floatArrayOf(0.3127f, 0.3290f, 0.680f, 0.320f, 0.265f, 0.690f, 0.150f, 0.060f)
        val png = PngWriter.write(pixels(4, 4), 4, 4, hasAlpha = false, color = PngColor(false, p3, 0.45455f), exif = null)!!
        val list = chunks(png)
        assertFalse(list.any { it.type == "sRGB" })
        val chrm = list.first { it.type == "cHRM" }.data
        assertEquals(68000L, u32(chrm, 8))
        assertEquals(69000L, u32(chrm, 20))
    }

    @Test
    fun badArgumentsGiveNull() {
        assertNull(PngWriter.write(ByteArray(16), 0, 4, true, null, null))
        assertNull(PngWriter.write(ByteArray(16), 4, 0, true, null, null))
        assertNull(PngWriter.write(ByteArray(15), 2, 2, true, null, null)) // wrong array size
        assertNull(PngWriter.write(ByteArray(16), 3, 2, true, null, null))
    }

    @Test
    fun thePixelsAreNotChanged() {
        val src = pixels(10, 10)
        val copy = src.copyOf()
        PngWriter.write(src, 10, 10, hasAlpha = false, color = null, exif = null)
        assertArrayEquals(copy, src)
    }
}
