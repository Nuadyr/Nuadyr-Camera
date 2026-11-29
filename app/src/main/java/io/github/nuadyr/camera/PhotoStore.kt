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
 * Saves JPEGs into Pictures/Nuadyr Camera through MediaStore.
 *
 * An app that only writes its own new media through MediaStore needs no storage permission on Android 10+,
 * so none is requested (the one :camerakit declares is removed in the app manifest).
 */
object PhotoStore {
    const val ALBUM = "Nuadyr Camera"

    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS", Locale.US)

    /** Blocking: call from a background dispatcher. Returns the content Uri of the saved photo. */
    @Throws(IOException::class)
    fun save(context: Context, jpeg: ByteArray): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "Nuadyr_${LocalDateTime.now().format(stamp)}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$ALBUM")
            // Hidden from other apps until the bytes are fully written.
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: throw IOException("MediaStore refused the new photo entry")

        try {
            val stream = resolver.openOutputStream(uri) ?: throw IOException("Could not open $uri for writing")
            stream.use { it.write(jpeg) }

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
