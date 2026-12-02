package com.camerakit.api.camera2.ext

/**
 * Lifts the EXIF metadata out of a DNG held in memory and re-packs it as a standalone EXIF block (a small TIFF
 * structure, the bytes of a PNG `eXIf` chunk; see [PngExif]).
 *
 * Why it exists: the PNG pipeline decodes the DNG to pixels and compresses those, and a platform PNG compressor writes
 * no metadata at all, so without this the saved PNG carries none of what the camera recorded (make, model, exposure
 * time, ISO, aperture, focal length, flash, white balance, capture time, lens, GPS when present, ...).
 *
 * What is copied: every tag of the first IFD (the DNG's "main" image directory), of the Exif IFD, of the GPS IFD and of
 * the Interoperability IFD, value for value and in the byte order of the DNG. Nothing is read through a typed model, so
 * a tag this class has never heard of (a vendor tag, a DNG colour tag, a maker note) travels as well as a known one.
 *
 * What is not copied, because it describes the layout of the DNG's own pixel data and would be wrong, or a dangling
 * pointer, next to different pixels: the strip / tile / thumbnail offsets and sizes, the pixel layout tags (width,
 * length, bits per sample, compression, photometric interpretation, samples per pixel, rows per strip, planar
 * configuration), the sub-file type tags and the SubIFDs pointer (the raw sensor frame's own directory). Two values
 * are corrected for the PNG instead of copied, so that a viewer which honours them does not misread the picture:
 *  - Orientation is written as "normal" (1): the PNG is turned upright already, and the DNG's tag would turn it twice;
 *  - PixelXDimension / PixelYDimension, when the DNG has them, are written as the size of the PNG.
 *
 * Pure arithmetic on bytes, so it runs on the JVM in unit tests. Malformed input never throws: a tag that cannot be
 * read in full is left out and the rest is kept.
 */
object DngExif {

    /**
     * The EXIF block of [dng] for a PNG of [pixelWidth] x [pixelHeight] pixels that is already upright, or null when
     * [dng] is not a TIFF or holds no EXIF tag worth writing (the caller then has to keep the DNG to keep the data).
     * [dng] is not changed. A non-positive size leaves the pixel dimension tags as they are.
     */
    fun extract(dng: ByteArray, pixelWidth: Int, pixelHeight: Int): ByteArray? {
        val source = Source.open(dng) ?: return null
        val main = source.readIfd(source.firstIfdOffset()) ?: return null

        val exif = main.pointer(TAG_EXIF_IFD)?.let { source.readIfd(it, followNestedChildren = true) }
        val interop = exif?.pointer(TAG_INTEROP_IFD)?.let { source.readIfd(it, followNestedChildren = true) }
        val gps = main.pointer(TAG_GPS_IFD)?.let { source.readIfd(it, followNestedChildren = true) }

        val order = source.order
        val mainOut = main.entries.filter { it.tag !in MAIN_IFD_DROPPED && it.tag !in POINTER_TAGS }.map {
            if (it.tag == TAG_ORIENTATION) shortEntry(order, it.tag, ORIENTATION_NORMAL) else it
        }.toMutableList()
        val exifOut = exif?.entries?.filter { it.tag !in POINTER_TAGS }?.map {
            if (pixelWidth > 0 && it.tag == TAG_PIXEL_X) longEntry(order, it.tag, pixelWidth)
            else if (pixelHeight > 0 && it.tag == TAG_PIXEL_Y) longEntry(order, it.tag, pixelHeight)
            else it
        }?.toMutableList() ?: mutableListOf()
        val interopOut = interop?.entries?.filter { it.tag !in POINTER_TAGS }?.toMutableList() ?: mutableListOf()
        val gpsOut = gps?.entries?.filter { it.tag !in POINTER_TAGS }?.toMutableList() ?: mutableListOf()

        // Nothing but structure (or nothing at all): there is no metadata to hand over.
        if (mainOut.isEmpty() && exifOut.isEmpty() && gpsOut.isEmpty() && interopOut.isEmpty()) return null

        val interopIfd = if (interopOut.isEmpty()) null else Ifd(interopOut)
        if (interopIfd != null) exifOut.add(pointerEntry(order, TAG_INTEROP_IFD, interopIfd))
        val exifIfd = if (exifOut.isEmpty()) null else Ifd(exifOut)
        if (exifIfd != null) mainOut.add(pointerEntry(order, TAG_EXIF_IFD, exifIfd))
        val gpsIfd = if (gpsOut.isEmpty()) null else Ifd(gpsOut)
        if (gpsIfd != null) mainOut.add(pointerEntry(order, TAG_GPS_IFD, gpsIfd))

        return Writer(order).write(Ifd(mainOut))
    }

