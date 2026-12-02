package com.camerakit.api.camera2.ext

import java.util.zip.Adler32
import java.util.zip.CRC32

/**
 * How a PNG says what its colour values mean. [srgb] writes the sRGB chunk (and the gamma and chromaticities the PNG
 * specification pairs with it). Otherwise [chromaticities] (white point x, y, then red, green and blue x, y: eight
 * numbers) and [gamma] (the PNG file gamma: 1 / the decoding exponent, 0.45455 for an sRGB-like curve) are written as
 * the cHRM and gAMA chunks; either may be null to leave its chunk out.
 */
class PngColor(val srgb: Boolean, val chromaticities: FloatArray?, val gamma: Float?) {
    companion object {
        val SRGB = PngColor(srgb = true, chromaticities = null, gamma = null)
    }
}

/**
 * Writes a PNG straight from 8-bit RGBA pixels, with no compression and without any platform image class: the pixel
 * rows go into the file as they are, inside "stored" deflate blocks (a zlib stream is required by the format, but a
 * stored block carries its bytes unchanged). So the file holds exactly the pixels it was given, costs no compression
 * time, and is about the size of the raw pixels.
 *
 * Chunk order: IHDR, the colour chunks ([PngColor]), `eXIf` (when an EXIF block is given, see [DngExif]), one IDAT, IEND.
 * The `eXIf` chunk is the PNG 1.5 way of carrying EXIF: the data is the TIFF structure of the EXIF block, with no
 * "Exif\0\0" prefix.
 *
 * Pure arithmetic on bytes, so it runs on the JVM in unit tests.
 */
object PngWriter {

    /**
     * The PNG of [pixels] (4 bytes per pixel in the order red, green, blue, alpha, row after row, no padding) that is
     * [width] x [height], or null when the arguments do not describe a PNG that fits in one array. With [hasAlpha] false
     * the alpha bytes are left out of the file (colour type 2, RGB), so an opaque photo is a quarter smaller; true keeps
     * them (colour type 6, RGBA). [color] and [exif] are written when not null. [pixels] is not changed.
     */
    fun write(pixels: ByteArray, width: Int, height: Int, hasAlpha: Boolean, color: PngColor?, exif: ByteArray?): ByteArray? {
        if (width <= 0 || height <= 0) return null
        if (pixels.size.toLong() != width.toLong() * height * RGBA_BYTES) return null

        val bytesPerPixel = if (hasAlpha) RGBA_BYTES else RGB_BYTES
        // Every row is a filter byte (0: none) and then the pixels; the zlib stream holds those rows back to back.
        val rowBytes = FILTER_BYTES.toLong() + width.toLong() * bytesPerPixel
        val rawBytes = rowBytes * height
        val blocks = (rawBytes + MAX_STORED_BLOCK - 1) / MAX_STORED_BLOCK
        val zlibBytes = ZLIB_HEADER_BYTES + rawBytes + blocks * STORED_BLOCK_OVERHEAD + ADLER_BYTES

        val colourChunks = colourChunks(color)
        val exifBytes = if (exif == null) 0L else CHUNK_OVERHEAD + exif.size
        val total = SIGNATURE.size + (CHUNK_OVERHEAD + IHDR_BYTES) + colourChunks.size + exifBytes +
            (CHUNK_OVERHEAD + zlibBytes) + CHUNK_OVERHEAD
        if (total > MAX_ARRAY_BYTES) return null

        val out = ByteArray(total.toInt())
        var at = 0
        SIGNATURE.copyInto(out, at)
        at += SIGNATURE.size

        val ihdr = ByteArray(IHDR_BYTES)
        put32(ihdr, 0, width.toLong())
        put32(ihdr, 4, height.toLong())
        ihdr[8] = BIT_DEPTH
        ihdr[9] = if (hasAlpha) COLOR_TYPE_RGBA else COLOR_TYPE_RGB
        // Compression method, filter method and interlace method stay 0.
        at = putChunk(out, at, TYPE_IHDR, ihdr)

        colourChunks.copyInto(out, at)
        at += colourChunks.size
        if (exif != null) at = putChunk(out, at, TYPE_EXIF, exif)

        at = putIdat(out, at, pixels, width, height, bytesPerPixel, rawBytes.toInt(), zlibBytes.toInt())
        at = putChunk(out, at, TYPE_IEND, ByteArray(0))
        return if (at == out.size) out else null
    }

