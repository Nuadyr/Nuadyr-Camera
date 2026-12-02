package com.camerakit.api.camera2.ext

import java.util.zip.CRC32

/**
 * Puts an EXIF block (see [DngExif]) into a finished PNG as an `eXIf` chunk, the PNG 1.5 way of carrying EXIF: the
 * chunk's data is the TIFF structure of the EXIF block, with no "Exif\0\0" prefix. The chunk goes straight before the
 * first image data chunk, so a reader that stops at the pixels (or reads a stream from the front) still finds it.
 *
 * The pixels are not touched; the chunks are copied byte for byte. A second `eXIf` chunk is never written: if the
 * PNG already holds one, it is replaced.
 *
 * Pure arithmetic on bytes, so it runs on the JVM in unit tests.
 */
object PngExif {

    /**
     * A copy of the first [length] bytes of [png] with [exif] added as an `eXIf` chunk, or null when those bytes are not
     * a well-formed PNG with image data (nothing is returned half done). [length] lets a caller hand over a buffer that
     * is longer than the PNG in it, so the PNG does not have to be copied out first.
     */
    fun embed(png: ByteArray, length: Int, exif: ByteArray): ByteArray? {
        if (length < SIGNATURE.size || length > png.size) return null
        for (index in SIGNATURE.indices) if (png[index] != SIGNATURE[index]) return null

        // Every chunk is walked, so the whole file is known to be well formed and an old eXIf chunk is found wherever it is.
        var insertAt = -1
        val oldExif = ArrayList<IntArray>() // [from, to) spans to leave out
        var at = SIGNATURE.size
        while (at < length) {
            if (at + CHUNK_OVERHEAD_BYTES > length) return null
            val chunkEnd = at + CHUNK_OVERHEAD_BYTES.toLong() + u32(png, at)
            if (chunkEnd > length) return null
            val chunkType = type(png, at + LENGTH_BYTES)
            if (chunkType == TYPE_IDAT && insertAt < 0) insertAt = at
            if (chunkType == TYPE_EXIF) oldExif.add(intArrayOf(at, chunkEnd.toInt()))
            at = chunkEnd.toInt()
        }
        if (insertAt < 0) return null

        val removed = oldExif.sumOf { it[1] - it[0] }
        val out = ByteArray(length - removed + CHUNK_OVERHEAD_BYTES + exif.size)
        var from = 0
        var to = 0
        var written = false
        // Walks the old chunks in order: copies what lies between them, and puts the new chunk in at the insert point.
        val cuts = oldExif.map { it[0] to it[1] }
        for (cut in cuts + (length to length)) {
            // [from, cut.first) is kept, except that the new chunk goes in at insertAt when that lies in it.
            if (!written && insertAt in from..cut.first) {
                png.copyInto(out, to, from, insertAt)
                to += insertAt - from
                to = writeChunk(out, to, exif)
                png.copyInto(out, to, insertAt, cut.first)
                to += cut.first - insertAt
                written = true
            } else {
                png.copyInto(out, to, from, cut.first)
                to += cut.first - from
            }
            from = cut.second
        }
        return if (written && to == out.size) out else null
    }

    private fun writeChunk(out: ByteArray, at: Int, data: ByteArray): Int {
        put32(out, at, data.size.toLong())
        TYPE_EXIF_BYTES.copyInto(out, at + LENGTH_BYTES)
        data.copyInto(out, at + LENGTH_BYTES + TYPE_BYTES)
        val crc = CRC32()
        crc.update(out, at + LENGTH_BYTES, TYPE_BYTES + data.size)
        val crcAt = at + LENGTH_BYTES + TYPE_BYTES + data.size
        put32(out, crcAt, crc.value)
        return crcAt + CRC_BYTES
    }

    private fun u32(b: ByteArray, at: Int): Long {
        var value = 0L
        for (index in 0 until LENGTH_BYTES) value = (value shl BITS_PER_BYTE) or (b[at + index].toLong() and BYTE_MASK)
        return value
    }

    private fun put32(b: ByteArray, at: Int, value: Long) {
        for (index in 0 until LENGTH_BYTES) b[at + index] = (value shr (BITS_PER_BYTE * (LENGTH_BYTES - 1 - index))).toByte()
    }

    /** The four letters of a chunk type as one number, so chunk types compare without making strings. */
    private fun type(b: ByteArray, at: Int): Int {
        var value = 0
        for (index in 0 until TYPE_BYTES) value = (value shl BITS_PER_BYTE) or (b[at + index].toInt() and BYTE_MASK.toInt())
        return value
    }

    private fun typeOf(name: String): Int = type(name.toByteArray(Charsets.US_ASCII), 0)

    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private const val NAME_EXIF = "eXIf"
    private val TYPE_EXIF_BYTES = NAME_EXIF.toByteArray(Charsets.US_ASCII)
    private val TYPE_EXIF = typeOf(NAME_EXIF)
    private val TYPE_IDAT = typeOf("IDAT")

    private const val LENGTH_BYTES = 4
    private const val TYPE_BYTES = 4
    private const val CRC_BYTES = 4

    /** A chunk is its length, its type, its data and a CRC of type and data. */
    private const val CHUNK_OVERHEAD_BYTES = LENGTH_BYTES + TYPE_BYTES + CRC_BYTES

    private const val BITS_PER_BYTE = 8
    private const val BYTE_MASK = 0xFFL
}
