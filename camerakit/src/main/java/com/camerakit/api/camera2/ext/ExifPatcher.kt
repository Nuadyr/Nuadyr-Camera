package com.camerakit.api.camera2.ext

/**
 * Corrects a few EXIF values inside a JPEG that is already in memory, without decoding or re-encoding it and without a
 * file. Each tag is rewritten where it already sits, so the JPEG keeps its size and every other byte stays as it was.
 *
 * A tag the camera did not write cannot be added this way: it is left out and reported as not patched.
 * Anything unexpected in the file (no EXIF, a cut-off header, an unknown byte order) leaves the JPEG untouched.
 */
object ExifPatcher {

    /** What [patch] changed. */
    class Report(
        val patched: Set<String>,
        /** Tags the camera did not write at all: the correction could not be made. */
        val missing: Set<String> = emptySet(),
        /** Tags left as they were: an ISO the camera wrote that is already larger. */
        val kept: Set<String> = emptySet(),
        /** Tags that exist in a shape this patcher does not rewrite (not a single SHORT/LONG or RATIONAL). */
        val skipped: Set<String> = emptySet(),
    )

    const val ISO = "ISOSpeedRatings"
    const val FOCAL_LENGTH = "FocalLength"
    const val FOCAL_LENGTH_35MM = "FocalLengthIn35mmFilm"

    private const val TAG_EXIF_IFD = 0x8769
    private const val TAG_ISO = 0x8827
    private const val TAG_FOCAL_LENGTH = 0x920A
    private const val TAG_FOCAL_LENGTH_35MM = 0xA405

    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4
    private const val TYPE_RATIONAL = 5

    private const val ENTRY_SIZE = 12
    private const val FOCAL_DENOMINATOR = 1000

    /**
     * Rewrites the tags of [jpeg] for which [iso], [focalLengthMm] or [equivalent] is not null. The ISO is only raised:
     * an ISO the camera wrote that is already larger is kept.
     */
    fun patch(jpeg: ByteArray, iso: Int?, focalLengthMm: Float?, equivalent: Int?): Report {
        val patched = LinkedHashSet<String>()
        val missing = LinkedHashSet<String>()
        val kept = LinkedHashSet<String>()
        val skipped = LinkedHashSet<String>()
        try {
            val tiff = findTiffStart(jpeg) ?: return Report(patched)
            val order = Order.of(jpeg, tiff) ?: return Report(patched)
            val ifd0 = tiff + order.u32(jpeg, tiff + 4)
            val exifPointer = findEntry(jpeg, order, tiff, ifd0, TAG_EXIF_IFD) ?: return Report(patched)
            val exifIfd = tiff + order.u32(jpeg, exifPointer + 8)

            if (iso != null) {
                val entry = findEntry(jpeg, order, tiff, exifIfd, TAG_ISO)
                // The larger of the camera's own EXIF value and the capture result wins: each source can leave part of
                // the gain out (digital gain after the sensor readout), and a part left out only ever makes it lower.
                if (entry == null) missing.add(ISO)
                val existing = if (entry != null) readWhole(jpeg, order, entry) else null
                if (entry != null) {
                    if (existing != null && iso <= existing) {
                        kept.add(ISO)
                    } else if (writeWhole(jpeg, order, entry, iso)) {
                        patched.add(ISO)
                    } else {
                        skipped.add(ISO)
                    }
                }
            }
            if (equivalent != null) {
                val entry = findEntry(jpeg, order, tiff, exifIfd, TAG_FOCAL_LENGTH_35MM)
                if (entry == null) missing.add(FOCAL_LENGTH_35MM)
                if (entry != null) {
                    if (writeWhole(jpeg, order, entry, equivalent)) patched.add(FOCAL_LENGTH_35MM) else skipped.add(FOCAL_LENGTH_35MM)
                }
            }
            if (focalLengthMm != null && focalLengthMm > 0f) {
                val entry = findEntry(jpeg, order, tiff, exifIfd, TAG_FOCAL_LENGTH)
                if (entry == null) missing.add(FOCAL_LENGTH)
                if (entry != null) {
                    if (writeRational(jpeg, order, tiff, entry, focalLengthMm)) patched.add(FOCAL_LENGTH) else skipped.add(FOCAL_LENGTH)
                }
            }
        } catch (_: IndexOutOfBoundsException) {
            // A damaged header: whatever was already written stays, nothing more is touched.
        }
        return Report(patched, missing, kept, skipped)
    }

