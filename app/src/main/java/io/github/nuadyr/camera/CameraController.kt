package io.github.nuadyr.camera

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.camerakit.CameraKit
import com.camerakit.CameraKitView
import com.camerakit.type.CameraFlash
import com.camerakit.type.LensInfo
import com.camerakit.type.FaceBox
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.abs

private const val LOG_TAG = "NuadyrCamera"

/** Photo size CameraKit aims for (its own default is 2 MP). It picks the closest size the camera offers. */
private const val IMAGE_MEGAPIXELS = 12f

/** The main lens, and the only stop of a camera with one lens. */
private const val MAIN_ZOOM = 1f

/** Zoom stops are rounded to 0.1, so anything this close to 1x is the main lens. */
private const val MAIN_ZOOM_TOLERANCE = 0.05f

/**
 * CameraKit never calls back when a capture fails, so a capture that takes longer than this is given up on. A dark
 * shot adds one bounded step to the metering a single shot already does (see `LowLightAssist` in :camerakit): the
 * burst, up to 8 s. It no longer waits for autofocus or for a steady phone.
 */
private const val CAPTURE_TIMEOUT_MILLIS = 20_000L

/** The id of no shot: shot ids count up from 1. */

/**
 * Owns the [CameraKitView] and the camera state the UI needs (flash availability and mode).
 * Lifecycle calls (onStart / onResume / onPause / onStop) are forwarded by the screen.
 */
@Stable
class CameraController(private val context: Context) {

    /** The file name stamp of the shot in progress; the file of the shot is saved under it. */
    @Volatile
    var shotStamp: String = PhotoStore.newStamp()
        private set

    private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // One photo is processed and written at a time: each decode holds a whole frame in memory.
    private val saveLock = Mutex()

    init {
        // Shots an earlier run did not finish publishing (the app was killed meanwhile) are saved now, once per process.
        val appContext = context.applicationContext
        saveScope.launch {
            PendingShots.recoverOnce(appContext) { stamp, bytes ->
                saveLock.withLock { PhotoStore.save(appContext, Shot.Jpeg(bytes), stamp) }
                true
            }
        }
    }

    // The shot being waited for; it ends with the camera's JPEG.
    @Volatile
    private var awaitedShot: CancellableContinuation<Shot?>? = null

    /** True only while the active camera reports flash hardware. Hidden in the UI otherwise. */
    var flashAvailable by mutableStateOf(false)
        private set

    var flashOn by mutableStateOf(false)
        private set

    /** True while the front camera is open. It has no flash of its own, so the screen lights up instead. */
    var isFront by mutableStateOf(false)
        private set

    /** Front camera: whether the screen is lit white while the photo is taken. */
    var screenFlashOn by mutableStateOf(false)
        private set

    /** The flash button is shown for a rear camera with a flash, and always for the front camera. */
    val flashControlVisible: Boolean get() = isFront || flashAvailable

    /**
     * True from the moment a camera is being opened (app start, resume, or [flip]) until its preview delivers its
     * first frame. The screen covers the viewfinder with a loading animation meanwhile. It only reports the state:
     * it does not block or delay [flip], so a quick second flip simply keeps it showing until the last preview runs.
     */
    var previewLoading by mutableStateOf(true)
        private set

    /**
     * True when the camera failed to open or its preview did not start (reported by CameraKit, or after it waited
     * 10 s). [previewLoading] is false then, so Flip works and the other camera can be tried. Cleared when a camera
     * starts opening again or a preview runs.
     */
    var previewFailed by mutableStateOf(false)
        private set

    /**
     * True while the camera calibrates its lens stops, which only happens the first time a camera is opened on a
     * device. The screen covers everything and ignores input until it is false, so the zoom stops the user sees are
     * the final ones.
     */
    var calibrating by mutableStateOf(false)
        private set

    /** True while autofocus is locked on (the focus ring is green). False for fixed-focus cameras. */
    var focused by mutableStateOf(false)
        private set

    /** Current tracked face in normalized preview coordinates, or null when face tracking is unavailable. */
    var face by mutableStateOf<FaceBox?>(null)
        private set

    /** Exposure compensation as an index; the EV shown to the user is [evValue]. Reset to 0 when the camera flips. */
    var evIndex by mutableIntStateOf(0)
        private set

    var evMin by mutableIntStateOf(0)
        private set

    var evMax by mutableIntStateOf(0)
        private set

    private var evStep by mutableFloatStateOf(0f)

    /** False for cameras without exposure compensation, so the slider is hidden. */
    val evAvailable: Boolean get() = evMax > evMin && evStep > 0f

    val evValue: Float get() = evIndex * evStep

    /**
     * The lenses of the active camera as zoom ratios (for example 0.5, 1, 3), ascending. Zoom only ever rests on one
     * of these, so it is always an optical lens and never a sensor crop. A single entry means there is nothing to
     * switch to. Re-read whenever a camera opens, so it changes with [flip].
     */
    var zoomStops by mutableStateOf(listOf(MAIN_ZOOM))
        private set

    /** The stop the camera is on; always one of [zoomStops]. */
    var zoomStop by mutableFloatStateOf(MAIN_ZOOM)
        private set

