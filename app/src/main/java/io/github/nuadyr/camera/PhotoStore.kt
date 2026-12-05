package io.github.nuadyr.camera

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Saves shots into Pictures/Nuadyr Camera as JPEGs, with the camera's tuned JPEG look kept and the per-shot pass
 * applied first.
 */
object PhotoStore {
    const val ALBUM = "Nuadyr Camera"

    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS", Locale.US)

    private const val MIME_JPEG = "image/jpeg"

    /** A file name stamp; the JPEG of one shot carries it in its name. */
    fun newStamp(): String = LocalDateTime.now().format(stamp)

    /**
     * Blocking: call from a background dispatcher. Saves [shot] and returns the content Uri of the photo to show: the
     * JPEG of the shot.
     */
    @Throws(IOException::class)
    fun save(context: Context, shot: Shot, shotStamp: String = newStamp()): Uri = when (shot) {
        is Shot.Jpeg -> saveJpegShot(context, shot.bytes, shot.lowestIso, shotStamp)
    }

    private fun saveJpegShot(context: Context, jpeg: ByteArray, lowestIso: Int, shotStamp: String): Uri {
        val processed = JpegEncoder.fromJpeg(jpeg, lowestIso = lowestIso)?.bytes ?: jpeg
        return write(context, processed, "Nuadyr_$shotStamp.jpg", MIME_JPEG)
    }

    private fun write(context: Context, bytes: ByteArray, name: String, mimeType: String): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$ALBUM")
            // Hidden from other apps until the bytes are fully written.
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: throw IOException("MediaStore refused the new photo entry")

        try {
            val stream = resolver.openOutputStream(uri) ?: throw IOException("Could not open $uri for writing")
            stream.use { it.write(bytes) }

            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (t: Throwable) {
            // Never leave a half-written, pending entry behind.
            resolver.delete(uri, null, null)
            throw t
        }
        return uri
    }
}