    /** The offset of the TIFF header inside the APP1 "Exif" segment, or null when the JPEG has none. */
    private fun findTiffStart(jpeg: ByteArray): Int? {
        if (jpeg.size < 4 || jpeg[0] != 0xFF.toByte() || jpeg[1] != 0xD8.toByte()) return null
        var pos = 2
        while (pos + 4 <= jpeg.size) {
            if (jpeg[pos] != 0xFF.toByte()) return null
            val marker = jpeg[pos + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) return null
            val length = ((jpeg[pos + 2].toInt() and 0xFF) shl 8) or (jpeg[pos + 3].toInt() and 0xFF)
            if (length < 2) return null
            if (marker == 0xE1 && length >= 8 && hasExifId(jpeg, pos + 4)) return pos + 10
            pos += 2 + length
        }
        return null
    }

    private fun hasExifId(jpeg: ByteArray, at: Int): Boolean {
        val id = byteArrayOf('E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0)
        if (at + id.size > jpeg.size) return false
        return id.indices.all { jpeg[at + it] == id[it] }
    }

    /** The offset of the 12 byte entry with [tag] in the IFD at [ifd], or null. */
    private fun findEntry(jpeg: ByteArray, order: Order, tiff: Int, ifd: Int, tag: Int): Int? {
        if (ifd < tiff || ifd + 2 > jpeg.size) return null
        val count = order.u16(jpeg, ifd)
        for (index in 0 until count) {
            val entry = ifd + 2 + index * ENTRY_SIZE
            if (entry + ENTRY_SIZE > jpeg.size) return null
            if (order.u16(jpeg, entry) == tag) return entry
        }
        return null
    }

    /** The value of a one-value SHORT or LONG entry, null for any other shape. */
    private fun readWhole(jpeg: ByteArray, order: Order, entry: Int): Int? {
        if (order.u32(jpeg, entry + 4) != 1) return null
        return when (order.u16(jpeg, entry + 2)) {
            TYPE_SHORT -> order.u16(jpeg, entry + 8)
            TYPE_LONG -> order.u32(jpeg, entry + 8)
            else -> null
        }
    }

    /** Writes [value] into a one-value SHORT or LONG entry, in place. False for any other shape. */
    private fun writeWhole(jpeg: ByteArray, order: Order, entry: Int, value: Int): Boolean {
        if (order.u32(jpeg, entry + 4) != 1) return false
        return when (order.u16(jpeg, entry + 2)) {
            TYPE_SHORT -> if (value in 0..0xFFFF) {
                order.put16(jpeg, entry + 8, value)
                true
            } else {
                false
            }
            TYPE_LONG -> {
                order.put32(jpeg, entry + 8, value)
                true
            }
            else -> false
        }
    }

    /** Writes [value] into a one-value RATIONAL entry, as thousandths, in place. False for any other shape. */
    private fun writeRational(jpeg: ByteArray, order: Order, tiff: Int, entry: Int, value: Float): Boolean {
        if (order.u16(jpeg, entry + 2) != TYPE_RATIONAL || order.u32(jpeg, entry + 4) != 1) return false
        val at = tiff + order.u32(jpeg, entry + 8)
        if (at < tiff || at + 8 > jpeg.size) return false
        order.put32(jpeg, at, Math.round(value * FOCAL_DENOMINATOR))
        order.put32(jpeg, at + 4, FOCAL_DENOMINATOR)
        return true
    }

    /** The byte order of the TIFF block. */
    private class Order(private val bigEndian: Boolean) {

        fun u16(b: ByteArray, at: Int): Int {
            val x = b[at].toInt() and 0xFF
            val y = b[at + 1].toInt() and 0xFF
            return if (bigEndian) (x shl 8) or y else (y shl 8) or x
        }

        fun u32(b: ByteArray, at: Int): Int {
            val hi = u16(b, if (bigEndian) at else at + 2)
            val lo = u16(b, if (bigEndian) at + 2 else at)
            return (hi shl 16) or lo
        }

        fun put16(b: ByteArray, at: Int, value: Int) {
            val high = ((value shr 8) and 0xFF).toByte()
            val low = (value and 0xFF).toByte()
            if (bigEndian) {
                b[at] = high
                b[at + 1] = low
            } else {
                b[at] = low
                b[at + 1] = high
            }
        }

        fun put32(b: ByteArray, at: Int, value: Int) {
            val high = (value ushr 16) and 0xFFFF
            val low = value and 0xFFFF
            if (bigEndian) {
                put16(b, at, high)
                put16(b, at + 2, low)
            } else {
                put16(b, at, low)
                put16(b, at + 2, high)
            }
        }

        companion object {
            fun of(b: ByteArray, tiff: Int): Order? {
                if (tiff + 8 > b.size) return null
                val mark = b[tiff].toInt().toChar()
                if (b[tiff + 1] != b[tiff]) return null
                val order = when (mark) {
                    'I' -> Order(false)
                    'M' -> Order(true)
                    else -> return null
                }
                return if (order.u16(b, tiff + 2) == 42) order else null
            }
        }
    }
}
