package com.camerakit.api.camera2.ext

import android.media.ExifInterface

/**
 * Reads and rewrites the orientation tag (0x0112) in the first IFD of a DNG held in memory. A DNG is a TIFF file, and
 * `DngCreator` always writes that tag, so it is a two-byte value that can be changed in place.
 *
 * Why it exists: whether the platform's DNG decoder turns the picture by that tag is not something the app can rely on
 * (a decoder that ignores it gives a PNG lying on its side). So the PNG pipeline reads the tag here, sets it to
 * "normal" so the decoder has nothing to apply, turns the pixels itself, and puts the tag back for a DNG that has to
 * be saved as it is. The result is the same on every device and every lens.
 *
 * Pure arithmetic on bytes, so it runs on the JVM in unit tests.
 */
object DngOrientation {

    /** The EXIF orientation of a picture that is already upright. */
    const val NORMAL = ExifInterface.ORIENTATION_NORMAL

    /** Where the two bytes of the tag's value sit in a file, and how a number is laid out in that file. */
    private class Slot(val offset: Int, val littleEndian: Boolean)

    /** The EXIF orientation stored in [dng], or null when the file is not a TIFF or has no readable tag. */
    fun read(dng: ByteArray): Int? {
        val slot = find(dng) ?: return null
        return u16(dng, slot.offset, slot.littleEndian)
    }

    /**
     * Stores [orientation] (an EXIF orientation, 1 to 8) in [dng], in place. Returns false, with the file untouched,
     * when it has no such tag to change.
     */
    fun write(dng: ByteArray, orientation: Int): Boolean {
        if (orientation !in ORIENTATION_MIN..ORIENTATION_MAX) return false
        val slot = find(dng) ?: return false
        if (slot.littleEndian) {
            dng[slot.offset] = orientation.toByte()
            dng[slot.offset + 1] = 0
        } else {
            dng[slot.offset] = 0
            dng[slot.offset + 1] = orientation.toByte()
        }
        return true
    }

    /** The clockwise turn, in degrees, that makes a picture with this EXIF [orientation] upright. Mirrored ones count as 0. */
    fun degrees(orientation: Int): Int = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> QUARTER_TURN
        ExifInterface.ORIENTATION_ROTATE_180 -> HALF_TURN
        ExifInterface.ORIENTATION_ROTATE_270 -> THREE_QUARTER_TURN
        else -> 0
    }

    private fun find(dng: ByteArray): Slot? {
        if (dng.size < HEADER_BYTES) return null
        val littleEndian = when {
            dng[0] == BYTE_LITTLE && dng[1] == BYTE_LITTLE -> true
            dng[0] == BYTE_BIG && dng[1] == BYTE_BIG -> false
            else -> return null
        }
        if (u16(dng, MAGIC_AT, littleEndian) != TIFF_MAGIC) return null

        val ifd = u32(dng, IFD_OFFSET_AT, littleEndian)
        if (ifd < HEADER_BYTES || ifd + COUNT_BYTES > dng.size) return null
        val entries = u16(dng, ifd.toInt(), littleEndian)
        val first = ifd + COUNT_BYTES
        if (first + entries.toLong() * ENTRY_BYTES > dng.size) return null

        for (index in 0 until entries) {
            val entry = (first + index.toLong() * ENTRY_BYTES).toInt()
            if (u16(dng, entry, littleEndian) != TAG_ORIENTATION) continue
            val type = u16(dng, entry + TYPE_AT, littleEndian)
            val count = u32(dng, entry + COUNT_AT, littleEndian)
            // A SHORT that fits the entry sits at the start of its value field, whatever the byte order.
            return if (type == TYPE_SHORT && count == 1L) Slot(entry + VALUE_AT, littleEndian) else null
        }
        return null
    }

    private fun u16(bytes: ByteArray, at: Int, littleEndian: Boolean): Int {
        val first = bytes[at].toInt() and BYTE_MASK
        val second = bytes[at + 1].toInt() and BYTE_MASK
        return if (littleEndian) first or (second shl BITS_PER_BYTE) else (first shl BITS_PER_BYTE) or second
    }

    private fun u32(bytes: ByteArray, at: Int, littleEndian: Boolean): Long {
        val low = u16(bytes, at + if (littleEndian) 0 else 2, littleEndian).toLong()
        val high = u16(bytes, at + if (littleEndian) 2 else 0, littleEndian).toLong()
        return (high shl BITS_PER_SHORT) or low
    }

    private const val TAG_ORIENTATION = 0x0112
    private const val TYPE_SHORT = 3
    private const val TIFF_MAGIC = 42
    private const val BYTE_LITTLE: Byte = 0x49 // 'I'
    private const val BYTE_BIG: Byte = 0x4D // 'M'

    private const val HEADER_BYTES = 8
    private const val MAGIC_AT = 2
    private const val IFD_OFFSET_AT = 4
    private const val COUNT_BYTES = 2
    private const val ENTRY_BYTES = 12
    private const val TYPE_AT = 2
    private const val COUNT_AT = 4
    private const val VALUE_AT = 8

    private const val BYTE_MASK = 0xFF
    private const val BITS_PER_BYTE = 8
    private const val BITS_PER_SHORT = 16

    private const val ORIENTATION_MIN = 1
    private const val ORIENTATION_MAX = 8
    private const val QUARTER_TURN = 90
    private const val HALF_TURN = 180
    private const val THREE_QUARTER_TURN = 270
}
