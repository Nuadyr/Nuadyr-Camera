package com.camerakit.api.camera2.ext

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DngExifTest {

    // ---- a small TIFF writer and reader, written independently of DngExif so the two can check each other ----

    private class Tag(val id: Int, val type: Int, val count: Int, val data: ByteArray)

    /** A directory to write: its tags, and which tags point at another directory. */
    private class Dir(val tags: List<Tag>, val children: Map<Int, Dir> = emptyMap())

    private class Parsed(val tags: Map<Int, Tag>, val children: Map<Int, Parsed>)

    private fun u16(value: Int, le: Boolean) =
        if (le) byteArrayOf(value.toByte(), (value shr 8).toByte()) else byteArrayOf((value shr 8).toByte(), value.toByte())

    private fun u32(value: Long, le: Boolean) =
        if (le) u16((value and 0xFFFF).toInt(), true) + u16((value shr 16).toInt(), true)
        else u16((value shr 16).toInt(), false) + u16((value and 0xFFFF).toInt(), false)

    private fun short(id: Int, value: Int, le: Boolean) = Tag(id, 3, 1, u16(value, le))
    private fun long(id: Int, value: Long, le: Boolean) = Tag(id, 4, 1, u32(value, le))
    private fun ascii(id: Int, text: String) = Tag(id, 2, text.length + 1, text.toByteArray() + 0)
    private fun rational(id: Int, num: Long, den: Long, le: Boolean) = Tag(id, 5, 1, u32(num, le) + u32(den, le))
    private fun undefined(id: Int, bytes: ByteArray) = Tag(id, 7, bytes.size, bytes)

    private fun typeSize(type: Int) = intArrayOf(0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8, 4)[type]

    /** Writes [root] as a TIFF file; a tag listed in [Dir.children] becomes a LONG pointer to that directory. */
    private fun tiff(root: Dir, le: Boolean, padding: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(if (le) byteArrayOf(0x49, 0x49) else byteArrayOf(0x4D, 0x4D))
        out.write(u16(42, le))
        out.write(u32(8L + padding, le))
        out.write(ByteArray(padding)) // moves everything later, as a header or a thumbnail would
        writeDir(root, out, le, padding)
        return out.toByteArray()
    }

    private fun writeDir(dir: Dir, out: ByteArrayOutputStream, le: Boolean, base: Int): Int {
        // Children and values are appended after the table; the table is written last, into place.
        val start = out.size()
        val table = dir.tags.size * 12 + 2 + 4
        val tail = ByteArrayOutputStream()
        val entries = ByteArrayOutputStream()
        val sorted = dir.tags.sortedBy { it.id }
        var cursor = start + table
        val childOffsets = HashMap<Int, Int>()
        // First lay out values, then children.
        val valueBlobs = ArrayList<ByteArray>()
        for (tag in sorted) {
            val length = tag.count * typeSize(tag.type)
            if (dir.children.containsKey(tag.id)) continue
            if (length > 4) {
                valueBlobs.add(tag.data + ByteArray(tag.data.size and 1))
            }
        }
        var valueCursor = cursor
        var blobIndex = 0
        val valueOffsets = HashMap<Int, Int>()
        for (tag in sorted) {
            if (dir.children.containsKey(tag.id)) continue
            if (tag.count * typeSize(tag.type) > 4) {
                valueOffsets[tag.id] = valueCursor
                valueCursor += valueBlobs[blobIndex].size
                blobIndex++
            }
        }
        for (blob in valueBlobs) tail.write(blob)
        val childStart = start + table + tail.size()
        // Placeholder pass for the children's own offsets.
        var next = childStart
        val childBytes = ArrayList<Pair<Int, Dir>>()
        for (tag in sorted) {
            val child = dir.children[tag.id] ?: continue
            childOffsets[tag.id] = next
            childBytes.add(next to child)
            next += sizeOf(child)
        }
        for (tag in sorted) {
            entries.write(u16(tag.id, le))
            entries.write(u16(tag.type, le))
            if (dir.children.containsKey(tag.id)) {
                entries.write(u32(1, le))
                entries.write(u32(childOffsets.getValue(tag.id).toLong(), le))
            } else {
                entries.write(u32(tag.count.toLong(), le))
                val length = tag.count * typeSize(tag.type)
                if (length > 4) {
                    entries.write(u32(valueOffsets.getValue(tag.id).toLong(), le))
                } else {
                    entries.write(tag.data + ByteArray(4 - tag.data.size))
                }
            }
        }
        out.write(u16(sorted.size, le))
        out.write(entries.toByteArray())
        out.write(u32(0, le))
        out.write(tail.toByteArray())
        for ((at, child) in childBytes) {
            check(out.size() == at) { "child at ${out.size()} expected $at" }
            writeDir(child, out, le, base)
        }
        return start
    }

    private fun sizeOf(dir: Dir): Int {
        var size = 2 + dir.tags.size * 12 + 4
        for (tag in dir.tags) {
            if (dir.children.containsKey(tag.id)) continue
            val length = tag.count * typeSize(tag.type)
            if (length > 4) size += length + (length and 1)
        }
        for (child in dir.children.values) size += sizeOf(child)
        return size
    }

    private fun parse(bytes: ByteArray, offset: Int, le: Boolean, pointerTags: Set<Int>): Parsed {
        fun r16(at: Int) = if (le) (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)
        else ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)
        fun r32(at: Int): Long = if (le) (r16(at).toLong() or (r16(at + 2).toLong() shl 16))
        else ((r16(at).toLong() shl 16) or r16(at + 2).toLong())
        val tags = LinkedHashMap<Int, Tag>()
        val children = LinkedHashMap<Int, Parsed>()
        val n = r16(offset)
        var previous = -1
        for (i in 0 until n) {
            val at = offset + 2 + i * 12
            val id = r16(at)
            assertTrue("tags must ascend", id > previous)
            previous = id
            val type = r16(at + 2)
            val count = r32(at + 4).toInt()
            if (id in pointerTags) {
                children[id] = parse(bytes, r32(at + 8).toInt(), le, pointerTags)
                continue
            }
            val length = count * typeSize(type)
            val data = if (length <= 4) bytes.copyOfRange(at + 8, at + 8 + length)
            else {
                val valueAt = r32(at + 8).toInt()
                assertEquals("values must sit on even offsets", 0, valueAt and 1)
                bytes.copyOfRange(valueAt, valueAt + length)
            }
            tags[id] = Tag(id, type, count, data)
        }
        return Parsed(tags, children)
    }

    private val pointers = setOf(0x8769, 0x8825, 0xA005, 0xC7A1)

    /** A DNG laid out like the platform's DngCreator makes one: a main directory with picture-layout tags and a thumbnail span, an Exif directory, a GPS directory and a SubIFDs pointer. */
    private fun dng(le: Boolean, orientation: Int = 6, gps: Boolean = true, padding: Int = 0): ByteArray {
        val interop = Dir(listOf(ascii(0x0001, "R98"), undefined(0x0002, byteArrayOf(0x30, 0x31, 0x30, 0x30))))
        val nested = Dir(
            listOf(
                rational(0x829A, 1, 60, le), // ExposureTime
                short(0x8827, 800, le), // ISO
                ascii(0xA434, "Nested Lens"), // LensModel
            )
        )
        val exif = Dir(
            listOf(
                rational(0x829A, 1, 120, le), // ExposureTime
                rational(0x829D, 18, 10, le), // FNumber
                short(0x8827, 640, le), // ISO
                ascii(0x9003, "2026:12:02 11:13:00"), // DateTimeOriginal
                rational(0x920A, 6900, 1000, le), // FocalLength
                undefined(0x927C, ByteArray(37) { (it * 7).toByte() }), // MakerNote: opaque bytes
                undefined(0xA432, ByteArray(32) { it.toByte() }), // a long UNDEFINED with an odd size neighbour below
                undefined(0xA433, ByteArray(5) { 9 }), // odd size, out of line
                long(0xA002, 4000, le), // PixelXDimension, of the raw frame
                long(0xA003, 3000, le), // PixelYDimension
                long(0xA005, 0, le), // pointer to the Interoperability directory
                long(0xC7A1, 0, le), // a vendor pointer to another metadata IFD
            ),
            mapOf(0xA005 to interop, 0xC7A1 to nested),
        )
        val gpsDir = Dir(
            listOf(
                Tag(0x0000, 1, 4, byteArrayOf(2, 3, 0, 0)),
                ascii(0x0001, "N"),
                Tag(0x0002, 5, 3, u32(51, le) + u32(1, le) + u32(27, le) + u32(1, le) + u32(3000, le) + u32(100, le)),
                ascii(0x0005, "E"),
                Tag(0x0007, 5, 3, u32(2, le) + u32(1, le) + u32(0, le) + u32(1, le) + u32(0, le) + u32(1, le)),
            ),
        )
        val tags = mutableListOf(
            long(0x00FE, 1, le), // NewSubfileType
            long(0x0100, 256, le), long(0x0101, 192, le), // ImageWidth, ImageLength
            Tag(0x0102, 3, 3, u16(8, le) + u16(8, le) + u16(8, le)), // BitsPerSample (out of line)
            short(0x0103, 1, le), short(0x0106, 2, le), // Compression, Photometric
            long(0x0111, 4096, le), // StripOffsets
            short(0x0112, orientation, le),
            short(0x0115, 3, le), long(0x0116, 192, le), long(0x0117, 147456, le), short(0x011C, 1, le),
            ascii(0x010F, "Google"), ascii(0x0110, "Pixel 9 Pro XL"), ascii(0x0131, "Nuadyr Camera"),
            ascii(0x0132, "2026:12:02 11:13:00"),
            long(0x014A, 12345, le), // SubIFDs: a pointer into the file that would dangle in a PNG
            Tag(0xC612, 1, 4, byteArrayOf(1, 4, 0, 0)), // DNGVersion
            Tag(0xC621, 10, 9, ByteArray(72) { (it + 1).toByte() }), // ColorMatrix1 (SRATIONAL x9)
        )
        val children = mutableMapOf(0x8769 to exif)
        tags.add(long(0x8769, 0, le))
        if (gps) {
            children[0x8825] = gpsDir
            tags.add(long(0x8825, 0, le))
        }
        return tiff(Dir(tags, children), le, padding)
    }

    private fun readBack(block: ByteArray): Parsed {
        val le = block[0] == 0x49.toByte()
        return parse(block, 8, le, pointers)
    }

    // ---- tests ----

    @Test
    fun everyExifGpsAndMainTagIsCarriedOver_littleEndian() = checkCarriedOver(le = true)

    @Test
    fun everyExifGpsAndMainTagIsCarriedOver_bigEndian() = checkCarriedOver(le = false)

    private fun checkCarriedOver(le: Boolean) {
        val source = dng(le, padding = 6)
        val block = DngExif.extract(source, pixelWidth = 3000, pixelHeight = 4000)
        assertNotNull(block)
        block!!
        assertEquals("byte order of the DNG is kept", le, block[0] == 0x49.toByte())
        val original = parse(source, 8 + 6, le, pointers).let { it }
        val result = readBack(block)

        // Descriptive main tags, DNG colour tags included, byte for byte.
        for (id in intArrayOf(0x010F, 0x0110, 0x0131, 0x0132, 0xC612, 0xC621)) {
            assertArrayEquals("main tag %04X".format(id), original.tags.getValue(id).data, result.tags.getValue(id).data)
            assertEquals(original.tags.getValue(id).type, result.tags.getValue(id).type)
            assertEquals(original.tags.getValue(id).count, result.tags.getValue(id).count)
        }
        // Every tag of the Exif directory (maker note, odd-sized and long values included), bar the two sizes.
        val exifIn = original.children.getValue(0x8769)
        val exifOut = result.children.getValue(0x8769)
        for ((id, tag) in exifIn.tags) {
            if (id == 0xA002 || id == 0xA003) continue
            if (id == 0xC7A1) continue // checked separately as a nested metadata IFD
            assertArrayEquals("exif tag %04X".format(id), tag.data, exifOut.tags.getValue(id).data)
            assertEquals(tag.type, exifOut.tags.getValue(id).type)
            assertEquals(tag.count, exifOut.tags.getValue(id).count)
        }
        assertEquals(exifIn.tags.keys - setOf(0xC7A1), exifOut.tags.keys)
        // Interoperability, nested metadata and GPS directories.
        val nestedIn = exifIn.children.getValue(0xC7A1)
        val nestedOut = exifOut.children.getValue(0xC7A1)
        assertEquals(nestedIn.tags.keys, nestedOut.tags.keys)
        for ((id, tag) in nestedIn.tags) assertArrayEquals("nested exif tag %04X".format(id), tag.data, nestedOut.tags.getValue(id).data)
        val interopIn = exifIn.children.getValue(0xA005)
        val interopOut = exifOut.children.getValue(0xA005)
        assertEquals(interopIn.tags.keys, interopOut.tags.keys)
        for ((id, tag) in interopIn.tags) assertArrayEquals(tag.data, interopOut.tags.getValue(id).data)
        val gpsIn = original.children.getValue(0x8825)
        val gpsOut = result.children.getValue(0x8825)
        assertEquals(gpsIn.tags.keys, gpsOut.tags.keys)
        for ((id, tag) in gpsIn.tags) assertArrayEquals("gps tag $id", tag.data, gpsOut.tags.getValue(id).data)
    }

    @Test
    fun theDngsPictureLayoutTagsAreLeftOut() {
        val result = readBack(DngExif.extract(dng(le = false), 3000, 4000)!!)
        val dropped = intArrayOf(
            0x00FE, 0x0100, 0x0101, 0x0102, 0x0103, 0x0106, 0x0111, 0x0115, 0x0116, 0x0117, 0x011C, 0x014A,
        )
        for (id in dropped) assertFalse("tag %04X is a layout tag of the DNG".format(id), result.tags.containsKey(id))
    }

    @Test
    fun orientationIsWrittenAsNormalBecauseThePngIsAlreadyUpright() {
        for (le in listOf(true, false)) {
            for (orientation in listOf(1, 3, 6, 8)) {
                val result = readBack(DngExif.extract(dng(le, orientation), 3000, 4000)!!)
                val tag = result.tags.getValue(0x0112)
                assertEquals(3, tag.type)
                assertEquals(1, tag.count)
                assertArrayEquals(u16(1, le), tag.data)
            }
        }
    }

    @Test
    fun pixelDimensionsAreTheSizeOfThePng() {
        val result = readBack(DngExif.extract(dng(le = false), pixelWidth = 3000, pixelHeight = 4000)!!)
        val exif = result.children.getValue(0x8769)
        assertArrayEquals(u32(3000, false), exif.tags.getValue(0xA002).data)
        assertArrayEquals(u32(4000, false), exif.tags.getValue(0xA003).data)
    }

    @Test
    fun aNonPositiveSizeLeavesThePixelDimensionsAsTheyAre() {
        val result = readBack(DngExif.extract(dng(le = false), 0, 0)!!)
        val exif = result.children.getValue(0x8769)
        assertArrayEquals(u32(4000, false), exif.tags.getValue(0xA002).data)
        assertArrayEquals(u32(3000, false), exif.tags.getValue(0xA003).data)
    }

    @Test
    fun aDngWithoutGpsGivesNoGpsDirectory() {
        val result = readBack(DngExif.extract(dng(le = true, gps = false), 3000, 4000)!!)
        assertFalse(result.children.containsKey(0x8825))
        assertTrue(result.children.containsKey(0x8769))
    }

    @Test
    fun theDngIsNotChanged() {
        val source = dng(le = true)
        val copy = source.copyOf()
        DngExif.extract(source, 3000, 4000)
        assertArrayEquals(copy, source)
    }

    @Test
    fun theBlockIsAStandaloneTiffWhosePointersStayInsideIt() {
        val source = dng(le = false, padding = 100)
        val block = DngExif.extract(source, 3000, 4000)!!
        // parse() follows every pointer and every value offset and would fail with an index error outside the block.
        readBack(block)
        // Nothing of the DNG's own layout (here 100 bytes of padding before the first directory) is carried along.
        assertTrue(block.size < source.size)
    }

    @Test
    fun notATiffGivesNull() {
        assertNull(DngExif.extract(ByteArray(0), 1, 1))
        assertNull(DngExif.extract(ByteArray(64), 1, 1))
        assertNull(DngExif.extract("not a tiff file at all".toByteArray(), 1, 1))
        assertNull(DngExif.extract(byteArrayOf(0x49, 0x49, 0x2A, 0x00, 0x08, 0x00, 0x00, 0x00), 1, 1)) // no directory
    }

    @Test
    fun aDamagedFileNeverThrowsAndKeepsWhatItCan() {
        val source = dng(le = true)
        // Truncated anywhere: never an exception.
        for (cut in 0 until source.size step 7) DngExif.extract(source.copyOf(cut), 1, 1)
        // A value offset pointing outside the file loses that tag only.
        val damaged = source.copyOf()
        val make = DngExifOffsets.valueOffsetField(damaged, tag = 0x010F)
        damaged[make] = 0x7F
        damaged[make + 1] = 0x7F
        damaged[make + 2] = 0x7F
        damaged[make + 3] = 0x7F
        val result = readBack(DngExif.extract(damaged, 3000, 4000)!!)
        assertFalse(result.tags.containsKey(0x010F))
        assertTrue(result.tags.containsKey(0x0110))
    }

    /** Finds the 4 bytes of a main-directory tag's value field in a little-endian test file. */
    private object DngExifOffsets {
        fun valueOffsetField(file: ByteArray, tag: Int): Int {
            val ifd = (file[4].toInt() and 0xFF) or ((file[5].toInt() and 0xFF) shl 8)
            val n = (file[ifd].toInt() and 0xFF) or ((file[ifd + 1].toInt() and 0xFF) shl 8)
            for (i in 0 until n) {
                val at = ifd + 2 + i * 12
                if (((file[at].toInt() and 0xFF) or ((file[at + 1].toInt() and 0xFF) shl 8)) == tag) return at + 8
            }
            error("no such tag")
        }
    }
}