    /** The IDAT chunk at [start]: its length, type, the zlib stream of stored blocks, and the CRC. Returns where the next chunk starts. */
    private fun putIdat(out: ByteArray, start: Int, pixels: ByteArray, width: Int, height: Int, bytesPerPixel: Int, rawBytes: Int, zlibBytes: Int): Int {
        put32(out, start, zlibBytes.toLong())
        TYPE_IDAT.copyInto(out, start + LENGTH_BYTES)
        var at = start + LENGTH_BYTES + TYPE_BYTES
        val dataStart = at

        out[at++] = ZLIB_CMF
        out[at++] = ZLIB_FLG

        val adler = Adler32()
        var blockLeft = 0 // bytes still to go in the stored block being filled
        var rawLeft = rawBytes
        val row = ByteArray(FILTER_BYTES + width * bytesPerPixel)
        for (y in 0 until height) {
            // One row as it is in the stream: filter byte 0, then the pixels (alpha dropped for RGB).
            val from = y * width * RGBA_BYTES
            if (bytesPerPixel == RGBA_BYTES) {
                pixels.copyInto(row, FILTER_BYTES, from, from + width * RGBA_BYTES)
            } else {
                var source = from
                var target = FILTER_BYTES
                for (x in 0 until width) {
                    row[target] = pixels[source]
                    row[target + 1] = pixels[source + 1]
                    row[target + 2] = pixels[source + 2]
                    source += RGBA_BYTES
                    target += RGB_BYTES
                }
            }
            adler.update(row, 0, row.size)

            var rowAt = 0
            while (rowAt < row.size) {
                if (blockLeft == 0) {
                    // A stored block: final-block bit, type 00, then its length and the complement of it.
                    val length = minOf(MAX_STORED_BLOCK.toInt(), rawLeft)
                    out[at++] = if (length == rawLeft) STORED_FINAL else STORED_MORE
                    out[at++] = length.toByte()
                    out[at++] = (length shr BITS_PER_BYTE).toByte()
                    out[at++] = length.inv().toByte()
                    out[at++] = (length.inv() shr BITS_PER_BYTE).toByte()
                    blockLeft = length
                }
                val take = minOf(blockLeft, row.size - rowAt)
                row.copyInto(out, at, rowAt, rowAt + take)
                at += take
                rowAt += take
                blockLeft -= take
                rawLeft -= take
            }
        }
        put32(out, at, adler.value)
        at += ADLER_BYTES
        check(at - dataStart == zlibBytes) { "zlib stream is ${at - dataStart} bytes, expected $zlibBytes" }

        val crc = CRC32()
        crc.update(out, start + LENGTH_BYTES, TYPE_BYTES + zlibBytes)
        put32(out, at, crc.value)
        return at + CRC_BYTES
    }

    private fun colourChunks(color: PngColor?): ByteArray {
        if (color == null) return ByteArray(0)
        val chunks = ArrayList<ByteArray>()
        val chromaticities: FloatArray?
        val gamma: Float?
        if (color.srgb) {
            chunks.add(chunk(TYPE_SRGB, byteArrayOf(SRGB_PERCEPTUAL)))
            chromaticities = SRGB_CHROMATICITIES
            gamma = SRGB_GAMMA
        } else {
            chromaticities = color.chromaticities
            gamma = color.gamma
        }
        if (gamma != null && gamma > 0f) chunks.add(chunk(TYPE_GAMA, scaled(floatArrayOf(gamma))))
        if (chromaticities != null && chromaticities.size == CHROMATICITY_VALUES) chunks.add(chunk(TYPE_CHRM, scaled(chromaticities)))
        val all = ByteArray(chunks.sumOf { it.size })
        var at = 0
        for (piece in chunks) {
            piece.copyInto(all, at)
            at += piece.size
        }
        return all
    }