    /**
     * What the camera knows about the lens behind each of [zoomStops], in the same order (its own flash, closest focus,
     * field of view, ...). Empty until the camera reports it. Some of it only becomes final
     * once the first-launch calibration is over, so it is read again when the camera says it changed.
     */
    var lensInfo by mutableStateOf<List<LensInfo>>(emptyList())
        private set

    /** The lens behind the current [zoomStop], or null while the camera has not reported its lenses. */
    val currentLens: LensInfo? get() = lensInfo.getOrNull(zoomStops.indexOf(zoomStop))

    /**
     * Whether the flash works on the lens in use. A rear camera can have a lens that does not fire the flash while the
     * others do; the button is disabled there, and the camera takes the photo without it whatever [flashOn] says. The
     * choice is kept, so it applies again on the next lens that has the flash.
     */
    val flashUsable: Boolean get() = currentLens?.flash != false

    /**
     * True while the subject is nearer than the lens in use can focus. [closerLensStop] is then the stop of a lens
     * that focuses closer (often the ultrawide), or null when none does.
     */
    var subjectTooClose by mutableStateOf(false)
        private set

    var closerLensStop by mutableStateOf<Float?>(null)
        private set

    /**
     * True when the open rear camera can take a full-resolution photo on its main lens and has not refused to. The HQ
     * button is enabled only then. Re-read when the camera opens and when it refuses the mode.
     */
    var hqAvailable by mutableStateOf(false)
        private set

    /** True while the main lens (1x) is the stop in use: the only lens HQ applies to. */
    val mainLensSelected: Boolean get() = !isFront && abs(zoomStop - MAIN_ZOOM) < MAIN_ZOOM_TOLERANCE

    /** False for cameras with one lens, so the stop selector is hidden and pinching does nothing. */
    val zoomAvailable: Boolean get() = zoomStops.size > 1

    val view: CameraKitView = CameraKitView(context).apply {
        setImageMegaPixels(IMAGE_MEGAPIXELS)
        // CameraKitView keeps the last flash mode in a static field, so start from a known state.
        setFlash(CameraKit.FLASH_OFF)
        // The camera's JPEG is delivered on a camera thread.
        setCameraListener(object : CameraKitView.CameraListener {
            override fun onOpened() = refreshCameraSupport()
            override fun onZoomStopsChanged() = refreshZoomStops()
            override fun onLensInfoChanged() = refreshLensInfo()
            override fun onHighResolutionChanged() {
                hqAvailable = view.isHighResolutionAvailable
            }
            override fun onSubjectTooClose(tooClose: Boolean, betterZoomStop: Float?) {
                subjectTooClose = tooClose
                closerLensStop = if (tooClose) betterZoomStop else null
            }
            override fun onCalibrationChanged(active: Boolean) {
                calibrating = active
            }
            override fun onClosed() {
                flashAvailable = false
                hqAvailable = false
                this@CameraController.lensInfo = emptyList()
                subjectTooClose = false
                closerLensStop = null
                focused = false
                face = null
                previewLoading = true
                previewFailed = false
            }
        })
        setPreviewListener(object : CameraKitView.PreviewListener {
            // Camera attributes are guaranteed to be set once the preview runs.
            override fun onStart() {
                previewLoading = false
                previewFailed = false
                refreshCameraSupport()
            }

            override fun onStop() {
                focused = false
                face = null
            }
        })
        setFocusListener { locked -> focused = locked }
        setFaceListener { trackedFace -> face = trackedFace }
        setErrorListener { _, error ->
            Log.e(LOG_TAG, "Camera failed: ${error.message}")
            previewLoading = false
            previewFailed = true
        }
    }

    init {
        isFront = view.facing == CameraKit.FACING_FRONT
    }

    fun toggleFlash() {
        if (isFront) {
            screenFlashOn = !screenFlashOn
        } else if (flashAvailable) {
            applyFlash(!flashOn)
        }
    }

    /** Switches full-resolution photos on or off; they are only taken on the main lens (see [mainLensSelected]). */
    fun setHighResolution(on: Boolean) {
        view.setHighResolution(on)
    }

    fun setExposure(index: Int) {
        val clamped = index.coerceIn(evMin, evMax)
        if (clamped == evIndex) return
        evIndex = clamped
        view.setExposureCompensation(clamped)
    }

    /** Moves to the stop closest to [ratio]. */
    fun selectZoomStop(ratio: Float) {
        val stop = zoomStops.minByOrNull { abs(it - ratio) } ?: return
        if (stop == zoomStop) return
        zoomStop = stop
        view.setZoomStop(stop)
        // The hint belongs to the lens it was measured on; the camera reports again if it still applies.
        subjectTooClose = false
        closerLensStop = null
    }

    /** Moves one stop longer (+1) or wider (-1). Returns false at the end of the range, where nothing moved. */
    fun stepZoom(direction: Int): Boolean {
        val target = zoomStops.indexOf(zoomStop) + direction
        if (target !in zoomStops.indices) return false
        selectZoomStop(zoomStops[target])
        return true
    }

