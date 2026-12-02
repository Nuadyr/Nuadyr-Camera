package com.camerakit.api.camera2.ext

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * A minimal PNG reader and writer for the PNG tests.
 *
 * Android unit tests are compiled against android.jar, which has neither java.awt nor javax.imageio, so the tests
 * cannot use ImageIO. This stands in for it with java.util.zip only: it reads 8-bit RGB and RGBA pictures (not
 * interlaced, every filter type) and writes 8-bit RGBA ones. Anything else is rejected, so a PNG the tests did not
 * expect fails loudly instead of decoding to nonsense.
 */
internal object TestPng {

    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    /** A decoded picture; [getRGB] gives 0xAARRGGBB, as `BufferedImage.getRGB` does. */
    class Image(val width: Int, val height: Int, private val argb: IntArray) {
        fun getRGB(x: Int, y: Int): Int = argb[y * width + x]
    }

    /** Decodes [png], or throws [IllegalArgumentException] when it is not a PNG this helper understands. */
    fun read(png: ByteArray): Image {
        require(png.size >= SIGNATURE.size && png.copyOf(SIGNATURE.size).contentEquals(SIGNATURE)) { "not a PNG" }
        var width = 0
        var height = 0
        var channels = 0
        val idat = ByteArrayOutputStream()
        var at = SIGNATURE.size
        var sawEnd = false
        while (!sawEnd) {
            require(at + 12 <= png.size) { "PNG cut short" }
            val length = u32(png, at)
            require(length >= 0 && at + 12L + length <= png.size) { "PNG chunk runs past the end" }
            val type = String(png, at + 4, 4, Charsets.US_ASCII)
            val data = at + 8
            when (type) {
                "IHDR" -> {
                    width = u32(png, data)
                    height = u32(png, data + 4)
                    val bitDepth = png[data + 8].toInt()
                    val colorType = png[data + 9].toInt()
                    val interlace = png[data + 12].toInt()
                    require(bitDepth == 8) { "bit depth $bitDepth is not supported" }
                    require(interlace == 0) { "interlaced PNGs are not supported" }
                    channels = when (colorType) {
                        2 -> 3
                        6 -> 4
                        else -> throw IllegalArgumentException("colour type $colorType is not supported")
                    }
                }
                "IDAT" -> idat.write(png, data, length)
                "IEND" -> sawEnd = true
            }
            at += 12 + length
        }
        require(width > 0 && height > 0 && channels > 0) { "no IHDR" }

        val stride = width * channels
        val raw = ByteArray(height * (1 + stride))
        val inflater = Inflater()
        try {
            inflater.setInput(idat.toByteArray())
            var filled = 0
            while (filled < raw.size) {
                val n = inflater.inflate(raw, filled, raw.size - filled)
                if (n == 0 && (inflater.finished() || inflater.needsInput())) break
                filled += n
            }
            require(filled == raw.size) { "image data is shorter than the picture" }
        } finally {
            inflater.end()
        }

        // Undo the row filters in place: a row is rebuilt from the already rebuilt row above it.
        for (y in 0 until height) {
            val row = y * (1 + stride)
            val filter = raw[row].toInt()
            for (i in 0 until stride) {
                val p = row + 1 + i
                val left = if (i >= channels) raw[p - channels].toInt() and 0xFF else 0
                val up = if (y > 0) raw[p - (1 + stride)].toInt() and 0xFF else 0
                val upLeft = if (y > 0 && i >= channels) raw[p - (1 + stride) - channels].toInt() and 0xFF else 0
                val add = when (filter) {
                    0 -> 0
                    1 -> left
                    2 -> up
                    3 -> (left + up) / 2
                    4 -> paeth(left, up, upLeft)
                    else -> throw IllegalArgumentException("filter type $filter does not exist")
                }
                raw[p] = ((raw[p].toInt() and 0xFF) + add).toByte()
            }
        }

        val argb = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val p = y * (1 + stride) + 1 + x * channels
                val alpha = if (channels == 4) raw[p + 3].toInt() and 0xFF else 0xFF
                argb[y * width + x] = (alpha shl 24) or ((raw[p].toInt() and 0xFF) shl 16) or
                    ((raw[p + 1].toInt() and 0xFF) shl 8) or (raw[p + 2].toInt() and 0xFF)
            }
        }
        return Image(width, height, argb)
    }

    /**
     * An 8-bit RGBA PNG of [argb] (0xAARRGGBB per pixel, row after row): compressed, with the "Sub" filter on every
     * row, so it looks like a PNG from an ordinary encoder and not like the stored one that PngWriter makes.
     */
    fun write(width: Int, height: Int, argb: IntArray): ByteArray {
        require(argb.size == width * height) { "pixels do not match ${width}x$height" }
        val stride = width * 4
        val filtered = ByteArray(height * (1 + stride))
        for (y in 0 until height) {
            val row = y * (1 + stride)
            filtered[row] = 1
            for (x in 0 until width) {
                val value = argb[y * width + x]
                val channel = intArrayOf((value shr 16) and 0xFF, (value shr 8) and 0xFF, value and 0xFF, (value shr 24) and 0xFF)
                for (c in 0 until 4) {
                    val left = if (x > 0) {
                        val l = argb[y * width + x - 1]
                        intArrayOf((l shr 16) and 0xFF, (l shr 8) and 0xFF, l and 0xFF, (l shr 24) and 0xFF)[c]
                    } else {
                        0
                    }
                    filtered[row + 1 + x * 4 + c] = (channel[c] - left).toByte()
                }
            }
        }

        val compressed = ByteArrayOutputStream()
        val deflater = Deflater()
        try {
            deflater.setInput(filtered)
            deflater.finish()
            val buffer = ByteArray(8192)
            while (!deflater.finished()) compressed.write(buffer, 0, deflater.deflate(buffer))
        } finally {
            deflater.end()
        }

        val header = ByteArrayOutputStream().apply {
            write(be32(width)); write(be32(height))
            write(byteArrayOf(8, 6, 0, 0, 0)) // 8 bits, RGBA, deflate, adaptive filtering, not interlaced
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write(SIGNATURE)
            write(chunk("IHDR", header))
            write(chunk("IDAT", compressed.toByteArray()))
            write(chunk("IEND", ByteArray(0)))
        }.toByteArray()
    }

    private fun chunk(type: String, data: ByteArray): ByteArray {
        val name = type.toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply { update(name); update(data) }.value
        return be32(data.size) + name + data + be32(crc.toInt())
    }

    private fun be32(v: Int): ByteArray = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

    private fun u32(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or
            ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)

    private fun paeth(a: Int, b: Int, c: Int): Int {
        val p = a + b - c
        val pa = Math.abs(p - a)
        val pb = Math.abs(p - b)
        val pc = Math.abs(p - c)
        return if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
    }
}
