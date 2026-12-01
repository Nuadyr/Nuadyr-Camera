package com.camerakit

import android.content.Context
import android.os.Build
import android.util.Log
import android.util.AttributeSet
import android.view.WindowManager
import android.widget.FrameLayout
import com.camerakit.preview.CameraSurfaceTexture
import com.camerakit.preview.CameraSurfaceTextureListener
import com.camerakit.preview.CameraSurfaceView
import com.camerakit.util.CameraSizeCalculator
import com.camerakit.api.CameraApi
import com.camerakit.api.CameraAttributes
import com.camerakit.api.CameraEvents
import com.camerakit.api.CameraNotReadyException
import com.camerakit.api.ManagedCameraApi
import com.camerakit.api.camera1.Camera1
import com.camerakit.api.camera2.Camera2
import com.camerakit.type.CameraExtension
import com.camerakit.type.CameraFacing
import com.camerakit.type.CameraFlash
import com.camerakit.type.CameraSize
import com.camerakit.type.LensInfo
import jpegkit.Jpeg
import kotlinx.coroutines.*
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class CameraPreview : FrameLayout, CameraEvents {

    companion object {
        private const val FORCE_DEPRECATED_API = false
        private const val TAG = "CameraPreview"

        /** How long a camera may take to open, and then to deliver its first preview frame, before it is reported. */
        private const val OPEN_TIMEOUT_MILLIS = 10_000L
        private const val PREVIEW_TIMEOUT_MILLIS = 10_000L
    }

    var lifecycleState: LifecycleState = LifecycleState.STOPPED
    var surfaceState: SurfaceState = SurfaceState.SURFACE_WAITING
    var cameraState: CameraState = CameraState.CAMERA_CLOSED
        set(state) {
            field = state
            when (state) {
                CameraState.CAMERA_OPENED -> {
                    listener?.onCameraOpened()
                }
                CameraState.PREVIEW_STARTED -> {
                    listener?.onPreviewStarted()
                }
                CameraState.PREVIEW_STOPPED -> {
                    listener?.onPreviewStopped()
                }
                CameraState.CAMERA_CLOSING -> {
                    listener?.onCameraClosed()
                }
                else -> {
                    // ignore
                }
            }
        }

    var listener: Listener? = null

    var displayOrientation: Int = 0
    var previewOrientation: Int = 0
    var captureOrientation: Int = 0

    private val shotCounter = java.util.concurrent.atomic.AtomicLong()
    var previewSize: CameraSize = CameraSize(0, 0)
    var surfaceSize: CameraSize = CameraSize(0, 0)
        get() {
            return surfaceTexture?.size ?: field
        }

    var photoSize: CameraSize = CameraSize(0, 0)
    var flash: CameraFlash = CameraFlash.OFF
    var imageMegaPixels: Float = 2f

    private var cameraFacing: CameraFacing = CameraFacing.BACK
    private var selectedExtension: CameraExtension? = null
    private var surfaceTexture: CameraSurfaceTexture? = null
    private var attributes: CameraAttributes? = null

    // The zoom stops as corrected by the telephoto calibration; replaces the ones in [attributes] until the camera
    // opens again.
    @Volatile
    private var zoomStopsOverride: FloatArray? = null

    // What is known per lens as it changes after the camera opened (calibration, extension probing, photo size);
    // replaces the list in [attributes] until the camera opens again.
    @Volatile
    private var lensInfoOverride: List<LensInfo>? = null

    // The surface texture the current preview session was started on; null while no preview is started. A new GL
    // surface brings a new texture, which is why identity (not just the preview state) decides whether to restart.
    @Volatile
    private var previewingTexture: CameraSurfaceTexture? = null

    private val cameraSurfaceView: CameraSurfaceView = CameraSurfaceView(context)

    private val cameraDispatcher: CoroutineDispatcher = newSingleThreadContext("CAMERA")
    @Volatile
    private var cameraOpenContinuation: Continuation<Unit>? = null

    @Volatile
    private var previewStartContinuation: Continuation<Unit>? = null

    @SuppressWarnings("NewApi")
    private val cameraApi: CameraApi = ManagedCameraApi(
            when (Build.VERSION.SDK_INT < 21 || FORCE_DEPRECATED_API) {
                true -> Camera1(this)
                false -> Camera2(this, context)
            })

    constructor(context: Context) :
            super(context)

    constructor(context: Context, attributeSet: AttributeSet) :
            super(context, attributeSet)

    init {
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        displayOrientation = windowManager.defaultDisplay.rotation * 90

        cameraSurfaceView.cameraSurfaceTextureListener = object : CameraSurfaceTextureListener {
            override fun onSurfaceReady(cameraSurfaceTexture: CameraSurfaceTexture) {
                surfaceTexture = cameraSurfaceTexture
                surfaceState = SurfaceState.SURFACE_AVAILABLE
                if (lifecycleState == LifecycleState.STARTED || lifecycleState == LifecycleState.RESUMED) {
                    resume()
                }
            }
        }

        addView(cameraSurfaceView)
    }

    fun start(facing: CameraFacing) {
        GlobalScope.launch(cameraDispatcher) {
            runBlocking {
                lifecycleState = LifecycleState.STARTED
                cameraFacing = facing
                try {
                    withTimeout(OPEN_TIMEOUT_MILLIS) { openCamera() }
                } catch (e: Exception) {
                    // Never let a failed open end the coroutine unreported (that would crash the app) or leave this
                    // thread waiting: later start and resume calls run on it.
                    reportError("The $facing camera did not open", e)
                }
            }
        }
    }

    fun resume() {
        GlobalScope.launch(cameraDispatcher) {
            runBlocking {
                lifecycleState = LifecycleState.RESUMED
                // resume() is called by the lifecycle and again when the surface becomes ready. While the camera is
                // still opening (the first launch) both calls queue up behind it and both find a surface, so the
                // second one would restart a preview that is already running.
                if (isPreviewRunningOn(surfaceTexture)) return@runBlocking
                try {
                    withTimeout(PREVIEW_TIMEOUT_MILLIS) { startPreview() }
                } catch (e: CameraNotReadyException) {
                    // camera or surface not ready, wait.
                } catch (e: TimeoutCancellationException) {
                    if (cameraState == CameraState.PREVIEW_STARTED) {
                        // Frames did arrive after this call began, so the preview works; only this call's own
                        // "started" signal was missed. Calling that a failure would cover a working viewfinder.
                        Log.w(TAG, "The $cameraFacing preview is running; ignoring a late start timeout")
                    } else {
                        reportError("The $cameraFacing preview did not start", e)
                    }
                } catch (e: Exception) {
                    reportError("The $cameraFacing preview did not start", e)
                }
            }
        }
    }

    /** True when the preview already delivers frames to [texture], so there is nothing to start. */
    private fun isPreviewRunningOn(texture: CameraSurfaceTexture?): Boolean {
        return texture != null && texture === previewingTexture && cameraState == CameraState.PREVIEW_STARTED
    }

    private fun reportError(message: String, cause: Throwable) {
        Log.e(TAG, message, cause)
        listener?.onError(message)
    }

    fun pause() {
        lifecycleState = LifecycleState.PAUSED
        stopPreview()
    }

    fun stop() {
        lifecycleState = LifecycleState.STOPPED
        closeCamera()
    }

    /** Takes a photo and returns the id of the shot, which [Listener.onRawPhoto] repeats for the DNG that comes with it. */
    fun capturePhoto(callback: PhotoCallback): Long {
        val shotId = shotCounter.incrementAndGet()
        cameraApi.setFlash(flash)
        cameraApi.setNextShot(shotId, captureOrientation)
        cameraApi.capturePhoto { captured ->
            if (captured == null) {
                // The shot failed: say so now instead of leaving the caller to wait.
                callback.onCapture(null)
                return@capturePhoto
            }
            cameraApi.cameraHandler.post {
                val jpeg = Jpeg(captured)
                jpeg.rotate(captureOrientation)
                val transformedBytes = jpeg.jpegBytes
                jpeg.release()
                callback.onCapture(transformedBytes)
            }
        }
        return shotId
    }

    fun hasFlash(): Boolean {
        if (attributes?.flashes != null) {
            return true
        }
        return false
    }

    fun getSupportedFlashTypes(): Array<CameraFlash>? {
        return attributes?.flashes
    }

    /** Extensions (HDR, Night, ...) the open camera supports. Empty before it has opened or when it has none. */
    fun getSupportedExtensions(): Array<CameraExtension> {
        return attributes?.extensions ?: emptyArray<CameraExtension>()
    }

    fun setExposureCompensation(index: Int) {
        cameraApi.setExposureCompensation(index)
    }

    /**
     * Touch to focus at ([x], [y]), both 0..1 of the picture as it is shown (top left origin, upright, mirrored for the
     * front camera). The point is turned into the sensor's own frame here, so the camera never has to know how the
     * picture is rotated on screen.
     */
    fun focusAt(x: Float, y: Float) {
        val attributes = attributes ?: return
        val front = cameraFacing == CameraFacing.FRONT
        val u = if (front) 1f - x.coerceIn(0f, 1f) else x.coerceIn(0f, 1f)
        val v = y.coerceIn(0f, 1f)
        // The clockwise turn that makes the sensor image upright (before the mirror of the front camera).
        val turn = if (front) (attributes.sensorOrientation + displayOrientation) % 360 else previewOrientation
        when (turn) {
            90 -> cameraApi.setFocusPoint(v, 1f - u)
            180 -> cameraApi.setFocusPoint(1f - u, 1f - v)
            270 -> cameraApi.setFocusPoint(1f - v, u)
            else -> cameraApi.setFocusPoint(u, v)
        }
    }

    /** Drops the touch-to-focus point; the camera focuses and meters by itself again. */
    fun clearFocus() {
        cameraApi.clearFocusPoint()
    }

    /** Lowest and highest exposure compensation index of the open camera; both 0 before it opens or when unsupported. */
    fun getMinExposureCompensation(): Int = attributes?.exposureCompensationRange?.first ?: 0

    fun getMaxExposureCompensation(): Int = attributes?.exposureCompensationRange?.last ?: 0

    /** EV per index step, or 0 when exposure compensation is unsupported. */
    fun getExposureCompensationStep(): Float = attributes?.exposureCompensationStep ?: 0f

    fun setZoomStop(ratio: Float) {
        cameraApi.setZoomStop(ratio)
    }

    /** Lens stops of the open camera, ascending; just 1x before it opens or when it has one lens. */
    fun getZoomStops(): FloatArray = zoomStopsOverride ?: attributes?.zoomStops ?: floatArrayOf(1f)

    /** What the open camera knows about the lens behind each zoom stop, in the order of [getZoomStops]; empty when unknown. */
    fun getLensInfo(): List<LensInfo> = lensInfoOverride ?: attributes?.lenses ?: emptyList()

    fun getExtension(): CameraExtension? {
        return selectedExtension
    }

    /**
     * Selects the extension photos are taken with, or null for the regular session. It is a request: a camera that
     * does not support the extension keeps using the regular session. A running preview is restarted to apply it.
     */
    fun setExtension(extension: CameraExtension?) {
        if (selectedExtension == extension) return
        selectedExtension = extension
        cameraApi.setExtension(extension)
        if (lifecycleState == LifecycleState.RESUMED && cameraState == CameraState.PREVIEW_STARTED) {
            pause()
            resume()
        }
    }

    interface PhotoCallback {
        /** The photo's JPEG, or null when the shot failed. */
        fun onCapture(jpeg: ByteArray?)
    }

    // CameraEvents:

    override fun onCameraOpened(cameraAttributes: CameraAttributes) {
        cameraState = CameraState.CAMERA_OPENED
        attributes = cameraAttributes
        zoomStopsOverride = null
        lensInfoOverride = null
        cameraOpenContinuation?.resume(Unit)
        cameraOpenContinuation = null
    }

    override fun onZoomStopsChanged(ratios: FloatArray) {
        zoomStopsOverride = ratios
        listener?.onZoomStopsChanged()
    }

    override fun onCalibrationChanged(active: Boolean) {
        listener?.onCalibrationChanged(active)
    }

    override fun onLensInfoChanged(lenses: List<LensInfo>) {
        lensInfoOverride = lenses
        listener?.onLensInfoChanged()
    }

    override fun onSubjectTooClose(tooClose: Boolean, betterZoomStop: Float?) {
        listener?.onSubjectTooClose(tooClose, betterZoomStop)
    }

    override fun onRawPhoto(dng: ByteArray, shotId: Long) {
        listener?.onRawPhoto(dng, shotId)
    }

    override fun onCameraClosed() {
        cameraState = CameraState.CAMERA_CLOSED
    }

    override fun onCameraError() {
        // Wakes start() with the failure; without a pending open (the camera failed later) the app is told directly.
        val pending = cameraOpenContinuation
        cameraOpenContinuation = null
        if (pending != null) {
            pending.resumeWithException(IllegalStateException("The camera reported an error"))
        } else {
            listener?.onError("The camera reported an error")
        }
    }

    override fun onPreviewStarted() {
        cameraState = CameraState.PREVIEW_STARTED
        previewStartContinuation?.resume(Unit)
        previewStartContinuation = null
    }

    override fun onPreviewStopped() {
        cameraState = CameraState.PREVIEW_STOPPED
    }

    override fun onPreviewError() {
        val pending = previewStartContinuation
        previewStartContinuation = null
        if (pending != null) {
            pending.resumeWithException(IllegalStateException("The camera refused the preview"))
        } else {
            listener?.onError("The camera refused the preview")
        }
    }

    override fun onFocusChanged(focused: Boolean) {
        listener?.onFocusChanged(focused)
    }

    // State enums:

    enum class LifecycleState {
        STARTED,
        RESUMED,
        PAUSED,
        STOPPED;
    }

    enum class SurfaceState {
        SURFACE_AVAILABLE,
        SURFACE_WAITING;
    }

    enum class CameraState {
        CAMERA_OPENING,
        CAMERA_OPENED,
        PREVIEW_STARTING,
        PREVIEW_STARTED,
        PREVIEW_STOPPING,
        PREVIEW_STOPPED,
        CAMERA_CLOSING,
        CAMERA_CLOSED;
    }

    // Camera control:

    // Cancellable, so a timeout can end the wait; the continuation is dropped then, so a late event finds none.
    private suspend fun openCamera(): Unit = suspendCancellableCoroutine {
        cameraOpenContinuation = it
        it.invokeOnCancellation { cameraOpenContinuation = null }
        cameraState = CameraState.CAMERA_OPENING
        try {
            cameraApi.open(cameraFacing)
        } catch (e: Exception) {
            cameraOpenContinuation = null
            throw e
        }
    }

    private suspend fun startPreview(): Unit = suspendCancellableCoroutine {
        previewStartContinuation = it
        it.invokeOnCancellation { previewStartContinuation = null }
        val surfaceTexture = surfaceTexture
        val attributes = attributes
        if (surfaceTexture != null && attributes != null) {
            cameraState = CameraState.PREVIEW_STARTING
            previewingTexture = surfaceTexture

            previewOrientation = when (cameraFacing) {
                CameraFacing.BACK -> (attributes.sensorOrientation - displayOrientation + 360) % 360
                CameraFacing.FRONT -> {
                    val result = (attributes.sensorOrientation + displayOrientation) % 360
                    (360 - result) % 360
                }
            }

            captureOrientation = when (cameraFacing) {
                CameraFacing.BACK -> (attributes.sensorOrientation - displayOrientation + 360) % 360
                CameraFacing.FRONT -> (attributes.sensorOrientation + displayOrientation + 360) % 360
            }

            if (Build.VERSION.SDK_INT >= 21 && !FORCE_DEPRECATED_API) {
                surfaceTexture.setRotation(displayOrientation)
            }

            previewSize = CameraSizeCalculator(attributes.previewSizes)
                    .findClosestSizeContainingTarget(when (previewOrientation % 180 == 0) {
                        true -> CameraSize(width, height)
                        false -> CameraSize(height, width)
                    })

            surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
            surfaceTexture.size = when (previewOrientation % 180) {
                0 -> previewSize
                else -> CameraSize(previewSize.height, previewSize.width)
            }

            photoSize = CameraSizeCalculator(attributes.photoSizes)
                    .findClosestSizeMatchingArea((imageMegaPixels * 1000000).toInt())

            cameraApi.setPreviewOrientation(previewOrientation)
            cameraApi.setPreviewSize(previewSize)
            cameraApi.setPhotoSize(photoSize)
            try {
                cameraApi.startPreview(surfaceTexture)
            } catch (e: Exception) {
                previewStartContinuation = null
                throw e
            }
        } else {
            previewStartContinuation = null
            it.resumeWithException(CameraNotReadyException("No surface or camera attributes yet"))
        }
    }

    private fun stopPreview() {
        previewingTexture = null
        cameraState = CameraState.PREVIEW_STOPPING
        cameraApi.stopPreview()
    }

    private fun closeCamera() {
        previewingTexture = null
        cameraState = CameraState.CAMERA_CLOSING
        cameraApi.release()
    }

    // Listener:

    interface Listener {
        fun onCameraOpened()
        fun onCameraClosed()
        fun onPreviewStarted()
        fun onPreviewStopped()
        fun onFocusChanged(focused: Boolean)

        /** The zoom stops were corrected after the camera opened; read them again with [getZoomStops]. */
        fun onZoomStopsChanged()

        /** The lens stops are being calibrated (true) or are final (false). */
        fun onCalibrationChanged(active: Boolean)

        /** What is known per lens changed; read it again with [getLensInfo]. */
        fun onLensInfoChanged()

        /** The subject is nearer than the lens in use can focus; [betterZoomStop] is a stop that focuses closer, or null. */
        fun onSubjectTooClose(tooClose: Boolean, betterZoomStop: Float?)

        /** The DNG that comes with a photo, on a background thread; see [CameraEvents.onRawPhoto]. */
        fun onRawPhoto(dng: ByteArray, shotId: Long)

        /** The camera failed to open, or its preview failed to start; [message] says which. */
        fun onError(message: String)
    }

}