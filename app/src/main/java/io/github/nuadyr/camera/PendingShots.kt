package io.github.nuadyr.camera

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean

private const val LOG_TAG = "PendingShots"

/**
 * A copy of every shot in the app's private storage while the shot is still being processed. The processing (the
 * per-shot pass and the JPEG re-encode) takes seconds, and until it is published to MediaStore the photo would only
 * exist in memory: if the app were backgrounded and killed meanwhile, the photo would be gone. So the camera's JPEG
 * is written here first (a plain file write, fast), the shot is processed and published, and only then is this copy
 * deleted. A copy that is still here at the next launch is a shot that never finished, and is saved then
 * ([recoverOnce]).
 *
 * The files live in `filesDir` and not in the cache: the system may empty a cache at any time, and this is the one
 * copy of a photo. A copy is written under a temporary name and renamed when complete, so a half-written file is
 * never taken for a shot.
 */
object PendingShots {
    private const val DIRECTORY = "pending"
    private const val EXTENSION = ".jpg"
    private const val TEMPORARY_EXTENSION = ".part"

    private val recoveryStarted = AtomicBoolean(false)

    /**
     * Writes [shot] to private storage under [stamp] and returns the file, or null when it could not be written (the
     * shot is then saved without the safety copy, which is no worse than before). Blocking: call from a background
     * dispatcher.
     */
    fun keep(context: Context, stamp: String, shot: Shot): File? {
        return try {
            val directory = directory(context)
            val temporary = File(directory, stamp + TEMPORARY_EXTENSION)
            FileOutputStream(temporary).use { stream ->
                stream.write(shot.bytes)
                // Out to the storage itself, not only to the system's cache of it: this is the copy that has to
                // survive the app being killed or the phone running out of battery.
                stream.fd.sync()
            }
            val kept = File(directory, stamp + EXTENSION)
            if (!temporary.renameTo(kept)) {
                temporary.delete()
                Log.w(LOG_TAG, "Could not finish the safety copy of shot $stamp")
                return null
            }
            kept
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Could not write the safety copy of shot $stamp", e)
            null
        }
    }

    /** Removes the safety copy of a shot that has been published. */
    fun discard(kept: File?) {
        if (kept != null && !kept.delete() && kept.exists()) {
            Log.w(LOG_TAG, "Could not delete ${kept.name}; it will be saved again at the next launch")
        }
    }

    /**
     * Once per process, the first time it is called: calls [save] with the stamp and the bytes of every shot an earlier
     * run left behind, oldest first, and deletes the copy when [save] returns true. A copy [save] gives up on stays for
     * the next launch. Blocking: call from a background dispatcher. The first call comes before any shot of this
     * process exists, so a copy found here can only be one that an earlier run did not finish.
     */
    suspend fun recoverOnce(context: Context, save: suspend (stamp: String, bytes: ByteArray) -> Boolean) {
        if (!recoveryStarted.compareAndSet(false, true)) return
        val directory = directory(context)
        val files = directory.listFiles() ?: return
        files.filter { it.name.endsWith(TEMPORARY_EXTENSION) }.forEach { it.delete() }
        files.filter { it.isFile && it.name.endsWith(EXTENSION) }.sortedBy { it.name }.forEach { file ->
            val stamp = file.name.removeSuffix(EXTENSION)
            val saved = try {
                save(stamp, file.readBytes())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(LOG_TAG, "Could not recover shot $stamp", e)
                false
            } catch (e: OutOfMemoryError) {
                Log.w(LOG_TAG, "Out of memory while recovering shot $stamp", e)
                false
            }
            if (saved) {
                Log.i(LOG_TAG, "Recovered shot $stamp")
                discard(file)
            }
        }
    }

    private fun directory(context: Context): File =
        File(context.filesDir, DIRECTORY).also { it.mkdirs() }
}