    fun flip() {
        // The button is disabled while loading; this also drops a second tap that lands before it redraws.
        if (previewLoading || calibrating) return
        // The other camera has its own exposure range; start it at zero.
        evIndex = 0
        view.setExposureCompensation(evIndex)
        // The other camera has its own lenses; start it on the main one.
        zoomStop = MAIN_ZOOM
        zoomStops = listOf(MAIN_ZOOM)
        lensInfo = emptyList()
        subjectTooClose = false
        closerLensStop = null
        view.setZoomStop(MAIN_ZOOM)
        // The other camera may have no flash; flash support is re-read once it has opened.
        applyFlash(false)
        flashAvailable = false
        hqAvailable = false
        focused = false
        face = null
        previewLoading = true
        previewFailed = false
        view.toggleFacing()
        isFront = view.facing == CameraKit.FACING_FRONT
    }

    /**
     * Takes a picture and returns it as the camera's JPEG. Null if the camera reported that the shot failed (at once)
     * or never delivered one (after [CAPTURE_TIMEOUT_MILLIS]).
     */
    suspend fun capture(): Shot? = withTimeoutOrNull(CAPTURE_TIMEOUT_MILLIS) {
        val stamp = PhotoStore.newStamp()
        shotStamp = stamp
        // Read at the tap: the lens that takes the shot is the one on screen now.
        val lowestIso = currentLens?.lowestIso ?: 0
        val started = SystemClock.elapsedRealtime()
        suspendCancellableCoroutine<Shot?> { continuation ->
            awaitedShot = continuation
            continuation.invokeOnCancellation { if (awaitedShot === continuation) awaitedShot = null }
            view.captureImage { _, jpeg ->
                Log.i(LOG_TAG, "Shot timing: the camera delivered its JPEG ${SystemClock.elapsedRealtime() - started} ms after the tap")
                // A failed shot (null) ends the wait too, whichever kind it was. It resumes its own wait only, so a
                // late callback of an earlier shot cannot end this one.
                if (awaitedShot === continuation) awaitedShot = null
                if (continuation.isActive) continuation.resume(jpeg?.let { Shot.Jpeg(it, lowestIso) })
            }
        }
    }

    /**
     * Saves a finished shot (a JPEG, see [PhotoStore.save]) without holding the shutter: the next photo can be taken
     * while this one is still being written. The camera's JPEG is first copied to the app's private storage (see
     * [PendingShots]), so the shot survives the app being killed while it is processed; the copy is deleted once the
     * photo is published, and kept (to be saved at the next launch) when the save fails. [onDone] gets the Uri of the
     * saved photo, or null when the save failed, and is always called exactly once, on a background thread, even when
     * the save ends in an error (out of memory included). It lives in the controller's own scope, so leaving the
     * screen does not lose a shot that is still being written.
     */
    fun saveInBackground(shot: Shot, stamp: String, onDone: (saved: Uri?) -> Unit) {
        saveScope.launch {
            // Not behind the lock: a shot waiting for its turn is already safe.
            val kept = PendingShots.keep(context, stamp, shot)
            val saved = try {
                saveLock.withLock { PhotoStore.save(context, shot, stamp) }.also { PendingShots.discard(kept) }
            } catch (e: Exception) {
                Log.w(LOG_TAG, "Could not save the photo; its copy is kept for the next launch", e)
                null
            } catch (e: OutOfMemoryError) {
                Log.w(LOG_TAG, "Out of memory while saving the photo; its copy is kept for the next launch", e)
                null
            }
            onDone(saved)
        }
    }

    private fun applyFlash(on: Boolean) {
        flashOn = on
        view.setFlash(if (on) CameraKit.FLASH_ON else CameraKit.FLASH_OFF)
    }

    private fun refreshCameraSupport() {
        refreshFlashSupport()
        hqAvailable = view.isHighResolutionAvailable
        evMin = view.minExposureCompensation
        evMax = view.maxExposureCompensation
        evStep = view.exposureCompensationStep
        evIndex = evIndex.coerceIn(evMin, evMax)
        view.setExposureCompensation(evIndex)
        refreshZoomStops()
        refreshLensInfo()
    }

    /** Re-reads what the camera knows per lens. */
    private fun refreshLensInfo() {
        lensInfo = view.lensInfo
    }

    /** Re-reads the lens stops; also runs when the telephoto stop is corrected (3.4x becomes 3.5x) after opening. */
    private fun refreshZoomStops() {
        zoomStops = view.zoomStops.toList().ifEmpty { listOf(MAIN_ZOOM) }
        zoomStop = zoomStops.minBy { abs(it - zoomStop) }
        view.setZoomStop(zoomStop)
        lensInfo = view.lensInfo
    }

    private fun refreshFlashSupport() {
        // CameraKitView.hasFlash() is true for any open camera, even when the list of flash modes is empty,
        // so ask for the modes themselves. The Camera2 backend can only fire the flash as FLASH_ON.
        val modes = view.supportedFlashTypes
        flashAvailable = modes != null && modes.contains(CameraFlash.ON)
        if (!flashAvailable && flashOn) applyFlash(false)
    }
}
