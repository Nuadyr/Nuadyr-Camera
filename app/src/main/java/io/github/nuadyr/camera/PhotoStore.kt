package io.github.nuadyr.camera

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Saves shots into Pictures/Nuadyr Camera through MediaStore, by what the lens delivered:
 *  - a lens that supports RAW delivers a DNG: it is saved as a DNG, and the PNG pipeline (see [PngEncoder]) is then
 *    applied to it and saved as a PNG next to it;
 *  - any other lens delivers a JPEG: it is saved as a JPEG, untouched, with no PNG and no per-shot pass.
 *
 * An app that only writes its own new media through MediaStore needs no storage permission on Android 10+,
 * so none is requested (the one :camerakit declares is removed in the app manifest).
 */
object PhotoStore {
    const val ALBUM = "Nuadyr Camera"

    /**
     * Whether a saved DNG also gets the PNG pipeline: decoded, run through the per-shot pass (micro contrast, Poisson
     * noise, 4:2:2 chroma; see [com.camerakit.api.camera2.ext.ShotPass]) and written as a lossless PNG. It only ever
     * applies to RAW shots; a JPEG shot is saved as the JPEG it is.
     */
    const val PNG_PHOTOS = true

    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS", Locale.US)

    private const val LOG_TAG = "PhotoStore"
    private const val MIME_JPEG = "image/jpeg"
    private const val MIME_PNG = "image/png"
    private const val BYTES_PER_KIB = 1024
    private const val MIME_DNG = "image/x-adobe-dng"

    /** A file name stamp; the DNG and the PNG of one shot share it, so they sit side by side. */
    fun newStamp(): String = LocalDateTime.now().format(stamp)

    /**
     * Blocking: call from a background dispatcher. Saves [shot] and returns the content Uri of the photo to show: the
     * JPEG of a JPEG shot, or for a RAW shot the PNG made from its DNG (the DNG itself when the PNG could not be made
     * or written, so the shot is never lost). A RAW shot is saved when its DNG is written.
     */
    @Throws(IOException::class)
    fun save(context: Context, shot: Shot, shotStamp: String = newStamp()): Uri = when (shot) {
        is Shot.Jpeg -> write(context, shot.bytes, "Nuadyr_$shotStamp.jpg", MIME_JPEG)
        is Shot.Raw -> saveRawShot(context, shot.dng, shotStamp)
    }

    private fun saveRawShot(context: Context, dng: ByteArray, shotStamp: String): Uri {
        val dngUri = write(context, dng, "Nuadyr_$shotStamp.dng", MIME_DNG)
        if (!PNG_PHOTOS) return dngUri
        val started = SystemClock.elapsedRealtime()
        val png = PngEncoder.fromImage(dng) ?: return dngUri
        val encoded = SystemClock.elapsedRealtime()
        return try {
            val uri = write(context, png, "Nuadyr_$shotStamp.png", MIME_PNG)
            Log.i(LOG_TAG, "Save timing: PNG made from the DNG in ${encoded - started} ms (${png.size / BYTES_PER_KIB} KiB), " +
                "written in ${SystemClock.elapsedRealtime() - encoded} ms")
            uri
        } catch (e: IOException) {
            Log.w(LOG_TAG, "Could not save the PNG, the DNG is kept", e)
            dngUri
        }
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
