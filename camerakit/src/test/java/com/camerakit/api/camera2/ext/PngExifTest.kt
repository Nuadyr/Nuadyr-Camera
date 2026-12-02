package com.camerakit.api.camera2.ext

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import javax.imageio.ImageIO
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PngExifTest {

    private class Chunk(val type: String, val data: ByteArray)

    private fun u32(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or
            ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)

    /** Splits a PNG into chunks and checks every CRC on the way. */
    private fun chunks(png: ByteArray): List<Chunk> {
        val list = ArrayList<Chunk>()
        var at = 8
        while (at < png.size) {
            val length = u32(png, at)
            val type = String(png, at + 4, 4, Charsets.US_ASCII)
            val data = png.copyOfRange(at + 8, at + 8 + length)
            val crc = CRC32().apply { update(png, at + 4, 4 + length) }.value
            assertEquals("CRC of $type", crc, u32(png, at + 8 + length).toLong() and 0xFFFFFFFFL)
            list.add(Chunk(type, data))
            at += 12 + length
        }
        assertEquals(png.size, at)
        return list
    }

    private fun png(width: Int = 16, height: Int = 12): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, (0xFF shl 24) or (x * 15 shl 16) or (y * 20 shl 8) or 0x40)
        val out = ByteArrayOutputStream()
        check(ImageIO.write(image, "png", out))
        return out.toByteArray()
    }

    private val exif = byteArrayOf(0x4D, 0x4D, 0x00, 0x2A, 0, 0, 0, 8, 0, 0, 0, 0, 0, 0)

    @Test
    fun theExifChunkSitsBeforeTheFirstImageDataChunk() {
        val source = png()
        val result = PngExif.embed(source, source.size, exif)!!
        val types = chunks(result).map { it.type }
        assertEquals(1, types.count { it == "eXIf" })
        assertTrue(types.indexOf("eXIf") < types.indexOf("IDAT"))
        assertEquals("IHDR", types.first())
        assertEquals("IEND", types.last())
        assertArrayEquals(exif, chunks(result).first { it.type == "eXIf" }.data)
    }

    @Test
    fun everyOtherChunkIsCopiedUnchangedAndInOrder() {
        val source = png()
        val result = PngExif.embed(source, source.size, exif)!!
        val before = chunks(source)
        val after = chunks(result).filter { it.type != "eXIf" }
        assertEquals(before.map { it.type }, after.map { it.type })
        for (i in before.indices) assertArrayEquals(before[i].data, after[i].data)
    }

    @Test
    fun thePictureStillDecodesToTheSamePixels() {
        val source = png()
        val result = PngExif.embed(source, source.size, exif)!!
        val a = ImageIO.read(source.inputStream())
        val b = ImageIO.read(result.inputStream())
        assertEquals(a.width, b.width)
        assertEquals(a.height, b.height)
        for (y in 0 until a.height) for (x in 0 until a.width) assertEquals(a.getRGB(x, y), b.getRGB(x, y))
    }

    @Test
    fun aBufferLongerThanThePngIsReadOnlyUpToItsLength() {
        val source = png()
        val padded = source + ByteArray(1000) { 0x55 }
        val result = PngExif.embed(padded, source.size, exif)!!
        assertArrayEquals(PngExif.embed(source, source.size, exif), result)
    }

    @Test
    fun anExistingExifChunkIsReplacedWhereverItIs() {
        val source = png()
        val once = PngExif.embed(source, source.size, byteArrayOf(1, 2, 3))!!
        val twice = PngExif.embed(once, once.size, exif)!!
        val exifChunks = chunks(twice).filter { it.type == "eXIf" }
        assertEquals(1, exifChunks.size)
        assertArrayEquals(exif, exifChunks.single().data)

        // One after the pixels, before IEND, as some writers put it.
        val iend = once.size - 12
        val late = once.copyOfRange(0, iend) + chunkBytes("eXIf", byteArrayOf(9, 9)) + once.copyOfRange(iend, once.size)
        val replaced = PngExif.embed(late, late.size, exif)!!
        val kept = chunks(replaced).filter { it.type == "eXIf" }
        assertEquals(1, kept.size)
        assertArrayEquals(exif, kept.single().data)
    }

    @Test
    fun notAWellFormedPngGivesNull() {
        val source = png()
        assertNull(PngExif.embed(ByteArray(0), 0, exif))
        assertNull(PngExif.embed(ByteArray(50), 50, exif))
        assertNull(PngExif.embed(source, source.size - 5, exif)) // cut inside the last chunk
        assertNull(PngExif.embed(source, source.size + 1, exif)) // length beyond the buffer
        val noPixels = source.copyOfRange(0, 8) + chunkBytes("IHDR", ByteArray(13)) + chunkBytes("IEND", ByteArray(0))
        assertNull(PngExif.embed(noPixels, noPixels.size, exif))
        val wrongSignature = source.copyOf().also { it[1] = 0x51 }
        assertNull(PngExif.embed(wrongSignature, wrongSignature.size, exif))
    }

    @Test
    fun aLargeBlockWorks() {
        val source = png()
        val big = ByteArray(300_000) { it.toByte() }
        val result = PngExif.embed(source, source.size, big)!!
        assertArrayEquals(big, chunks(result).first { it.type == "eXIf" }.data)
        assertNotNull(ImageIO.read(result.inputStream()))
    }

    private fun chunkBytes(type: String, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        fun w32(v: Long) = out.write(byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte()))
        w32(data.size.toLong())
        out.write(type.toByteArray(Charsets.US_ASCII))
        out.write(data)
        w32(CRC32().apply { update(type.toByteArray(Charsets.US_ASCII)); update(data) }.value)
        return out.toByteArray()
    }
}