    /** Each value as a 4-byte integer of hundred-thousandths, which is how PNG stores gamma and chromaticities. */
    private fun scaled(values: FloatArray): ByteArray {
        val data = ByteArray(values.size * LENGTH_BYTES)
        for ((index, value) in values.withIndex()) {
            put32(data, index * LENGTH_BYTES, Math.round(value.toDouble() * PNG_SCALE))
        }
        return data
    }

    private fun chunk(type: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArray(CHUNK_OVERHEAD.toInt() + data.size)
        putChunk(out, 0, type, data)
        return out
    }

    private fun putChunk(out: ByteArray, at: Int, type: ByteArray, data: ByteArray): Int {
        put32(out, at, data.size.toLong())
        type.copyInto(out, at + LENGTH_BYTES)
        data.copyInto(out, at + LENGTH_BYTES + TYPE_BYTES)
        val crc = CRC32()
        crc.update(out, at + LENGTH_BYTES, TYPE_BYTES + data.size)
        val crcAt = at + LENGTH_BYTES + TYPE_BYTES + data.size
        put32(out, crcAt, crc.value)
        return crcAt + CRC_BYTES
    }

    private fun put32(b: ByteArray, at: Int, value: Long) {
        for (index in 0 until LENGTH_BYTES) {
            b[at + index] = (value shr (BITS_PER_BYTE * (LENGTH_BYTES - 1 - index))).toByte()
        }
    }

    private fun ascii(name: String) = name.toByteArray(Charsets.US_ASCII)

    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val TYPE_IHDR = ascii("IHDR")
    private val TYPE_IDAT = ascii("IDAT")
    private val TYPE_IEND = ascii("IEND")
    private val TYPE_EXIF = ascii("eXIf")
    private val TYPE_SRGB = ascii("sRGB")
    private val TYPE_GAMA = ascii("gAMA")
    private val TYPE_CHRM = ascii("cHRM")

    /** The values the PNG specification gives for an sRGB picture: gamma 1 / 2.2 and the Rec. 709 primaries with D65. */
    private const val SRGB_GAMMA = 0.45455f
    private val SRGB_CHROMATICITIES = floatArrayOf(0.3127f, 0.3290f, 0.64f, 0.33f, 0.30f, 0.60f, 0.15f, 0.06f)
    private const val SRGB_PERCEPTUAL: Byte = 0
    private const val CHROMATICITY_VALUES = 8
    private const val PNG_SCALE = 100_000.0

    private const val BIT_DEPTH: Byte = 8
    private const val COLOR_TYPE_RGB: Byte = 2
    private const val COLOR_TYPE_RGBA: Byte = 6

    private const val RGBA_BYTES = 4
    private const val RGB_BYTES = 3
    private const val FILTER_BYTES = 1
    private const val IHDR_BYTES = 13

    private const val LENGTH_BYTES = 4
    private const val TYPE_BYTES = 4
    private const val CRC_BYTES = 4
    private const val ADLER_BYTES = 4
    private const val CHUNK_OVERHEAD = (LENGTH_BYTES + TYPE_BYTES + CRC_BYTES).toLong()

    /** zlib header for deflate with a 32 KiB window and no preset dictionary (0x78 0x01: a multiple of 31, as it must be). */
    private const val ZLIB_CMF: Byte = 0x78
    private const val ZLIB_FLG: Byte = 0x01
    private const val ZLIB_HEADER_BYTES = 2L

    /** A stored deflate block holds at most 65535 bytes and adds 5: its header byte, length and length's complement. */
    private const val MAX_STORED_BLOCK = 65_535L
    private const val STORED_BLOCK_OVERHEAD = 5L
    private const val STORED_MORE: Byte = 0
    private const val STORED_FINAL: Byte = 1

    private const val MAX_ARRAY_BYTES = Int.MAX_VALUE - 16L
    private const val BITS_PER_BYTE = 8
}