    /** A tag as it is stored: its type, its count and its value bytes in the file's byte order. [child] is set on a pointer to another directory. */
    private class Entry(val tag: Int, val type: Int, val count: Long, val data: ByteArray, val child: Ifd? = null)

    private class Ifd(entries: List<Entry>) {
        /** TIFF wants the entries of a directory in ascending tag order. */
        val entries: List<Entry> = entries.sortedBy { it.tag }
    }

    /** A directory as read: its entries, and the offsets its pointer tags hold. */
    private class ReadIfd(val entries: List<Entry>, private val pointers: Map<Int, Long>) {
        fun pointer(tag: Int): Long? = pointers[tag]
    }

    private fun shortEntry(order: Order, tag: Int, value: Int): Entry =
        Entry(tag, TYPE_SHORT, 1, order.bytes16(value))

    private fun longEntry(order: Order, tag: Int, value: Int): Entry =
        Entry(tag, TYPE_LONG, 1, order.bytes32(value.toLong()))

    /** A LONG pointer to [child]; the offset itself is filled in when the file is laid out. */
    private fun pointerEntry(order: Order, tag: Int, child: Ifd): Entry =
        Entry(tag, TYPE_LONG, 1, order.bytes32(0), child)

    private class Order(val littleEndian: Boolean) {
        fun u16(b: ByteArray, at: Int): Int {
            val first = b[at].toInt() and BYTE_MASK
            val second = b[at + 1].toInt() and BYTE_MASK
            return if (littleEndian) first or (second shl BITS_PER_BYTE) else (first shl BITS_PER_BYTE) or second
        }

        fun u32(b: ByteArray, at: Int): Long {
            val low = u16(b, at + if (littleEndian) 0 else 2).toLong()
            val high = u16(b, at + if (littleEndian) 2 else 0).toLong()
            return (high shl BITS_PER_SHORT) or low
        }

        fun bytes16(value: Int): ByteArray {
            val low = (value and BYTE_MASK).toByte()
            val high = ((value shr BITS_PER_BYTE) and BYTE_MASK).toByte()
            return if (littleEndian) byteArrayOf(low, high) else byteArrayOf(high, low)
        }

        fun bytes32(value: Long): ByteArray {
            val low = bytes16((value and SHORT_MASK).toInt())
            val high = bytes16(((value shr BITS_PER_SHORT) and SHORT_MASK).toInt())
            return if (littleEndian) low + high else high + low
        }

        fun put16(b: ByteArray, at: Int, value: Int) = bytes16(value).copyInto(b, at)

        fun put32(b: ByteArray, at: Int, value: Long) = bytes32(value).copyInto(b, at)
    }

    private class Source(private val bytes: ByteArray, val order: Order) {
        fun firstIfdOffset(): Long = order.u32(bytes, IFD_OFFSET_AT)

        /** The directory at [offset], or null when it does not fit in the file. Unreadable entries are skipped. */
        fun readIfd(offset: Long, followNestedChildren: Boolean = false): ReadIfd? =
            readIfd(offset, followNestedChildren, HashSet())

