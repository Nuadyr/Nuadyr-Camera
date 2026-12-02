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
 *  - a lens that supports RAW delivers a DNG, which is converted: the PNG pipeline (see [PngEncoder]) is applied to it
 *    and only the PNG is saved, with every EXIF tag of the DNG in it (an `eXIf` chunk). The DNG is not kept next to
 *    it; it is saved, as a DNG, only when no PNG could be made or written, or when the PNG is half size or could not
 *    take the EXIF, so a shot is never lost;
 *  - any other lens delivers a JPEG: it is saved as a JPEG, untouched, with no PNG and no per-shot pass.
 *
 * An app that only writes its own new media through MediaStore needs no storage permission on Android 10+,
 * so none is requested (the one :camerakit declares is removed in the app manifest).
 */
object PhotoStore {
    const val ALBUM = "Nuadyr Camera"

    /**
     * Whether a RAW shot is converted: the DNG is decoded, turned upright, run through the per-shot pass (micro
     * contrast, Poisson noise, 4:2:2 chroma; see [com.camerakit.api.camera2.ext.ShotPass]) and saved as a lossless PNG
     * in place of the DNG. It only ever applies to RAW shots; a JPEG shot is saved as the JPEG it is. Off saves the DNG.
     */
    const val PNG_PHOTOS = true

    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS", Locale.US)

    private const val LOG_TAG = "PhotoStore"
    private const val MIME_JPEG = "image/jpeg"
    private const val MIME_PNG = "image/png"
    private const val BYTES_PER_KIB = 1024
    private const val MIME_DNG = "image/x-adobe-dng"

    /** A file name stamp; the PNG (or, failing that, the DNG) of one shot carries it in its name. */
    fun newStamp(): String = LocalDateTime.now().format(stamp)

    /**
     * Blocking: call from a background dispatcher. Saves [shot] and returns the content Uri of the photo to show: the
     * JPEG of a JPEG shot, or for a RAW shot the PNG made from its DNG (the DNG itself when no PNG could be made or
     * written, so the shot is never lost).
     */
    @Throws(IOException::class)
    fun save(context: Context, shot: Shot, shotStamp: String = newStamp()): Uri = when (shot) {
        is Shot.Jpeg -> write(context, shot.bytes, "Nuadyr_$shotStamp.jpg", MIME_JPEG)
        is Shot.Raw -> saveRawShot(context, shot.dng, shotStamp)
    }

    private fun saveRawShot(context: Context, dng: ByteArray, shotStamp: String): Uri {
        if (PNG_PHOTOS) {
            val started = SystemClock.elapsedRealtime()
            val png = PngEncoder.fromDng(dng)
            if (png != null) {
                val encoded = SystemClock.elapsedRealtime()
                try {
                    val uri = write(context, png.bytes, "Nuadyr_$shotStamp.png", MIME_PNG)
                    Log.i(LOG_TAG, "Save timing: PNG made from the DNG in ${encoded - started} ms " +
                        "(${png.bytes.size / BYTES_PER_KIB} KiB), written in ${SystemClock.elapsedRealtime() - encoded} ms")
                    // A PNG that is not the whole shot (half size, or without the EXIF of the DNG) leaves the DNG next to it.
                    if (!png.fullResolution || !png.exifKept) keepDng(context, dng, shotStamp)
                    return uri
                } catch (e: IOException) {
                    Log.w(LOG_TAG, "Could not save the PNG, the DNG is kept", e)
                }
            }
        }
        return write(context, dng, "Nuadyr_$shotStamp.dng", MIME_DNG)
    }

    /**
     * Saves the DNG next to a PNG that is only half size or that could not take the DNG's EXIF, so the full frame, or
     * the metadata, is not lost with it. Best effort: the PNG is already saved, so a failure here is logged and nothing
     * more.
     */
    private fun keepDng(context: Context, dng: ByteArray, shotStamp: String) {
        try {
            write(context, dng, "Nuadyr_$shotStamp.dng", MIME_DNG)
            Log.w(LOG_TAG, "The PNG is half size or has no EXIF, so the DNG is kept next to it")
        } catch (e: IOException) {
            Log.w(LOG_TAG, "Could not keep the DNG next to the PNG", e)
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