        private fun readIfd(offset: Long, followNestedChildren: Boolean, seen: MutableSet<Long>): ReadIfd? {
            if (offset < HEADER_BYTES || offset + COUNT_BYTES > bytes.size) return null
            if (!seen.add(offset)) return null
            try {
                val entryCount = order.u16(bytes, offset.toInt())
                val first = offset + COUNT_BYTES
                if (first + entryCount.toLong() * ENTRY_BYTES > bytes.size) return null

                val entries = ArrayList<Entry>(entryCount)
                val pointers = HashMap<Int, Long>()
                val seenTags = HashSet<Int>()
                for (index in 0 until entryCount) {
                    val at = (first + index.toLong() * ENTRY_BYTES).toInt()
                    val tag = order.u16(bytes, at)
                    val type = order.u16(bytes, at + TYPE_AT)
                    val count = order.u32(bytes, at + COUNT_AT)
                    if (!seenTags.add(tag)) continue // a tag twice in one directory: the first one counts
                    if (tag in POINTER_TAGS) {
                        if (type == TYPE_LONG || type == TYPE_IFD) pointers[tag] = order.u32(bytes, at + VALUE_AT)
                        continue
                    }
                    val size = TYPE_SIZES.getOrNull(type) ?: continue
                    if (size == 0) continue
                    val length = count * size
                    if (length > MAX_VALUE_BYTES) continue

                    val pointerOffset = order.u32(bytes, at + VALUE_AT)
                    val child = if (followNestedChildren && mayBeChildDirectory(tag, type, count)) {
                        readIfd(pointerOffset, true, seen)?.let { Ifd(it.entries) }
                    } else {
                        null
                    }
                    val data = if (child != null) {
                        order.bytes32(pointerOffset)
                    } else if (length <= INLINE_BYTES) {
                        bytes.copyOfRange(at + VALUE_AT, at + VALUE_AT + length.toInt())
                    } else {
                        if (pointerOffset < HEADER_BYTES || pointerOffset + length > bytes.size) continue
                        bytes.copyOfRange(pointerOffset.toInt(), (pointerOffset + length).toInt())
                    }
                    entries.add(Entry(tag, type, count, data, child))
                }
                return ReadIfd(entries, pointers)
            } finally {
                seen.remove(offset)
            }
        }

        private fun mayBeChildDirectory(tag: Int, type: Int, count: Long): Boolean =
            count == 1L && (type == TYPE_LONG || type == TYPE_IFD) && tag !in CHILD_DIRECTORY_EXCEPTIONS

        companion object {
            fun open(bytes: ByteArray): Source? {
                if (bytes.size < HEADER_BYTES) return null
                val order = when {
                    bytes[0] == BYTE_LITTLE && bytes[1] == BYTE_LITTLE -> Order(littleEndian = true)
                    bytes[0] == BYTE_BIG && bytes[1] == BYTE_BIG -> Order(littleEndian = false)
                    else -> return null
                }
                return if (order.u16(bytes, MAGIC_AT) == TIFF_MAGIC) Source(bytes, order) else null
            }
        }
    }
    /** Lays the directories out one after another in a fresh TIFF structure: header, then each directory with its values. */
    private class Writer(private val order: Order) {
        fun write(main: Ifd): ByteArray {
            val out = ByteArray(HEADER_BYTES + totalSize(main))
            // Same byte order mark as the source, so every value copied verbatim stays valid.
            val mark = if (order.littleEndian) BYTE_LITTLE else BYTE_BIG
            out[0] = mark
            out[1] = mark
            order.put16(out, MAGIC_AT, TIFF_MAGIC)
            order.put32(out, IFD_OFFSET_AT, HEADER_BYTES.toLong())
            place(main, HEADER_BYTES, out)
            return out
        }

        /** Bytes taken by [ifd] (count, entries, next-IFD link, out-of-line values) and by every directory below it. */
        private fun totalSize(ifd: Ifd): Int = ownSize(ifd) + ifd.entries.sumOf { it.child?.let(::totalSize) ?: 0 }

        private fun ownSize(ifd: Ifd): Int {
            val table = COUNT_BYTES + ifd.entries.size * ENTRY_BYTES + NEXT_IFD_BYTES
            return table + ifd.entries.sumOf { if (it.data.size > INLINE_BYTES) padded(it.data.size) else 0 }
        }

        private fun padded(size: Int): Int = size + (size and 1)

        private fun place(ifd: Ifd, start: Int, out: ByteArray) {
            order.put16(out, start, ifd.entries.size)
            var valueAt = start + COUNT_BYTES + ifd.entries.size * ENTRY_BYTES + NEXT_IFD_BYTES
            var childAt = start + ownSize(ifd)
            val children = ArrayList<Pair<Ifd, Int>>()
            for ((index, entry) in ifd.entries.withIndex()) {
                val at = start + COUNT_BYTES + index * ENTRY_BYTES
                order.put16(out, at, entry.tag)
                order.put16(out, at + TYPE_AT, entry.type)
                order.put32(out, at + COUNT_AT, entry.count)
                val child = entry.child
                when {
                    child != null -> {
                        order.put32(out, at + VALUE_AT, childAt.toLong())
                        children.add(child to childAt)
                        childAt += totalSize(child)
                    }
                    entry.data.size <= INLINE_BYTES -> entry.data.copyInto(out, at + VALUE_AT)
                    else -> {
                        order.put32(out, at + VALUE_AT, valueAt.toLong())
                        entry.data.copyInto(out, valueAt)
                        valueAt += padded(entry.data.size)
                    }
                }
            }
            // The link to a next directory stays 0: nothing follows these.
            for ((child, at) in children) place(child, at, out)
        }
    }

    private const val TAG_ORIENTATION = 0x0112
    private const val TAG_EXIF_IFD = 0x8769
    private const val TAG_GPS_IFD = 0x8825
    private const val TAG_INTEROP_IFD = 0xA005
    private const val TAG_PIXEL_X = 0xA002
    private const val TAG_PIXEL_Y = 0xA003

    /** Tags in non-main directories that are numeric values even though they use the LONG / IFD wire format. */
    private val CHILD_DIRECTORY_EXCEPTIONS = setOf(TAG_PIXEL_X, TAG_PIXEL_Y)

    /** Tags whose value is the offset of another directory: rebuilt, never copied. */
    private val POINTER_TAGS = setOf(TAG_EXIF_IFD, TAG_GPS_IFD, TAG_INTEROP_IFD)

    /**
     * Tags of the first directory that describe the DNG's own picture data (see the class comment): sub-file types,
     * pixel layout, strip and tile offsets and sizes, SubIFDs, sample format, and the embedded JPEG thumbnail's span.
     */
    private val MAIN_IFD_DROPPED = setOf(
        0x00FE, 0x00FF, // NewSubfileType, SubfileType
        0x0100, 0x0101, 0x0102, 0x0103, 0x0106, // ImageWidth, ImageLength, BitsPerSample, Compression, Photometric
        0x0111, 0x0115, 0x0116, 0x0117, 0x011C, // StripOffsets, SamplesPerPixel, RowsPerStrip, StripByteCounts, PlanarConfig
        0x0142, 0x0143, 0x0144, 0x0145, // TileWidth, TileLength, TileOffsets, TileByteCounts
        0x014A, 0x0153, // SubIFDs, SampleFormat
        0x0201, 0x0202, // JPEGInterchangeFormat, JPEGInterchangeFormatLength
    )

    private const val ORIENTATION_NORMAL = 1

    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4
    private const val TYPE_IFD = 13

    /** Bytes per value, by TIFF type number (0 is not a type). BYTE, ASCII, SHORT, LONG, RATIONAL, SBYTE, UNDEFINED, SSHORT, SLONG, SRATIONAL, FLOAT, DOUBLE, IFD. */
    private val TYPE_SIZES = intArrayOf(0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8, 4)

    /** A value this large is not metadata worth carrying, and a count read from a damaged file must not size an allocation. */
    private const val MAX_VALUE_BYTES = 4L * 1024 * 1024

    private const val BYTE_LITTLE: Byte = 0x49 // 'I'
    private const val BYTE_BIG: Byte = 0x4D // 'M'
    private const val TIFF_MAGIC = 42

    private const val HEADER_BYTES = 8
    private const val MAGIC_AT = 2
    private const val IFD_OFFSET_AT = 4
    private const val COUNT_BYTES = 2
    private const val ENTRY_BYTES = 12
    private const val NEXT_IFD_BYTES = 4
    private const val TYPE_AT = 2
    private const val COUNT_AT = 4
    private const val VALUE_AT = 8

    /** A value of at most this many bytes sits in the entry itself instead of elsewhere in the file. */
    private const val INLINE_BYTES = 4

    private const val BYTE_MASK = 0xFF
    private const val SHORT_MASK = 0xFFFFL
    private const val BITS_PER_BYTE = 8
    private const val BITS_PER_SHORT = 16
}
