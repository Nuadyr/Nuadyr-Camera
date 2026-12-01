package com.camerakit.api.camera2

import android.content.Context
import android.content.Context.CAMERA_SERVICE
import android.content.SharedPreferences
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.hardware.camera2.params.ExtensionSessionConfiguration
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import android.util.Log
import android.view.Surface
import com.camerakit.api.CameraApi
import com.camerakit.api.CameraAttributes
import com.camerakit.api.CameraEvents
import com.camerakit.api.CameraHandler
import com.camerakit.api.CameraNotReadyException
import com.camerakit.api.camera2.ext.*
import com.camerakit.type.CameraExtension
import com.camerakit.type.CameraFacing
import com.camerakit.type.CameraFlash
import com.camerakit.type.CameraSize
import com.camerakit.type.LensInfo
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs

@RequiresApi(21)
@SuppressWarnings("MissingPermission")
class Camera2(eventsDelegate: CameraEvents, context: Context) :
        CameraApi, CameraEvents by eventsDelegate {

    override val cameraHandler: CameraHandler = CameraHandler.get()

    private val cameraManager: CameraManager =
            context.getSystemService(CAMERA_SERVICE) as CameraManager

    private var cameraDevice: CameraDevice? = null
    private var cameraAttributes: CameraAttributes? = null
    private var cameraCharacteristics: CameraCharacteristics? = null

    private var captureSession: CameraCaptureSession? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null

    private var imageReader: ImageReader? = null

    // RAW (DNG) capture next to the JPEG. The reader is part of the regular session; a camera that refuses a session
    // with it gets one without (see retryRegularPreview) and RAW stays off until the camera is opened again.
    private var rawReader: ImageReader? = null
    private var rawDisabled = false
    private var rawShotPending = false
    private var pendingRawImage: Image? = null
    private var pendingRawResult: TotalCaptureResult? = null
    private var pendingRawShotId = 0L
    private var pendingRawOrientation = 0

    // Writes the DNGs. Created on the first one, and shut down (after the queued DNGs) when the camera is released.
    private var rawExecutor: ExecutorService? = null

    // What the app said about the next shot (see setNextShot), and what the shot in progress took from it.
    @Volatile
    private var nextShotId = 0L

    @Volatile
    private var nextShotOrientation = 0
    private var currentShotId = 0L
    private var currentShotOrientation = 0

    // What auto exposure last metered on the preview: the input of the handheld shutter cap (see ExposureCap).
    private var meteredExposureNs = 0L
    private var meteredIso = 0

    // Where the camera meters exposure and focuses, in active-array pixels: the point the user tapped (see
    // setFocusPoint), else the largest face (see trackFaces), else nothing, which leaves the camera's own default.
    @Volatile
    private var tapRegion: MeteringRectangle? = null

    @Volatile
    private var faceRegion: MeteringRectangle? = null

    // The part of the sensor the preview shows (zoom crops it); taps and faces are placed inside it.
    @Volatile
    private var lastCropRegion: Rect? = null

    @Volatile
    private var tapGeneration = 0

    // True while the tap's autofocus trigger holds the lens (until it is cancelled).
    @Volatile
    private var tapLocked = false

    @Volatile
    private var faceDetectionOn = false
    private var faceMissingFrames = 0
    private var lastFaceUpdate = 0L

    // The app's callback for the shot in progress: the JPEG, or null when the shot failed (see failShot). Every
    // write happens on the camera thread (capturePhoto posts its body there), so the shot state lives on one thread;
    // it is volatile only because captureBusy() may be asked from another one.
    @Volatile
    private var photoCallback: ((jpeg: ByteArray?) -> Unit)? = null

    private var flash: CameraFlash = CameraFlash.OFF
    private var previewStarted = false
    private var cameraFacing: CameraFacing = CameraFacing.BACK
    private var focusLocked = false

    private var requestedPreviewSize: CameraSize? = null
    private var requestedPhotoSize: CameraSize? = null

    // Exposure compensation index (EV = index * step) the app asked for. It is kept across preview restarts and
    // clamped to the open camera's range whenever it is applied, so it can be set before the camera has opened.
    private var exposureCompensation = 0

    // Camera extensions. `requestedExtension` is what the app asked for; an extension session is only built when the
    // open camera advertises it and its sizes fit the viewfinder. In every other case the regular session above runs.
    private var requestedExtension: CameraExtension? = null

    // The surface the running preview draws to, kept so the preview can be restarted with the requested extension
    // once the lens calibration is done (no extension session is built before that).
    private var previewSurfaceTexture: SurfaceTexture? = null
    private var extensionCharacteristics: CameraExtensionCharacteristics? = null

    @Volatile
    private var extensionSession: CameraExtensionSession? = null

    @Volatile
    private var extensionImageReader: ImageReader? = null

    // The request keys the active extension session accepts. Extension sessions reject keys outside this set.
    private var extensionRequestKeys: Set<CaptureRequest.Key<*>> = emptySet()

    // The extension preview request, kept so a changed setting (exposure compensation) can be re-sent.
    private var extensionPreviewBuilder: CaptureRequest.Builder? = null

    // Bumped whenever a preview session starts or is torn down, so a late callback of an old session can tell.
    @Volatile
    private var sessionGeneration = 0

    private val cameraExecutor = Executor { command -> cameraHandler.post(command) }

    // Watches the metering of the running preview to tell a very dark scene from the rest. The edge sharpening of
    // stills follows it automatically (see applyNoiseAndEdge).
    private val lowLightDetector = LowLightDetector(
            enterIso = VERY_LOW_LIGHT_ENTER_ISO,
            exitIso = VERY_LOW_LIGHT_EXIT_ISO,
            enterExposureNs = VERY_LOW_LIGHT_ENTER_EXPOSURE_NS,
            exitExposureNs = VERY_LOW_LIGHT_EXIT_EXPOSURE_NS)

    // The binned readout of the open camera (see BinnedStream): sizes are limited to it.
    private var binnedStream: BinnedStream = BinnedStream.UNKNOWN

    // The lens stops of the open camera (see ZoomStops) and the ratio the app asked for. The ratio is kept across
    // preview restarts and is resolved to the closest stop whenever it is applied, so the camera is only ever sent a
    // stop and never a cropped ratio.
    private var zoomStops: ZoomStops = ZoomStops.SINGLE
    private var zoomRatio = ZoomStops.MAIN_RATIO

    // The physical lens that last reported itself active; only used to log a lens change.
    private var lastActivePhysicalId: String? = null

    // What each physical lens reports about itself (see LensProfile), read once when the camera opens from the lens's
    // own characteristics, and the same facts put together per zoom stop for the app (see LensInfo).
    private var openCameraId: String? = null
    private var lensProfiles: Map<String, LensProfile> = emptyMap()
    private var ownLensProfile: LensProfile? = null
    private var lensInfo: List<LensInfo> = emptyList()

    // Latency (see LatencyTracker): time to first frame, shutter lag, and the pre-capture timeout learned from how the
    // camera answers. What is learned is kept per camera between launches.
    private val latency = LatencyTracker()
    private val latencyPrefs: SharedPreferences =
            context.applicationContext.getSharedPreferences(LATENCY_PREFS, Context.MODE_PRIVATE)
    private var previewRequestedAt = 0L
    private var precaptureStartedAt = 0L
    private var precaptureSawSearching = false

    // The throwaway still that warms up the JPEG pipeline (see JpegWarmup). A shot pressed while it runs waits for it.
    private val jpegWarmup = JpegWarmup()
    private var framesSinceSession = 0
    private var warmupAnnounce = false
    @Volatile
    private var deferredShot = false
    private val warmupWatchdog = Runnable { onWarmupTimeout() }

    // A change of lens that needs another JPEG size, held back while a shot is in progress.
    private var pendingPhotoResize = false

    // Lens switch hysteresis: after a lens is calibrated going up, the ratio at which the camera moves back down from
    // it is measured too (see LensHysteresisProbe). Runs inside the first-launch calibration.
    private val hysteresisQueue = ArrayDeque<Int>()
    private var hysteresisProbe: LensHysteresisProbe? = null
    private var hysteresisIndex = -1

    // Extension probing: every extension is started on every lens once, and what worked is remembered per device
    // build in [probePrefs]. It runs inside the first-launch calibration, with the app blocked, because an extension
    // session replaces the regular preview session while it runs.
    private val probePrefs: SharedPreferences =
            context.applicationContext.getSharedPreferences(EXTENSION_PROBE_PREFS, Context.MODE_PRIVATE)
    private var probePlan: ExtensionProbePlan? = null

    @Volatile
    private var probing = false
    private var probeCombo: ExtensionProbePlan.Combo? = null
    private var probeAttempt = 0
    private var probeGeneration = 0
    private var probeSession: CameraExtensionSession? = null
    private var closingProbeSession: CameraExtensionSession? = null
    private var probeReader: ImageReader? = null
    private var probeSurface: Surface? = null
    private var probeNextStep: (() -> Unit)? = null
    private val probeTimeout = Runnable { onProbeTimeout() }
    private val probeCloseTimeout = Runnable { runProbeNextStep() }
    private val probeBudgetTimeout = Runnable { stopProbing("out of time") }

    // Turns the autofocus of single frames into one steady "too close" state for the app.
    private val tooCloseDetector = TooCloseDetector()

    // Lens calibration (see LensCalibration). The first time a camera is opened on a device, every lens stop is
    // checked while the first preview runs: the switch ratio of each lens is searched for and then remembered per
    // camera and lens in [calibrationPrefs]. The app keeps its controls blocked meanwhile (onCalibrationChanged).
    private val calibrationPrefs: SharedPreferences =
            context.applicationContext.getSharedPreferences(CALIBRATION_PREFS, Context.MODE_PRIVATE)
    private var calibrationCameraId: String? = null
    private var calibrating = false
    private val calibrationQueue = ArrayDeque<Int>()
    private var calibratingIndex = -1
    private var calibration: LensCalibration? = null
    private var zoomRatioUpper = ZoomStops.MAIN_RATIO
    private val calibrationTimeout = Runnable { finishCalibration("timed out") }

    // When an extension was requested during the calibration, the app stays blocked until the extension preview shows
    // its first frame, so the swap from the regular preview is never seen.
    private var releaseAfterPreview = false
    private val releaseTimeout = Runnable { releaseCalibrationCover() }

    // Low light still assist (see LowLightAssist). It decides which frame of a short burst is kept; it never changes
    // what a frame contains and it never makes a shot wait for the phone to be steady.
    // True while the photo being taken uses the assist. Decided once, when the shutter is pressed.
    @Volatile
    private var assistedShot = false

    // The burst of the assisted shot in progress, null when there is none.
    @Volatile
    private var burst: Burst? = null

    @Synchronized
    override fun open(facing: CameraFacing) {
        cameraFacing = facing
        val cameraId = cameraManager.getCameraId(facing)
                ?: throw IllegalStateException("This device has no $facing camera")
        Log.i("Camera2", "Opening the $facing camera (id $cameraId)")
        val cameraCharacteristics = cameraManager.getCameraCharacteristics(cameraId)
        openCameraId = cameraId
        latency.restore(latencyPrefs.getString(cameraId, null))
        latency.onOpenStart(SystemClock.uptimeMillis())
        val binnedStream = cameraCharacteristics.getBinnedStream()
        // Only the back camera has lenses to move between; the front camera stays at its single stop.
        val estimatedStops = if (facing == CameraFacing.BACK) {
            cameraManager.getZoomStops(cameraId, cameraCharacteristics)
        } else {
            ZoomStops.SINGLE
        }
        // Every lens is read from its own characteristics (OIS, flash, closest focus, sensor, binned readout). This
        // needs no frames. A camera that is not a logical multi-camera has no physical lenses: its own profile is used.
        lensProfiles = if (facing == CameraFacing.BACK) cameraManager.getLensProfiles(cameraCharacteristics) else emptyMap()
        ownLensProfile = cameraCharacteristics.toLensProfile(cameraId)
        // Extensions are optional: a camera without any, or an OEM extension service that does not answer, just
        // leaves this empty and the regular session is used. The query is timed because it asks a vendor service.
        val extensionQueryStart = SystemClock.uptimeMillis()
        val extensionCharacteristics = cameraManager.getExtensionCharacteristicsOrNull(cameraId)
        val extensions: Array<CameraExtension> =
                extensionCharacteristics?.getUsableExtensions() ?: emptyArray<CameraExtension>()
        Log.i("Camera2", "Extension query for the $facing camera took ${SystemClock.uptimeMillis() - extensionQueryStart} ms")
        val zoomStops = prepareCalibration(cameraId, estimatedStops, cameraCharacteristics, extensions)
        cameraManager.whenDeviceAvailable(cameraId, cameraHandler) {
            openDevice(cameraId, facing, cameraCharacteristics, binnedStream, zoomStops, extensionCharacteristics, extensions)
        }
    }

    private fun openDevice(cameraId: String,
                           facing: CameraFacing,
                           cameraCharacteristics: CameraCharacteristics,
                           binnedStream: BinnedStream,
                           zoomStops: ZoomStops,
                           extensionCharacteristics: CameraExtensionCharacteristics?,
                           extensions: Array<CameraExtension>) {
        try {
            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(cameraDevice: CameraDevice) {
                    this@Camera2.binnedStream = binnedStream
                    this@Camera2.zoomStops = zoomStops
                    lastActivePhysicalId = null
                    this@Camera2.cameraDevice = cameraDevice
                    this@Camera2.cameraCharacteristics = cameraCharacteristics
                    this@Camera2.extensionCharacteristics = extensionCharacteristics
                    val cameraAttributes = Attributes(cameraCharacteristics, facing, extensions, binnedStream, zoomStops,
                            buildLensInfo(cameraCharacteristics))
                    this@Camera2.cameraAttributes = cameraAttributes
                    lensInfo = cameraAttributes.lenses
                    logLensInfo()
                    Log.i("Camera2", "The $facing camera is open")
                    // Before the camera is reported open, so the app blocks its controls before its first frame.
                    onCalibrationChanged(calibrating)
                    if (calibrating) cameraHandler.postDelayed(calibrationTimeout, CALIBRATION_TIMEOUT_MILLIS)
                    onCameraOpened(cameraAttributes)
                }

                override fun onDisconnected(cameraDevice: CameraDevice) {
                    Log.w("Camera2", "The $facing camera was disconnected")
                    cameraDevice.close()
                    this@Camera2.cameraDevice = null
                    this@Camera2.captureSession = null
                    this@Camera2.extensionSession = null
                    onCameraClosed()
                }

                override fun onError(cameraDevice: CameraDevice, error: Int) {
                    Log.e("Camera2", "The $facing camera reported error $error")
                    cameraDevice.close()
                    this@Camera2.cameraDevice = null
                    this@Camera2.captureSession = null
                    this@Camera2.extensionSession = null
                    onCameraError()
                }
            }, cameraHandler)
        } catch (e: Exception) {
            // Thrown on the camera thread, where nobody would see it: report it instead of waiting for ever.
            Log.e("Camera2", "Could not open the $facing camera", e)
            onCameraError()
        }
    }

    @Synchronized
    override fun release() {
        sessionGeneration++
        failShotOnCameraThread("The camera was released")
        cancelBurst()
        cancelProbing()
        resetWarmup()
        saveLatency()
        assistedShot = false
        lowLightDetector.reset()
        tooCloseDetector.reset()
        closeExtensionSession()
        cameraDevice?.close()
        cameraDevice = null
        captureSession?.close()
        captureSession = null
        cameraAttributes = null
        cameraCharacteristics = null
        extensionCharacteristics = null
        binnedStream = BinnedStream.UNKNOWN
        zoomStops = ZoomStops.SINGLE
        lastActivePhysicalId = null
        cameraHandler.removeCallbacks(calibrationTimeout)
        cameraHandler.removeCallbacks(releaseTimeout)
        if (calibrating || releaseAfterPreview) onCalibrationChanged(false)
        releaseAfterPreview = false
        calibrating = false
        calibration = null
        calibrationQueue.clear()
        calibratingIndex = -1
        calibrationCameraId = null
        hysteresisProbe = null
        hysteresisQueue.clear()
        hysteresisIndex = -1
        probePlan = null
        pendingPhotoResize = false
        lensProfiles = emptyMap()
        ownLensProfile = null
        lensInfo = emptyList()
        openCameraId = null
        previewSurfaceTexture = null
        closeRawReader()
        rawExecutor?.shutdown()
        rawExecutor = null
        rawDisabled = false
        meteredExposureNs = 0L
        meteredIso = 0
        tapRegion = null
        faceRegion = null
        lastCropRegion = null
        tapGeneration++
        tapLocked = false
        faceDetectionOn = false
        faceMissingFrames = 0
        imageReader?.close()
        imageReader = null
        previewStarted = false
        focusLocked = false
        onCameraClosed()
    }

    @Synchronized
    override fun setPreviewOrientation(degrees: Int) {
    }

    @Synchronized
    override fun setPreviewSize(size: CameraSize) {
        requestedPreviewSize = size
    }

    @Synchronized
    override fun startPreview(surfaceTexture: SurfaceTexture) {
        val cameraDevice = cameraDevice
        val imageReader = imageReader
        if (cameraDevice != null && imageReader != null) {
            // Every new session reports its own first frame through onPreviewStarted. The flag is otherwise only
            // cleared by stopPreview / release, so a second startPreview on a running preview (for instance a
            // resume that was queued twice while the camera opened) would never report, and the caller would wait
            // for it until its timeout and then call a working preview failed.
            previewStarted = false
            previewRequestedAt = SystemClock.uptimeMillis()
            previewSurfaceTexture = surfaceTexture
            val surface = Surface(surfaceTexture)
            // Extensions stay off while the lenses are calibrated: their sessions do not report the active lens.
            val extension = if (calibrating) null else requestedExtension
            if (extension != null &&
                    startExtensionPreview(cameraDevice, surfaceTexture, surface, extension)) {
                return
            }

            startRegularPreview(cameraDevice, surfaceTexture, surface, imageReader)
        } else {
            throw CameraNotReadyException("No open camera or photo size to start a preview with")
        }
    }

    /**
     * Starts the regular preview session. [attempt] 0 is the configuration the app asked for. When the camera
     * refuses it (see [retryRegularPreview]) smaller ones are tried, and if all are refused the app is told through
     * [onPreviewError] rather than being left waiting for a first frame that will never come.
     */
    private fun startRegularPreview(cameraDevice: CameraDevice,
                                    surfaceTexture: SurfaceTexture,
                                    surface: Surface,
                                    imageReader: ImageReader,
                                    attempt: Int = 0) {
        val generation = ++sessionGeneration
        resetWarmup()
        val retry = { retryRegularPreview(cameraDevice, surfaceTexture, surface, attempt, generation) }
        try {
            val rawReader = ensureRawReader()
            cameraDevice.getCaptureSession(surface, imageReader, cameraHandler, rawReader, onFailed = retry) { captureSession ->
                if (captureSession != null) {
                    if (generation != sessionGeneration) {
                        // The preview was stopped (or restarted) while this session was being configured.
                        closeQuietly(captureSession)
                    } else {
                        try {
                            this.captureSession = captureSession
                            val previewRequestBuilder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                            previewRequestBuilder.addTarget(surface)
                            applyContinuousAf(previewRequestBuilder)
                            previewRequestBuilder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                            applyStabilization(previewRequestBuilder)
                            applyExposureCompensation(previewRequestBuilder)
                            applyZoom(previewRequestBuilder)
                            applyFaceDetection(previewRequestBuilder)
                            applyMeteringRegions(previewRequestBuilder)

                            captureSession.setRepeatingRequest(previewRequestBuilder.build(), captureCallback, cameraHandler)
                            this.previewRequestBuilder = previewRequestBuilder
                        } catch (e: Exception) {
                            Log.e("Camera2", "Could not start the preview", e)
                            onPreviewError()
                        }
                    }
                }
            }
        } catch (e: Exception) {
            // createCaptureSession can also refuse a configuration straight away.
            Log.e("Camera2", "Could not configure the capture session", e)
            retry()
        }
    }

    /**
     * The camera refused the session. A preview and a JPEG stream at their full sizes are only guaranteed on the
     * most capable cameras, so try smaller ones, in this order: (1) a preview of at most 1080p, (2) that and a JPEG
     * of at most 8 MP. Each keeps the aspect ratio. A step that changes nothing is skipped; when none is left the
     * app is told the preview failed.
     */
    private fun retryRegularPreview(cameraDevice: CameraDevice,
                                    surfaceTexture: SurfaceTexture,
                                    surface: Surface,
                                    attempt: Int,
                                    generation: Int) {
        if (generation != sessionGeneration) return // stopped or released in the meantime
        if (rawReader != null) {
            // The RAW stream is the likeliest thing a camera refuses next to preview and JPEG: drop it first.
            Log.w("Camera2", "The session was refused with a RAW stream, retrying without RAW")
            rawDisabled = true
            closeRawReader()
            val reader = imageReader
            if (reader != null) {
                startRegularPreview(cameraDevice, surfaceTexture, surface, reader, attempt)
                return
            }
        }
        val attributes = cameraAttributes
        val currentPreview = requestedPreviewSize
        val currentPhoto = requestedPhotoSize
        try {
            if (attributes != null && currentPreview != null && currentPhoto != null) {
                // Explicitly non-null, so the loop can change them without losing the null check.
                var previewSize: CameraSize = currentPreview
                var photoSize: CameraSize = currentPhoto
                for (step in attempt + 1..LAST_SESSION_ATTEMPT) {
                    val smaller: CameraSize? = if (step == 1) {
                        SizeFallback.preview(attributes.previewSizes.toList(), previewSize)
                    } else {
                        SizeFallback.photo(attributes.photoSizes.toList(), photoSize, previewSize)
                    }
                    if (smaller == null) continue

                    if (step == 1) previewSize = smaller else photoSize = smaller
                    Log.w("Camera2", "Retrying the session (step $step) with preview=$previewSize photo=$photoSize")
                    requestedPreviewSize = previewSize
                    surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
                    if (step == 2) setPhotoSize(photoSize)
                    val reader = imageReader ?: break
                    startRegularPreview(cameraDevice, surfaceTexture, surface, reader, step)
                    return
                }
            }
        } catch (e: Exception) {
            Log.e("Camera2", "Could not retry the session", e)
        }

        Log.e("Camera2", "The camera refused every session configuration it was offered")
        onPreviewError()
    }

    private fun closeQuietly(session: CameraCaptureSession) {
        try {
            session.close()
        } catch (e: Exception) {
        }
    }

    /**
     * Continuous autofocus, only where the camera lists it. A fixed-focus camera (usually the front one) lists no
     * autofocus modes beyond OFF, and asking it for one is a request its camera HAL need not accept.
     */
    private fun applyContinuousAf(builder: CaptureRequest.Builder) {
        val modes = cameraCharacteristics?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        if (modes != null && modes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }
    }

    /**
     * Starts a preview with an extension session. This is its own code path: the session is configured through
     * [CameraDevice.createExtensionSession] with its own JPEG reader, only keys the extension advertises are set on
     * its requests, and there is no AF-lock / pre-capture state machine (the extension runs its own pipeline).
     *
     * Returns false, having changed nothing, when the extension cannot be used so the caller starts the regular
     * session instead. Returns true once configuration has begun; it finishes asynchronously, and if it fails the
     * regular session is started from [fallBackToRegularPreview].
     */
    private fun startExtensionPreview(cameraDevice: CameraDevice,
                                      surfaceTexture: SurfaceTexture,
                                      surface: Surface,
                                      extension: CameraExtension): Boolean {
        val characteristics = extensionCharacteristics ?: return false
        val previewTarget = requestedPreviewSize ?: return false
        val photoTarget = requestedPhotoSize ?: return false
        if (cameraAttributes?.extensions?.contains(extension) != true) return false

        val platformId = extension.toPlatformId()
        val plan = planExtensionSession(characteristics, platformId, previewTarget, photoTarget) ?: return false
        val previewSize = plan.previewSize
        val photoSize = plan.photoSize
        val requestKeys = plan.requestKeys
        val generation = ++sessionGeneration
        val reader = ImageReader.newInstance(photoSize.width, photoSize.height, ImageFormat.JPEG, 2)
        reader.setOnImageAvailableListener({ deliverExtensionPhoto(it) }, cameraHandler)

        val stateCallback = object : CameraExtensionSession.StateCallback() {
            override fun onConfigured(session: CameraExtensionSession) {
                if (generation != sessionGeneration) {
                    // The preview was stopped (or the camera released) while the session was being configured.
                    closeQuietly(session)
                    return
                }

                extensionSession = session
                try {
                    val previewBuilder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                    previewBuilder.addTarget(surface)
                    previewBuilder.setIfSupported(requestKeys, CaptureRequest.CONTROL_AF_MODE,
                            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    applyStabilization(previewBuilder, requestKeys)
                    applyExposureCompensation(previewBuilder, requestKeys)
                    applyMeteringRegions(previewBuilder, requestKeys)
                    applyZoom(previewBuilder, requestKeys)
                    session.setRepeatingRequest(previewBuilder.build(), cameraExecutor, extensionCaptureCallback)
                    extensionPreviewBuilder = previewBuilder
                } catch (e: Exception) {
                    extensionSession = null
                    extensionImageReader = null
                    extensionPreviewBuilder = null
                    closeQuietly(session)
                    fallBackToRegularPreview(cameraDevice, surfaceTexture, surface, generation)
                }
            }

            override fun onConfigureFailed(session: CameraExtensionSession) {
                reader.close()
                fallBackToRegularPreview(cameraDevice, surfaceTexture, surface, generation)
            }

            override fun onClosed(session: CameraExtensionSession) {
                reader.close()
                if (extensionSession === session) {
                    extensionSession = null
                    extensionImageReader = null
                    extensionPreviewBuilder = null
                }
            }
        }

        // The viewfinder buffers must match one of the sizes the extension offers.
        surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
        extensionRequestKeys = requestKeys
        extensionImageReader = reader
        try {
            cameraDevice.createExtensionSession(ExtensionSessionConfiguration(
                    platformId,
                    listOf(OutputConfiguration(surface), OutputConfiguration(reader.surface)),
                    cameraExecutor,
                    stateCallback))
        } catch (e: Exception) {
            reader.close()
            extensionImageReader = null
            surfaceTexture.setDefaultBufferSize(previewTarget.width, previewTarget.height)
            return false
        }

        return true
    }

    private class ExtensionPlan(val previewSize: CameraSize,
                                val photoSize: CameraSize,
                                val requestKeys: Set<CaptureRequest.Key<*>>)

    /** The sizes and request keys for an extension session, or null if the extension cannot be used here. */
    private fun planExtensionSession(characteristics: CameraExtensionCharacteristics,
                                     platformId: Int,
                                     previewTarget: CameraSize,
                                     photoTarget: CameraSize): ExtensionPlan? {
        return try {
            // Extension sessions are held to the binned readout as well: an extension that also offers full-resolution
            // JPEG sizes must not be given one of them.
            val sizes = pickExtensionSizes(
                    binnedStream.limit(characteristics.getExtensionPreviewSizes(platformId)),
                    binnedStream.limit(characteristics.getExtensionPhotoSizes(platformId)),
                    previewTarget,
                    photoTarget) ?: return null
            ExtensionPlan(sizes.first, sizes.second, characteristics.getExtensionRequestKeys(platformId))
        } catch (e: Exception) {
            null
        }
    }

    /** Restarts the preview with the regular session after an extension session failed to start. */
    private fun fallBackToRegularPreview(cameraDevice: CameraDevice,
                                         surfaceTexture: SurfaceTexture,
                                         surface: Surface,
                                         generation: Int) {
        if (generation != sessionGeneration) return // stopped or released in the meantime
        val imageReader = imageReader ?: return

        extensionSession = null
        extensionImageReader = null
        extensionPreviewBuilder = null
        requestedPreviewSize?.let { surfaceTexture.setDefaultBufferSize(it.width, it.height) }
        try {
            startRegularPreview(cameraDevice, surfaceTexture, surface, imageReader)
        } catch (e: Exception) {
            Log.e("Camera2", "Could not fall back to the regular session", e)
            onPreviewError()
        }
    }

    private fun closeExtensionSession() {
        val extensionSession = extensionSession
        this.extensionSession = null
        this.extensionImageReader = null
        this.extensionPreviewBuilder = null
        if (extensionSession != null) {
            closeQuietly(extensionSession)
        }
    }

    private fun closeQuietly(session: CameraExtensionSession) {
        try {
            session.close()
        } catch (e: Exception) {
        }
    }

    @Synchronized
    override fun stopPreview() {
        sessionGeneration++
        failShotOnCameraThread("The preview was stopped")
        cancelBurst()
        cancelProbing()
        resetWarmup()
        tooCloseDetector.reset()

        val captureSession = captureSession
        this.captureSession = null
        if (captureSession != null) {
            try {
                captureSession.stopRepeating()
                captureSession.abortCaptures()
                captureSession.close()
            } catch (e: Exception) {
            } finally {
                onPreviewStopped()
            }
        }

        val extensionSession = extensionSession
        if (extensionSession != null) {
            try {
                extensionSession.stopRepeating()
            } catch (e: Exception) {
            } finally {
                closeExtensionSession()
                onPreviewStopped()
            }
        }
        previewStarted = false
    }

    @Synchronized
    override fun setFlash(flash: CameraFlash) {
        this.flash = flash
    }

    @Synchronized
    override fun setPhotoSize(size: CameraSize) {
        requestedPhotoSize = size
        // The size asked for is the app's target; the reader gets the size the lens in use can deliver natively.
        installPhotoReader(effectivePhotoSize(size))
        // The photo size each lens takes follows the target, so the app is told when that changed what it was given.
        val characteristics = cameraCharacteristics
        if (characteristics != null && cameraAttributes != null && buildLensInfo(characteristics) != lensInfo) {
            publishLensInfo()
        }
    }

    /**
     * The JPEG size to take on the lens in use for the app's [target]: the target itself when the lens's own binned
     * readout holds it, otherwise the largest size of the same ratio that it does (see [LensPhotoSize]). Unchanged for
     * a camera whose lenses are the same size, which is the usual case.
     */
    private fun effectivePhotoSize(target: CameraSize): CameraSize {
        val sizes = cameraAttributes?.photoSizes ?: return target
        val lens = currentLensProfile() ?: return target
        if (!PER_LENS_PHOTO_SIZE) return target
        return LensPhotoSize.pick(sizes.toList(), target, lens.binned)
    }

    /** Makes [size] the size of the JPEG reader. The body of what [setPhotoSize] always did. */
    private fun installPhotoReader(size: CameraSize) {
        val previous = imageReader
        if (previous != null && previous.width == size.width && previous.height == size.height) {
            // Every preview start asks for the size again. Keep the reader instead of leaking a new one each time,
            // but drop any JPEG still waiting in it: a fresh reader started empty, and a stale photo must not be
            // handed to the next shot.
            try {
                while (true) {
                    (previous.acquireLatestImage() ?: break).close()
                }
            } catch (e: Exception) {
                Log.w("Camera2", "Could not drain the photo reader", e)
            }
            return
        }

        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2)
        // Does nothing outside a burst: a single shot is still collected by the preview callback.
        reader.setOnImageAvailableListener({ onStillImageAvailable(it) }, cameraHandler)
        this.imageReader = reader
        // A different size replaces the reader. Close the old one (its buffers are native memory the garbage
        // collector does not see); the session that used it is replaced by the preview start that follows.
        previous?.close()
    }

    @Synchronized
    override fun setExtension(extension: CameraExtension?) {
        requestedExtension = extension
    }

    @Synchronized
    override fun setExposureCompensation(index: Int) {
        exposureCompensation = index

        // Re-send the running preview request so the viewfinder follows the change straight away. Later photos pick
        // the value up when their own request is built.
        val previewRequestBuilder = previewRequestBuilder
        val captureSession = captureSession
        if (previewRequestBuilder != null && captureSession != null) {
            try {
                applyExposureCompensation(previewRequestBuilder)
                captureSession.setRepeatingRequest(previewRequestBuilder.build(), captureCallback, cameraHandler)
            } catch (e: Exception) {
                Log.e("Camera2", "Could not apply exposure compensation", e)
            }
        }

        val extensionSession = extensionSession
        val extensionPreviewBuilder = extensionPreviewBuilder
        if (extensionSession != null && extensionPreviewBuilder != null) {
            try {
                applyExposureCompensation(extensionPreviewBuilder, extensionRequestKeys)
                extensionSession.setRepeatingRequest(extensionPreviewBuilder.build(), cameraExecutor, extensionCaptureCallback)
            } catch (e: Exception) {
                Log.e("Camera2", "Could not apply exposure compensation to the extension preview", e)
            }
        }
    }

    /** The requested exposure compensation index, limited to what the open camera accepts. */
    private fun currentExposureCompensation(): Int {
        val range = cameraAttributes?.exposureCompensationRange ?: return 0
        return exposureCompensation.coerceIn(range.first, range.last)
    }

    /**
     * Sets exposure compensation on [builder]. Nothing is set when the camera has no compensation range, or, for an
     * extension session, when [supportedKeys] does not list the key (extension sessions reject keys outside it).
     */
    private fun applyExposureCompensation(builder: CaptureRequest.Builder,
                                          supportedKeys: Set<CaptureRequest.Key<*>>? = null) {
        val range = cameraAttributes?.exposureCompensationRange ?: return
        if (range.first == range.last) return
        if (supportedKeys != null && !supportedKeys.contains(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION)) return
        builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, currentExposureCompensation())
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Touch to focus and faces
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * Sets [CaptureRequest.CONTROL_AF_REGIONS] and [CaptureRequest.CONTROL_AE_REGIONS] on [builder] to the tapped point
     * or else the largest face, so the camera focuses AND meters exposure there (a bright screen in a dark room is
     * exposed for itself, not for the room). Cleared (the camera's own default) when there is neither. A region is only
     * set when the camera accepts one and, for an extension session, lists the key in [supportedKeys].
     */
    private fun applyMeteringRegions(builder: CaptureRequest.Builder, supportedKeys: Set<CaptureRequest.Key<*>>? = null) {
        val characteristics = cameraCharacteristics ?: return
        val region = tapRegion ?: faceRegion
        val regions: Array<MeteringRectangle>? = if (region != null) arrayOf(region) else null
        val maxAf = characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
        val maxAe = characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        if (maxAf > 0 && (supportedKeys == null || supportedKeys.contains(CaptureRequest.CONTROL_AF_REGIONS))) {
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, regions)
        }
        if (maxAe > 0 && (supportedKeys == null || supportedKeys.contains(CaptureRequest.CONTROL_AE_REGIONS))) {
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, regions)
        }
    }

    /** Face detection on the preview, where the camera offers it; the faces come back in every result. */
    private fun applyFaceDetection(builder: CaptureRequest.Builder) {
        faceDetectionOn = false
        val characteristics = cameraCharacteristics ?: return
        val modes = characteristics.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES) ?: return
        val maxFaces = characteristics.get(CameraCharacteristics.STATISTICS_INFO_MAX_FACE_COUNT) ?: 0
        if (maxFaces <= 0 || !modes.contains(CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE)) return
        builder.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE)
        faceDetectionOn = true
    }

    private fun supportsContinuousAf(): Boolean {
        val modes = cameraCharacteristics?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        return modes != null && modes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
    }

    /** A square region of the visible image around ([nx], [ny]), both 0..1, as active-array pixels. */
    private fun regionAt(nx: Float, ny: Float): MeteringRectangle? {
        val active = cameraCharacteristics?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        val shown = lastCropRegion ?: active
        val side = (TAP_REGION_FRACTION * minOf(shown.width(), shown.height())).toInt().coerceAtLeast(2)
        val cx = shown.left + (nx.coerceIn(0f, 1f) * shown.width()).toInt()
        val cy = shown.top + (ny.coerceIn(0f, 1f) * shown.height()).toInt()
        val rect = Rect(cx - side / 2, cy - side / 2, cx + side / 2, cy + side / 2)
        if (!rect.intersect(active)) return null
        return MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX)
    }

    override fun setFocusPoint(x: Float, y: Float) {
        cameraHandler.post { startTapFocus(x, y) }
    }

    override fun clearFocusPoint() {
        cameraHandler.post { dropTapRegion() }
    }

    /**
     * Touch to focus: the camera focuses on the tapped point and meters exposure for it (until [dropTapRegion]). The
     * autofocus lock the tap asks for is let go after [TAP_FOCUS_LOCK_MILLIS], and the region after
     * [TAP_REGION_HOLD_MILLIS]. A shot never waits for any of this. Camera thread only.
     */
    private fun startTapFocus(x: Float, y: Float) {
        if (calibrating || probing || captureBusy()) return
        val region = regionAt(x, y) ?: return
        tapRegion = region
        val generation = ++tapGeneration

        val builder = previewRequestBuilder
        val session = captureSession
        if (extensionSession == null && builder != null && session != null) {
            try {
                applyMeteringRegions(builder)
                if (supportsContinuousAf()) {
                    builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                    tapLocked = true
                    try {
                        session.capture(builder.build(), captureCallback, cameraHandler)
                    } finally {
                        builder.set(CaptureRequest.CONTROL_AF_TRIGGER, null)
                    }
                }
                session.setRepeatingRequest(builder.build(), captureCallback, cameraHandler)
            } catch (e: Exception) {
                Log.e("Camera2", "Could not focus on the tapped point", e)
            }
        } else {
            sendMeteringRegions(cancelLock = false)
        }

        cameraHandler.postDelayed({ if (generation == tapGeneration) releaseTapLock(generation) }, TAP_FOCUS_LOCK_MILLIS)
        cameraHandler.postDelayed({ if (generation == tapGeneration) dropTapRegion() }, TAP_REGION_HOLD_MILLIS)
    }

    /** Lets the lens follow the scene again after a tap, keeping the metered point. */
    private fun releaseTapLock(generation: Int) {
        if (generation != tapGeneration || !tapLocked) return
        if (captureBusy()) {
            cameraHandler.postDelayed({ releaseTapLock(generation) }, TAP_LOCK_RETRY_MILLIS)
            return
        }
        sendMeteringRegions(cancelLock = true)
    }

    /** Back to the camera's own metering: no tapped point (the largest face, if any, takes over). */
    private fun dropTapRegion() {
        tapGeneration++
        if (tapRegion == null && !tapLocked) return
        tapRegion = null
        sendMeteringRegions(cancelLock = true)
    }

    /**
     * Puts the current regions (and, with [cancelLock], the end of the tap's autofocus lock) on the preview request.
     * The builder is always updated; the request is only sent while no shot is in progress, because the shot's own
     * steps send the builder again when they finish.
     */
    private fun sendMeteringRegions(cancelLock: Boolean) {
        val builder = previewRequestBuilder
        val session = captureSession
        try {
            if (extensionSession != null) {
                val extensionBuilder = extensionPreviewBuilder ?: return
                applyMeteringRegions(extensionBuilder, extensionRequestKeys)
                if (!captureBusy()) {
                    extensionSession?.setRepeatingRequest(extensionBuilder.build(), cameraExecutor, extensionCaptureCallback)
                }
                return
            }
            if (builder == null || session == null) return
            applyMeteringRegions(builder)
            if (captureBusy()) return
            if (cancelLock && tapLocked) {
                tapLocked = false
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                try {
                    session.capture(builder.build(), captureCallback, cameraHandler)
                } finally {
                    builder.set(CaptureRequest.CONTROL_AF_TRIGGER, null)
                }
            }
            session.setRepeatingRequest(builder.build(), captureCallback, cameraHandler)
        } catch (e: Exception) {
            Log.e("Camera2", "Could not update the metering point", e)
        }
    }

    /**
     * Follows the largest face: focus and exposure are metered on it, the way a phone camera does, until the user taps
     * somewhere else. The point only moves when the face moved or changed size by a clear margin, at most every
     * [FACE_UPDATE_MILLIS], and is dropped once no face has been seen for [FACE_LOST_FRAMES] frames. A result that
     * carries no face list at all (a partial one) says nothing and is ignored.
     */
    private fun trackFaces(result: CaptureResult) {
        if (!faceDetectionOn || tapRegion != null || extensionSession != null) return
        val faces = result.get(CaptureResult.STATISTICS_FACES) ?: return
        val best = faces.filter { it.score >= FACE_MIN_SCORE }.maxByOrNull { it.bounds.width() * it.bounds.height() }

        if (best == null) {
            if (faceRegion != null && ++faceMissingFrames >= FACE_LOST_FRAMES) {
                faceRegion = null
                faceMissingFrames = 0
                sendMeteringRegions(cancelLock = false)
            }
            return
        }

        faceMissingFrames = 0
        val active = cameraCharacteristics?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        val bounds = Rect(best.bounds)
        if (bounds.width() <= 0 || bounds.height() <= 0 || !bounds.intersect(active)) return

        val old = faceRegion?.rect
        val changed = old == null ||
                abs(bounds.centerX() - old.centerX()) > old.width() * FACE_MOVE_FRACTION ||
                abs(bounds.centerY() - old.centerY()) > old.height() * FACE_MOVE_FRACTION ||
                bounds.width() > old.width() * FACE_SIZE_RATIO || bounds.width() * FACE_SIZE_RATIO < old.width()
        val now = SystemClock.uptimeMillis()
        if (changed && now - lastFaceUpdate >= FACE_UPDATE_MILLIS) {
            lastFaceUpdate = now
            faceRegion = MeteringRectangle(bounds, MeteringRectangle.METERING_WEIGHT_MAX)
            sendMeteringRegions(cancelLock = false)
        }
    }

    @Synchronized
    override fun setZoomStop(ratio: Float) {
        val before = zoomStops.nearest(zoomRatio)
        zoomRatio = ratio
        val lensChanged = zoomStops.nearest(zoomRatio) != before
        if (lensChanged && tooCloseDetector.tooClose) {
            // The hint belongs to the lens it was measured on.
            tooCloseDetector.reset()
            onSubjectTooClose(false, null)
        }
        resendZoom()
        if (lensChanged) remeterExposureForLens()
        resizePhotoForLens()
    }

    /**
     * A lens step changes what the sensor sees, so what auto exposure metered on the previous lens (shutter, ISO and
     * the dark-scene verdict) no longer applies: it is dropped, and auto exposure is told to meter the new view now
     * instead of drifting there. Exposure stays fully automatic (auto exposure on, no lock). Skipped while a shot is
     * in progress, which settles its own exposure (see [runPreCaptureSequence]). Nothing here waits for anything.
     */
    private fun remeterExposureForLens() {
        meteredExposureNs = 0L
        meteredIso = 0
        lowLightDetector.reset()
        // A tapped point or a face belongs to the view of the lens it was set on.
        tapRegion = null
        faceRegion = null
        tapGeneration++
        faceMissingFrames = 0

        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        if (captureBusy() || calibrating) return
        try {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
            applyMeteringRegions(builder)
            builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START)
            if (tapLocked) {
                tapLocked = false
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
            }
            try {
                session.capture(builder.build(), captureCallback, cameraHandler)
            } finally {
                // The triggers are one-shot: they must never stay on the request every later frame is built from.
                builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, null)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, null)
            }
            session.setRepeatingRequest(builder.build(), captureCallback, cameraHandler)
        } catch (e: Exception) {
            Log.e("Camera2", "Could not re-meter the exposure for the new lens", e)
        }
    }

    /**
     * The lens in use may need another JPEG size than the one before (see [effectivePhotoSize]). The reader's size is
     * fixed when the session is configured, so a different size means a new session: the preview stops for a moment, so
     * it only happens when the size really differs, never in the middle of a shot, and never during the calibration.
     */
    private fun resizePhotoForLens() {
        if (!PER_LENS_PHOTO_SIZE || calibrating) return
        val target = requestedPhotoSize ?: return
        val reader = imageReader ?: return
        val wanted = effectivePhotoSize(target)
        if (reader.width == wanted.width && reader.height == wanted.height) {
            pendingPhotoResize = false
            return
        }
        if (extensionSession != null) return // an extension session has its own reader and sizes
        val texture = previewSurfaceTexture
        val device = cameraDevice
        if (captureSession == null || texture == null || device == null) {
            installPhotoReader(wanted) // nothing runs: the next start uses it
            publishLensInfo()
            return
        }
        if (captureBusy()) {
            pendingPhotoResize = true
            return
        }
        pendingPhotoResize = false
        Log.i("Camera2", "Photo size ${reader.width}x${reader.height} becomes ${wanted.width}x${wanted.height} for the lens at ${zoomStops.nearest(zoomRatio)}x")
        sessionGeneration++
        val old = captureSession
        captureSession = null
        if (old != null) {
            try {
                old.stopRepeating()
                old.abortCaptures()
                old.close()
            } catch (e: Exception) {
            }
        }
        installPhotoReader(wanted)
        publishLensInfo()
        try {
            startPreview(texture)
        } catch (e: Exception) {
            Log.e("Camera2", "Could not restart the preview for the new photo size", e)
            onPreviewError()
        }
    }

    /** True while a shot, or the warm-up still ahead of one, is in progress. */
    private fun captureBusy(): Boolean =
            captureState != STATE_PREVIEW || burst != null || photoCallback != null || jpegWarmup.isRunning || deferredShot

    /**
     * Re-sends the running preview request so the viewfinder moves to the lens straight away. Later photos pick the
     * stop up when their own request is built.
     */
    private fun resendZoom() {
        val previewRequestBuilder = previewRequestBuilder
        val captureSession = captureSession
        if (previewRequestBuilder != null && captureSession != null) {
            try {
                applyZoom(previewRequestBuilder)
                // The lens may have changed, and with it whether there is optical stabilisation to ask for.
                applyStabilization(previewRequestBuilder)
                captureSession.setRepeatingRequest(previewRequestBuilder.build(), captureCallback, cameraHandler)
            } catch (e: Exception) {
                Log.e("Camera2", "Could not apply the zoom stop", e)
            }
        }

        val extensionSession = extensionSession
        val extensionPreviewBuilder = extensionPreviewBuilder
        if (extensionSession != null && extensionPreviewBuilder != null) {
            try {
                applyZoom(extensionPreviewBuilder, extensionRequestKeys)
                applyStabilization(extensionPreviewBuilder, extensionRequestKeys)
                extensionSession.setRepeatingRequest(extensionPreviewBuilder.build(), cameraExecutor, extensionCaptureCallback)
            } catch (e: Exception) {
                Log.e("Camera2", "Could not apply the zoom stop to the extension preview", e)
            }
        }
    }

    /**
     * Sets the zoom ratio on [builder] to the stop closest to the requested ratio. While the telephoto is being
     * calibrated, that stop is requested at the ratio being tried. Nothing is set when the camera has a single lens
     * (its default ratio is already 1x), or, for an extension session, when [supportedKeys] does not list the key
     * (extension sessions reject keys outside it).
     */
    private fun applyZoom(builder: CaptureRequest.Builder, supportedKeys: Set<CaptureRequest.Key<*>>? = null) {
        if (!zoomStops.hasChoice) return
        if (supportedKeys != null && !supportedKeys.contains(CaptureRequest.CONTROL_ZOOM_RATIO)) return
        builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, requestedRatio())
    }

    /** The ratio to send: the closest stop, or the ratio being tried while a lens is calibrated. */
    private fun requestedRatio(): Float =
            hysteresisProbe?.candidate ?: calibration?.candidate ?: zoomStops.nearest(zoomRatio)

    /**
     * Decides which lens stops still need calibrating for this camera. Remembered ratios are applied to the stops
     * right away; the rest are queued and calibrated once the preview runs, before the app unblocks its controls.
     * A lens that was tried and could not be calibrated is remembered as the negative of its estimate, so that it is
     * not tried again at every launch (it is tried again if the estimate changes).
     */
    private fun prepareCalibration(cameraId: String,
                                   stops: ZoomStops,
                                   characteristics: CameraCharacteristics,
                                   extensions: Array<CameraExtension>): ZoomStops {
        cameraHandler.removeCallbacks(calibrationTimeout)
        cameraHandler.removeCallbacks(releaseTimeout)
        cancelProbing()
        releaseAfterPreview = false
        calibration = null
        calibrationQueue.clear()
        hysteresisProbe = null
        hysteresisQueue.clear()
        hysteresisIndex = -1
        calibratingIndex = -1
        calibrating = false
        calibrationCameraId = cameraId
        zoomRatioUpper = characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.upper
                ?: ZoomStops.MAIN_RATIO

        var result = stops
        if (stops.hasChoice) {
            for (index in stops.ratios.indices) {
                val physicalId = stops.physicalIds.getOrNull(index) ?: continue
                val saved = calibrationPrefs.getFloat(calibrationKey(cameraId, stops, index), 0f)
                val estimate = stops.ratios[index]
                when {
                    saved > 0f && saved <= zoomRatioUpper -> {
                        if (saved != estimate) Log.i("Camera2", "Lens $index remembered at ${saved}x (estimated ${estimate}x)")
                        result = result.withRatio(index, saved)
                    }
                    saved < 0f && -saved == estimate -> Unit // tried before, the estimate stays
                    else -> calibrationQueue.add(index)
                }

                // The ratio at which the camera moves back down from this lens is measured after its ratio is final.
                if (index > 0) {
                    val up = result.ratios[index]
                    val savedDown = calibrationPrefs.getFloat(downKey(cameraId, physicalId), 0f)
                    val upIsFinal = !calibrationQueue.contains(index)
                    when {
                        upIsFinal && savedDown > 0f && savedDown <= up + RATIO_EPSILON ->
                            result = result.withDownRatio(index, savedDown)
                        upIsFinal && savedDown < 0f && -savedDown == up -> Unit // tried before, no hysteresis assumed
                        else -> hysteresisQueue.add(index)
                    }
                }
            }
        }
        probePlan = planExtensionProbes(cameraId, result, extensions)
        calibrating = calibrationQueue.isNotEmpty() || hysteresisQueue.isNotEmpty() || probePlan?.hasNext == true
        return result
    }

    private fun downKey(cameraId: String, physicalId: String) = "$cameraId/$physicalId/down"

    private fun calibrationKey(cameraId: String, stops: ZoomStops, index: Int) =
            "$cameraId/${stops.physicalIds[index]}"

    /** Feeds one preview result to the lens calibration, if one is running. */
    private fun stepCalibration(result: CaptureResult) {
        if (!calibrating || probing) return
        val lowering = hysteresisProbe
        if (lowering != null) {
            stepHysteresis(lowering, result)
            return
        }
        val current = calibration
        if (current == null) {
            startNextCalibration()
            return
        }
        val active = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
        val applied = result.get(CaptureResult.CONTROL_ZOOM_RATIO)
        when (val step = current.onResult(active, applied)) {
            is LensCalibration.Step.Wait -> Unit
            is LensCalibration.Step.Raise -> {
                Log.i("Camera2", "Lens $calibratingIndex not active yet, trying ${step.ratio}x")
                resendZoom()
            }
            is LensCalibration.Step.Found -> {
                Log.i("Camera2", "Lens $calibratingIndex active at ${step.ratio}x")
                storeCalibration(step.ratio)
                zoomStops = zoomStops.withRatio(calibratingIndex, step.ratio)
                startNextCalibration()
            }
            is LensCalibration.Step.GiveUp -> {
                // The camera does not say which lens is active, or never switched within the limit: the estimate
                // stays. If the camera never reports its active lens, the other lenses cannot be checked either.
                Log.w("Camera2", "Lens $calibratingIndex could not be calibrated, ${current.estimate}x stays")
                storeCalibration(-current.estimate)
                startNextCalibration()
            }
        }
    }

    private fun storeCalibration(value: Float) {
        val cameraId = calibrationCameraId ?: return
        calibrationPrefs.edit().putFloat(calibrationKey(cameraId, zoomStops, calibratingIndex), value).apply()
    }

    /** Moves on to the next queued lens, or finishes when there is none left. */
    private fun startNextCalibration() {
        val index = calibrationQueue.removeFirstOrNull()
        if (index == null) {
            startNextHysteresis()
            return
        }
        val physicalId = zoomStops.physicalIds.getOrNull(index)
        if (physicalId == null) {
            startNextCalibration()
            return
        }
        val estimate = zoomStops.ratios[index]
        // Lenses at or below 1x have an exact ratio: they are only checked, never moved.
        val limit = if (estimate > ZoomStops.MAIN_RATIO) {
            minOf(zoomRatioUpper, estimate + LensCalibration.MAX_SPAN)
        } else {
            estimate
        }
        Log.i("Camera2", "Calibrating lens $index from ${estimate}x up to ${limit}x")
        calibratingIndex = index
        calibration = LensCalibration(estimate, physicalId, limit)
        resendZoom()
    }

    /** Moves on to the next lens whose switch-down ratio is still to be measured, or finishes when there is none left. */
    private fun startNextHysteresis() {
        val index = hysteresisQueue.removeFirstOrNull()
        if (index == null) {
            finishCalibration("done")
            return
        }
        val physicalId = zoomStops.physicalIds.getOrNull(index)
        if (physicalId == null || index == 0) {
            startNextHysteresis()
            return
        }
        val start = zoomStops.ratios[index]
        // Never below the lens under it, and never further than a real hysteresis can be (this bounds the time).
        val floor = maxOf(zoomStops.ratios[index - 1] + ZoomStops.RATIO_STEP, start - LensHysteresisProbe.MAX_SPAN)
        if (floor >= start) {
            storeDown(index, start)
            startNextHysteresis()
            return
        }
        Log.i("Camera2", "Measuring where lens $index switches down from ${start}x (not below ${floor}x)")
        hysteresisIndex = index
        hysteresisProbe = LensHysteresisProbe(start, physicalId, floor)
        resendZoom()
    }

    /** Feeds one preview result to the switch-down measurement. */
    private fun stepHysteresis(probe: LensHysteresisProbe, result: CaptureResult) {
        val active = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
        val applied = result.get(CaptureResult.CONTROL_ZOOM_RATIO)
        val index = hysteresisIndex
        when (val step = probe.onResult(active, applied)) {
            is LensHysteresisProbe.Step.Wait -> Unit
            is LensHysteresisProbe.Step.Lower -> resendZoom()
            is LensHysteresisProbe.Step.Found -> {
                val up = zoomStops.ratios.getOrElse(index) { step.ratio }
                val limit = if (step.reachedFloor) " (at least, the search stopped there)" else ""
                Log.i("Camera2", "Lens $index switches up at ${up}x and down at ${step.ratio}x$limit: " +
                        "hysteresis ${"%.1f".format((up - step.ratio).coerceAtLeast(0f))}x")
                storeDown(index, step.ratio)
                zoomStops = zoomStops.withDownRatio(index, step.ratio)
                hysteresisProbe = null
                startNextHysteresis()
            }
            is LensHysteresisProbe.Step.GiveUp -> {
                Log.w("Camera2", "Switch-down ratio of lens $index could not be measured")
                storeDown(index, -probe.startRatio)
                hysteresisProbe = null
                startNextHysteresis()
            }
        }
    }

    private fun storeDown(index: Int, value: Float) {
        val cameraId = calibrationCameraId ?: return
        val physicalId = zoomStops.physicalIds.getOrNull(index) ?: return
        calibrationPrefs.edit().putFloat(downKey(cameraId, physicalId), value).apply()
    }

    private fun finishCalibration(reason: String) {
        if (!calibrating || probing) return
        Log.i("Camera2", "Lens calibration $reason: ${zoomStops.ratios} (down ${zoomStops.downRatios})")
        cameraHandler.removeCallbacks(calibrationTimeout)
        calibration = null
        hysteresisProbe = null
        calibratingIndex = -1
        hysteresisIndex = -1
        calibrationQueue.clear()
        hysteresisQueue.clear()
        // The ratio goes back to the stop the app asked for; the calibration candidate no longer applies.
        resendZoom()
        onZoomStopsChanged(zoomStops.ratios.toFloatArray())
        publishLensInfo()
        if (startExtensionProbes()) return // the app stays blocked until the probing is over
        completeCalibration(restartPreview = false)
    }

    /**
     * The end of everything done behind the first-launch cover. [restartPreview] is set when the regular preview
     * session was taken down (by the extension probing), so a new one has to be started.
     */
    private fun completeCalibration(restartPreview: Boolean) {
        calibrating = false
        if ((restartPreview || requestedExtension != null) && previewSurfaceTexture != null && cameraDevice != null) {
            // The app stays blocked until the next preview shows its first frame (or the timeout passes).
            releaseAfterPreview = true
            cameraHandler.postDelayed(releaseTimeout, EXTENSION_SWAP_TIMEOUT_MILLIS)
            restartPreview()
        } else {
            onCalibrationChanged(false)
        }
    }

    /** Lets the app use its controls again once the preview that follows the calibration is running. */
    private fun releaseCalibrationCover() {
        if (!releaseAfterPreview) return
        releaseAfterPreview = false
        cameraHandler.removeCallbacks(releaseTimeout)
        onCalibrationChanged(false)
    }

    /**
     * Starts the preview again once the calibration is done: with the extension that was requested meanwhile, if there
     * is one, and otherwise the regular session (after the extension probing took it down).
     */
    private fun restartPreview() {
        cameraHandler.post {
            val texture = previewSurfaceTexture
            if (texture != null && !calibrating && cameraDevice != null) {
                try {
                    startPreview(texture)
                } catch (e: Exception) {
                    Log.e("Camera2", "Could not start the preview after the calibration", e)
                    releaseCalibrationCover()
                }
            } else {
                releaseCalibrationCover()
            }
        }
    }

    /** Logs the physical lens the camera reports as active, when it changes: shows whether a stop reached its lens. */
    private fun logActiveLens(result: CaptureResult) {
        val active = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID) ?: return
        if (active != lastActivePhysicalId) {
            lastActivePhysicalId = active
            Log.i("Camera2", "Active lens $active at zoom ${zoomStops.nearest(zoomRatio)}x " +
                    "(the stop expects ${zoomStops.physicalIdOf(zoomRatio)}) " +
                    "ois=${result.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE)}")
        }
    }

    /**
     * Takes a photo. The work is posted to the camera thread, which is where the capture callbacks run, so the shot
     * state ([photoCallback], [deferredShot], [burst], [captureState]) is only ever touched from one thread. [callback]
     * is called once on that thread: with the JPEG, or with null as soon as the shot is known to have failed.
     */
    override fun capturePhoto(callback: (jpeg: ByteArray?) -> Unit) {
        cameraHandler.post { beginShot(callback) }
    }

    /** Camera thread only. The body of [capturePhoto]. */
    private fun beginShot(callback: (jpeg: ByteArray?) -> Unit) {
        // A shot still waiting is replaced by this one: it is told so, instead of being left to wait for ever.
        val replaced = photoCallback
        photoCallback = callback
        if (replaced != null) {
            Log.w("Camera2", "A new shot replaced one that had not finished")
            replaced(null)
        }
        currentShotId = nextShotId
        currentShotOrientation = nextShotOrientation
        latency.onShutterPressed(SystemClock.uptimeMillis())
        cancelBurst()
        if (jpegWarmup.isRunning) {
            // A still queued behind the warm-up one would arrive behind its JPEG: start when the warm-up is done.
            deferredShot = true
            return
        }
        startShot()
    }

    /**
     * Ends the shot in progress as a failure and tells the app at once, so it does not sit out its own timeout with
     * the shutter disabled. Does nothing when no shot is waiting, so every failure path can call it. Camera thread
     * only (see [failShotOnCameraThread] for the callers that are not).
     */
    private fun failShot(reason: String) {
        val callback = photoCallback ?: return
        photoCallback = null
        cancelBurst()
        deferredShot = false
        captureState = STATE_PREVIEW
        Log.w("Camera2", "The shot failed: $reason")
        callback(null)
    }

    /** [failShot] for [release], [stopPreview] and the like, which run on the app's thread. */
    private fun failShotOnCameraThread(reason: String) {
        cameraHandler.post { failShot(reason) }
    }

    /** Starts the shot the app asked for with [capturePhoto], once nothing is in its way. */
    private fun startShot() {
        deferredShot = false
        assistedShot = LowLightAssist.shouldAssist(
                veryLowLight = lowLightDetector.isLowLight,
                flashOn = effectiveFlash() == CameraFlash.ON,
                extensionActive = extensionSession != null,
                rearCamera = cameraFacing == CameraFacing.BACK)

        if (extensionSession != null) {
            captureExtensionStill()
        } else if (cameraFacing == CameraFacing.BACK) {
            // No wait for focus: continuous autofocus keeps running and the shot takes the focus it has. Only the
            // exposure is settled first (see runPreCaptureSequence).
            runPreCaptureSequence()
        } else {
            captureStillPicture()
        }
    }

    private fun runPreCaptureSequence() {
        val previewRequestBuilder = previewRequestBuilder
        val captureSession = captureSession
        if (previewRequestBuilder == null || captureSession == null) {
            unlockFocus()
            failShot("The preview stopped before the pre-capture")
            return
        }
        // This also runs from the capture callback, where an exception would end the camera thread: it fails the
        // shot instead.
        try {
            // The torch is set BEFORE the trigger so the pre-capture meters under the light the still will have.
            previewRequestBuilder.set(CaptureRequest.FLASH_MODE, when (effectiveFlash()) {
                CameraFlash.ON -> CaptureRequest.FLASH_MODE_TORCH
                else -> CaptureRequest.FLASH_MODE_OFF
            })
            previewRequestBuilder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START)
            captureState = STATE_WAITING_PRECAPTURE
            precaptureStartedAt = SystemClock.uptimeMillis()
            precaptureSawSearching = false
            latency.onPrecaptureTriggered(precaptureStartedAt)
            try {
                captureSession.capture(previewRequestBuilder.build(), captureCallback, cameraHandler)
            } finally {
                previewRequestBuilder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, null)
            }
            captureSession.setRepeatingRequest(previewRequestBuilder.build(), captureCallback, cameraHandler)
        } catch (e: Exception) {
            Log.e("Camera2", "Pre-capture failed", e)
            unlockFocus()
            failShot("The pre-capture could not run")
        }
    }

    /** Fires the still once: moving out of the waiting states stops later frames from firing it again. */
    private fun takeStill() {
        captureState = STATE_PICTURE_TAKEN
        captureStillPicture()
    }

    private fun captureStillPicture() {
        val captureSession = captureSession
        val cameraDevice = cameraDevice
        val imageReader = imageReader
        if (captureSession == null || cameraDevice == null || imageReader == null) {
            unlockFocus()
            failShot("The camera closed before the still was taken")
            return
        }

        // Also reached from the capture callback, where an exception would end the camera thread: it fails the shot.
        try {
            val captureBuilder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            captureBuilder.addTarget(imageReader.surface)
            applyContinuousAf(captureBuilder)
            captureBuilder.set(CaptureRequest.FLASH_MODE, when (effectiveFlash()) {
                CameraFlash.ON -> CaptureRequest.FLASH_MODE_SINGLE
                else -> CaptureRequest.FLASH_MODE_OFF
            })
            applyStillQuality(captureBuilder)
            applyExposureCompensation(captureBuilder)
            applyMeteringRegions(captureBuilder)
            applyZoom(captureBuilder)
            if (applyHandheldShutterCap(captureBuilder)) applyHighIsoNoiseReduction(captureBuilder)
            attachRawTarget(captureBuilder)

            if (assistedShot) {
                // The same request a single shot sends, fired up to LowLightAssist.BURST_FRAMES times.
                startBurst(captureSession, captureBuilder)
                return
            }

            val delay = when (effectiveFlash()) {
                CameraFlash.ON -> 75L
                else -> 0L
            }

            cameraHandler.postDelayed({
                try {
                    latency.onStillFired(SystemClock.uptimeMillis())
                    captureSession.capture(captureBuilder.build(), object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                            latency.onStillResult(SystemClock.uptimeMillis())
                            logStillResult(result)
                            onRawResult(result)
                            unlockFocus()
                        }

                        // A failed still must release the focus lock too, or the lock outlives the capture. No JPEG
                        // will follow it, so the shot fails now.
                        override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                            clearPendingRaw()
                            unlockFocus()
                            failShot("The camera failed the still (reason ${failure.reason})")
                        }
                    }, cameraHandler)
                } catch (e: Exception) {
                    Log.e("Camera2", "Still capture failed", e)
                    unlockFocus()
                    failShot("The still could not be sent to the camera")
                }
            }, delay)
        } catch (e: Exception) {
            Log.e("Camera2", "Could not set up the still capture", e)
            unlockFocus()
            failShot("The still request could not be built")
        }
    }

    /** The frames of one assisted shot. Its counters are only changed on the camera thread. */
    private class Burst(val session: CameraCaptureSession, val builder: CaptureRequest.Builder) {
        val jpegs = ArrayList<ByteArray>()
        var startedAt = 0L
        var requested = 0
        var completed = 0
        var failed = 0
        var watchdog: Runnable? = null
    }

    /**
     * Assisted still, in two steps, neither of which changes the pixels of a frame or waits for anything:
     *  1. fire the still request [LowLightAssist.BURST_FRAMES] times, one after the other, so each JPEG is collected
     *     before the next frame is fired;
     *  2. keep the sharpest frame (see [BurstFramePicker]) and hand over its JPEG bytes as they are.
     * If a frame never arrives the frames in hand are used, and if none arrive the photo is taken the way a single
     * shot is, so the assist cannot cost the photo.
     */
    private fun startBurst(session: CameraCaptureSession, builder: CaptureRequest.Builder) {
        val burst = Burst(session, builder)
        this.burst = burst
        burst.startedAt = SystemClock.uptimeMillis()
        fireBurstFrame(burst)
    }

    private fun fireBurstFrame(burst: Burst) {
        if (this.burst !== burst) return

        burst.requested++
        armBurstWatchdog(burst)
        latency.onStillFired(SystemClock.uptimeMillis())
        try {
            burst.session.capture(burst.builder.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    latency.onStillResult(SystemClock.uptimeMillis())
                    logStillResult(result)
                    burst.completed++
                    advanceBurst(burst)
                }

                override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                    burst.failed++
                    advanceBurst(burst)
                }
            }, cameraHandler)
        } catch (e: Exception) {
            Log.e("Camera2", "Burst frame could not be fired", e)
            burst.failed++
            finishBurst(burst)
        }
    }

    /** Collects the JPEG of a burst frame. Outside a burst nothing is done: the preview callback collects it. */
    private fun onStillImageAvailable(reader: ImageReader) {
        if (jpegWarmup.expectsImage) {
            // The first JPEG after the warm-up still was requested is the warm-up's: it is dropped, never kept.
            val image = reader.acquireNextImage()
            if (image != null) {
                image.close()
                jpegWarmup.onImage(SystemClock.uptimeMillis())
                afterWarmupStep()
            }
            return
        }
        val burst = burst ?: return
        val image = reader.acquireNextImage() ?: return
        try {
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            burst.jpegs.add(bytes)
        } finally {
            image.close()
        }
        advanceBurst(burst)
    }

    /** Fires the next frame once the current one is fully in (result and JPEG), or finishes the burst. */
    private fun advanceBurst(burst: Burst) {
        if (this.burst !== burst) return
        if (burst.completed + burst.failed < burst.requested) return
        if (burst.jpegs.size + burst.failed < burst.requested) return

        val timeLeft = LowLightAssist.BURST_TIMEOUT_MILLIS - (SystemClock.uptimeMillis() - burst.startedAt)
        if (burst.failed == 0 &&
                burst.requested < LowLightAssist.BURST_FRAMES &&
                timeLeft > LowLightAssist.FRAME_TIMEOUT_MILLIS) {
            fireBurstFrame(burst)
        } else {
            finishBurst(burst)
        }
    }

    /** Gives the camera [LowLightAssist.FRAME_TIMEOUT_MILLIS] for the frame just fired, within the whole budget. */
    private fun armBurstWatchdog(burst: Burst) {
        burst.watchdog?.let { cameraHandler.removeCallbacks(it) }
        val timeLeft = LowLightAssist.BURST_TIMEOUT_MILLIS - (SystemClock.uptimeMillis() - burst.startedAt)
        val wait = minOf(LowLightAssist.FRAME_TIMEOUT_MILLIS, timeLeft).coerceAtLeast(0L)
        val watchdog = Runnable { finishBurst(burst) }
        burst.watchdog = watchdog
        cameraHandler.postDelayed(watchdog, wait)
    }

    private fun finishBurst(burst: Burst) {
        if (this.burst !== burst) return
        this.burst = null
        burst.watchdog?.let { cameraHandler.removeCallbacks(it) }

        if (burst.jpegs.isEmpty()) {
            // Nothing arrived. Take the photo the way a single shot does rather than lose it.
            Log.w("Camera2", "Burst delivered no frame, falling back to a single still")
            assistedShot = false
            captureStillPicture()
            return
        }

        val best = pickBestJpeg(burst.jpegs)
        unlockFocus()
        deliverPhoto(best)
    }

    /** The JPEG to keep. The bytes are returned exactly as the camera produced them. */
    private fun pickBestJpeg(jpegs: List<ByteArray>): ByteArray {
        if (jpegs.size == 1) return jpegs[0]

        val stats = jpegs.map { JpegFrameStats.measure(it) ?: FrameStats(-1.0, -1.0) }
        val index = BurstFramePicker.pickBest(stats).coerceIn(0, jpegs.size - 1)
        Log.i("Camera2", "Burst: ${jpegs.size} frames, sharpness=${stats.map { "%.4f".format(it.sharpness) }} " +
                "luma=${stats.map { "%.1f".format(it.meanLuma) }} kept=$index")
        return jpegs[index]
    }

    /** Drops a burst in progress, for a new shot, a stopped preview or a released camera. */
    private fun cancelBurst() {
        val burst = burst ?: return
        this.burst = null
        burst.watchdog?.let { cameraHandler.removeCallbacks(it) }
    }

    /**
     * Still-quality keys for the regular session. Every processing mode is only set when the camera advertises it,
     * since an unsupported value can make the HAL reject the request. Extension sessions do not take these keys
     * (see [captureExtensionStill]).
     */
    private fun applyStillQuality(builder: CaptureRequest.Builder) {
        builder.set(CaptureRequest.CONTROL_CAPTURE_INTENT, CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE)
        builder.set(CaptureRequest.JPEG_QUALITY, STILL_JPEG_QUALITY)
        applyStabilization(builder)

        val characteristics = cameraCharacteristics ?: return
        applyNoiseAndEdge(builder, characteristics)
        setHighQuality(builder, characteristics, CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES,
                CaptureRequest.HOT_PIXEL_MODE, CaptureRequest.HOT_PIXEL_MODE_HIGH_QUALITY)
        // Shading, aberration and tonemap are left to the camera's own still template, so the photo keeps the look
        // the camera tuned for the viewfinder instead of ours.
        if (characteristics.supportsZsl()) {
            // ZSL answers a still with an older preview-pipeline frame: no full-quality noise reduction and an
            // exposure that was never metered for the photo. It also cannot carry a flash. Quality wins here, so it
            // stays off unless STILL_USE_ZSL is switched on.
            builder.set(CaptureRequest.CONTROL_ENABLE_ZSL, STILL_USE_ZSL && effectiveFlash() != CameraFlash.ON)
        }
    }

    private fun setHighQuality(builder: CaptureRequest.Builder,
                               characteristics: CameraCharacteristics,
                               available: CameraCharacteristics.Key<IntArray>,
                               key: CaptureRequest.Key<Int>,
                               mode: Int) {
        if (characteristics.supportsMode(available, mode)) {
            builder.set(key, mode)
        }
    }

    /**
     * Steady shot, always on. Optical image stabilisation is off unless the app asks for it, and many phones leave it
     * off for third-party camera apps; without it a handheld photo in ordinary indoor light comes out smeared. It is
     * set on the preview too, so the lens is already stabilised when the shutter is pressed.
     *
     * OIS only. Electronic (video) stabilisation is deliberately not a fallback: it crops the field of view of the
     * preview, and a still does not get the same crop, so the viewfinder framing would not match the photo.
     *
     * It is asked for per lens. A logical camera describes the lens it opens on, so its own flag can say no for a lens
     * that has OIS (or yes for one that has not). The lens in use is read from its own characteristics (see
     * [LensProfile]); with [OIS_FROM_PHYSICAL_LENS] on, a lens with OIS gets it even where the logical camera does not
     * list it, as long as the camera accepts the key at all. The request is made again whenever the lens changes, and
     * cleared for a lens without OIS. `adb logcat -s Camera2` shows the `ois=` the camera actually applied.
     *
     * [supportedKeys] is set for extension sessions, which reject keys outside the set they advertise.
     */
    private fun applyStabilization(builder: CaptureRequest.Builder,
                                   supportedKeys: Set<CaptureRequest.Key<*>>? = null) {
        val characteristics = cameraCharacteristics ?: return
        // Electronic stabilisation crops and shifts the frame, which fights the lens: keep it off.
        if ((supportedKeys == null || supportedKeys.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE)) &&
                characteristics.supportsMode(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES,
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)) {
            builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        }
        if (supportedKeys != null && !supportedKeys.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE)) return
        if (wantsOpticalStabilization(characteristics)) {
            builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
        } else {
            builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, null)
        }
    }

    /** Whether the lens in use should be asked for optical stabilisation. */
    private fun wantsOpticalStabilization(characteristics: CameraCharacteristics): Boolean {
        val logical = characteristics.supportsOpticalStabilization()
        if (!OIS_FROM_PHYSICAL_LENS) return logical
        return LensInfoBuilder.stabilisationAt(currentLensProfile(), logical, characteristics.acceptsOpticalStabilizationKey())
    }

    /**
     * Noise reduction against sharpness. Both fight each other: strong noise reduction smooths away fine detail
     * (the waxy look), and strong edge enhancement sharpens the noise too. Noise reduction follows
     * [STILL_NOISE_REDUCTION_ORDER] (high quality first, as the viewfinder gets frame averaging a still does not), and the
     * automatic part is the edge enhancement:
     *  - Bright scene (low ISO, short exposure): high quality edge enhancement for the most detail.
     *  - Dark scene (see [lowLightDetector]): the lighter edge enhancement, so it does not bring the remaining
     *    noise back out.
     * Each mode is only set when the camera lists it, falling back to the nearest one it does. FAST edge needs very
     * low light (see the VERY_LOW_LIGHT constants), not just a dim room.
     */
    private fun applyNoiseAndEdge(builder: CaptureRequest.Builder, characteristics: CameraCharacteristics) {
        // With the automatic tuning off, stills use the fixed baseline: high quality edge in every scene.
        val dark = STILL_AUTO_TUNING && lowLightDetector.isLowLight

        val noiseMode = characteristics.firstSupportedMode(
                CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES, *STILL_NOISE_REDUCTION_ORDER)
        if (noiseMode != null) builder.set(CaptureRequest.NOISE_REDUCTION_MODE, noiseMode)

        val edgeMode = if (dark) {
            characteristics.firstSupportedMode(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES,
                    CaptureRequest.EDGE_MODE_FAST, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
        } else {
            characteristics.firstSupportedMode(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES,
                    CaptureRequest.EDGE_MODE_HIGH_QUALITY, CaptureRequest.EDGE_MODE_FAST)
        }
        if (edgeMode != null) builder.set(CaptureRequest.EDGE_MODE, edgeMode)
    }

    /** Feeds the metering of one preview frame to [lowLightDetector]. */
    private fun trackLowLight(result: CaptureResult) {
        val exposure = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
        val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
        if (exposure != null && iso != null) {
            // Some cameras add gain after the RAW readout (a percentage, 100 = none): it counts as ISO here.
            val boost = result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: POST_RAW_BOOST_NONE
            meteredExposureNs = exposure
            meteredIso = (iso.toLong() * boost / POST_RAW_BOOST_NONE).toInt()
        }
        lowLightDetector.update(
                result.get(CaptureResult.SENSOR_SENSITIVITY),
                result.get(CaptureResult.SENSOR_EXPOSURE_TIME))
    }

    /**
     * Caps the shutter of a handheld still at [ExposureCap.HANDHELD_SHUTTER_CAP_NS] and raises the ISO to keep the
     * brightness the preview metered (see [ExposureCap]). Returns true when it applied. Auto exposure is switched off for that one request only;
     * the exposure compensation the user set is already inside the metered values. Not used for a flash shot (the
     * flash needs auto exposure), for the low light assist (it has its own long-exposure handling), or on a camera
     * without manual sensor control. `adb logcat -s Camera2` shows the `Shutter cap:` line when it applied.
     */
    private fun applyHandheldShutterCap(builder: CaptureRequest.Builder): Boolean {
        if (!ExposureCap.ENABLED || assistedShot || effectiveFlash() == CameraFlash.ON) return false
        val characteristics = cameraCharacteristics ?: return false
        if (!characteristics.supportsManualSensor()) return false
        val isoRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: return false
        val exposureRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: return false
        val plan = ExposureCap.plan(meteredExposureNs, meteredIso, ExposureCap.HANDHELD_SHUTTER_CAP_NS,
                isoRange.lower, isoRange.upper, exposureRange.lower, exposureRange.upper) ?: return false

        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
        builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, plan.exposureNs)
        builder.set(CaptureRequest.SENSOR_SENSITIVITY, plan.iso)
        Log.i("Camera2", "Shutter cap: metered ${meteredExposureNs / NANOS_PER_MILLI}ms iso $meteredIso -> " +
                "${plan.exposureNs / NANOS_PER_MILLI}ms iso ${plan.iso}")
        return true
    }

    /**
     * The shutter cap raised the ISO, so the still is grainier than auto exposure would have made it: noise
     * reduction goes back to high quality for this shot, where the grain costs more than the smeared texture.
     */
    private fun applyHighIsoNoiseReduction(builder: CaptureRequest.Builder) {
        val characteristics = cameraCharacteristics ?: return
        val mode = characteristics.firstSupportedMode(
                CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
                CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY, CaptureRequest.NOISE_REDUCTION_MODE_FAST) ?: return
        builder.set(CaptureRequest.NOISE_REDUCTION_MODE, mode)
    }

    /** The RAW reader of this camera, created once, or null when RAW is off, refused or not offered by the camera. */
    private fun ensureRawReader(): ImageReader? {
        if (!RawCapture.ENABLED || rawDisabled) return null
        rawReader?.let { return it }
        // Like every other stream, RAW stays on the binned readout (see BinnedStream).
        val size = binnedStream.limit(cameraCharacteristics?.getRawSizes() ?: return null)
                .maxByOrNull { it.area() } ?: return null
        return try {
            val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.RAW_SENSOR, 2)
            reader.setOnImageAvailableListener({ onRawImageAvailable(it) }, cameraHandler)
            rawReader = reader
            reader
        } catch (e: Exception) {
            Log.w("Camera2", "Could not create the RAW reader", e)
            rawDisabled = true
            null
        }
    }

    private fun closeRawReader() {
        clearPendingRaw()
        rawReader?.close()
        rawReader = null
    }

    private fun clearPendingRaw() {
        rawShotPending = false
        pendingRawResult = null
        pendingRawImage?.close()
        pendingRawImage = null
    }

    /** Adds the RAW stream to a single still. A burst takes none: it would be several RAW frames for one photo. */
    private fun attachRawTarget(builder: CaptureRequest.Builder) {
        clearPendingRaw()
        val reader = rawReader ?: return
        if (assistedShot || extensionSession != null) return
        builder.addTarget(reader.surface)
        pendingRawShotId = currentShotId
        pendingRawOrientation = currentShotOrientation
        rawShotPending = true
    }

    private fun onRawImageAvailable(reader: ImageReader) {
        val image = try {
            reader.acquireNextImage()
        } catch (e: Exception) {
            Log.w("Camera2", "Could not read the RAW frame", e)
            null
        } ?: return
        if (!rawShotPending) {
            image.close()
            return
        }
        pendingRawImage?.close()
        pendingRawImage = image
        finishRawIfReady()
    }

    private fun onRawResult(result: TotalCaptureResult) {
        if (!rawShotPending) return
        pendingRawResult = result
        finishRawIfReady()
    }

    /** Once the RAW frame and the result of its capture are both in, writes the DNG off the camera thread. */
    private fun finishRawIfReady() {
        val image = pendingRawImage ?: return
        val result = pendingRawResult ?: return
        pendingRawImage = null
        pendingRawResult = null
        rawShotPending = false
        val characteristics = cameraCharacteristics
        if (characteristics == null) {
            image.close()
            return
        }
        val orientation = RawCapture.exifOrientation(pendingRawOrientation)
        val shotId = pendingRawShotId
        val executor = rawExecutor ?: Executors.newSingleThreadExecutor().also { rawExecutor = it }
        executor.execute {
            try {
                // Sized up front: growing a buffer by doubling would hold several copies of a 25 MB file at once.
                val stream = ByteArrayOutputStream(image.width * image.height * RAW_BYTES_PER_PIXEL + DNG_HEADER_SLACK_BYTES)
                val dng = DngCreator(characteristics, result)
                try {
                    dng.setOrientation(orientation)
                    dng.writeImage(stream, image)
                } finally {
                    dng.close()
                }
                onRawPhoto(stream.toByteArray(), shotId)
            } catch (e: Exception) {
                Log.e("Camera2", "Could not write the DNG", e)
            } finally {
                image.close()
            }
        }
    }

    override fun setNextShot(shotId: Long, orientationDegrees: Int) {
        nextShotId = shotId
        nextShotOrientation = orientationDegrees
    }

    /** What the camera actually did for a still, to check against the saved photo's EXIF when a result looks soft. */
    private fun logStillResult(result: TotalCaptureResult) {
        val exposureMs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.div(1_000_000.0)
        Log.i("Camera2", "Still: exposure=${exposureMs}ms iso=${result.get(CaptureResult.SENSOR_SENSITIVITY)} " +
                "ois=${result.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE)} " +
                "nr=${result.get(CaptureResult.NOISE_REDUCTION_MODE)} edge=${result.get(CaptureResult.EDGE_MODE)} " +
                "af=${result.get(CaptureResult.CONTROL_AF_STATE)} focus=${result.get(CaptureResult.LENS_FOCUS_DISTANCE)}")
    }

    /**
     * Still capture in an extension session. The extension picks its own noise reduction, edge, HDR / night
     * processing and focus handling, so the quality keys above are not used. Only keys the session advertises are
     * set, and the finished JPEG arrives through [extensionImageReader] (see [deliverExtensionPhoto]).
     */
    private fun captureExtensionStill() {
        val session = extensionSession
        val cameraDevice = cameraDevice
        val reader = extensionImageReader
        if (session == null || cameraDevice == null || reader == null) {
            failShot("The extension session is not running")
            return
        }
        val keys = extensionRequestKeys
        try {
            val builder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            builder.addTarget(reader.surface)
            builder.setIfSupported(keys, CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            builder.setIfSupported(keys, CaptureRequest.FLASH_MODE, when (effectiveFlash()) {
                CameraFlash.ON -> CaptureRequest.FLASH_MODE_SINGLE
                else -> CaptureRequest.FLASH_MODE_OFF
            })
            builder.setIfSupported(keys, CaptureRequest.JPEG_QUALITY, STILL_JPEG_QUALITY)
            applyStabilization(builder, keys)
            applyExposureCompensation(builder, keys)
            applyMeteringRegions(builder, keys)
            applyZoom(builder, keys)
            session.capture(builder.build(), cameraExecutor, extensionCaptureCallback)
        } catch (e: Exception) {
            Log.e("Camera2", "Extension still capture failed", e)
            failShot("The extension still could not be taken")
        }
    }

    private fun deliverExtensionPhoto(reader: ImageReader) {
        val image = reader.acquireNextImage() ?: return
        try {
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            deliverPhoto(bytes)
        } finally {
            image.close()
        }
    }

    /** Ends the shot's pre-capture state and puts the preview request back to plain continuous autofocus. */
    private fun unlockFocus() {
        val previewRequestBuilder = previewRequestBuilder
        val captureSession = captureSession
        captureState = STATE_PREVIEW
        if (previewRequestBuilder == null || captureSession == null) return

        try {
            previewRequestBuilder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            captureSession.setRepeatingRequest(previewRequestBuilder.build(), captureCallback, cameraHandler)
        } catch (e: Exception) {
            Log.e("Camera2", "Could not restore the preview request", e)
        }
    }

    @Volatile
    private var captureState: Int = STATE_PREVIEW

    /** Reports autofocus transitions: "focused" is a passive (continuous AF) or locked focus. */
    private fun reportFocus(result: CaptureResult) {
        val afState = result.get(CaptureResult.CONTROL_AF_STATE)
        val focused = afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED
        if (focused != focusLocked) {
            focusLocked = focused
            onFocusChanged(focused)
        }
    }


    // ---------------------------------------------------------------------------------------------------------------
    // Per-lens facts
    // ---------------------------------------------------------------------------------------------------------------

    /** The profile of the lens the requested stop is on, or of the camera itself when it has no physical lenses. */
    private fun currentLensProfile(): LensProfile? {
        val id = zoomStops.physicalIdOf(zoomRatio)
        return if (id == null) ownLensProfile else lensProfiles[id]
    }

    /** Everything known per zoom stop, put together for the app. */
    private fun buildLensInfo(characteristics: CameraCharacteristics): List<LensInfo> {
        return LensInfoBuilder.build(
                stops = zoomStops,
                profiles = lensProfiles,
                ownProfile = ownLensProfile,
                logicalFlash = characteristics.hasFlashUnit(),
                logicalStabilisation = characteristics.supportsOpticalStabilization(),
                stabilisationFromLens = OIS_FROM_PHYSICAL_LENS && characteristics.acceptsOpticalStabilizationKey(),
                photoSize = { lens -> photoSizeFor(lens) },
                extensionStatus = { index -> probePlan?.statusOf(index) ?: emptyMap() })
    }

    /** The JPEG size taken on [lens]: the app's target, limited to what the lens's own binned readout holds. */
    private fun photoSizeFor(lens: LensProfile?): CameraSize? {
        val target = requestedPhotoSize ?: return null
        val sizes = cameraAttributes?.photoSizes ?: return target
        if (!PER_LENS_PHOTO_SIZE || lens == null) return target
        return LensPhotoSize.pick(sizes.toList(), target, lens.binned)
    }

    /** Builds the per-lens information again (a calibration, a probe or a photo size changed it) and tells the app. */
    private fun publishLensInfo() {
        val characteristics = cameraCharacteristics ?: return
        lensInfo = buildLensInfo(characteristics)
        logLensInfo()
        onLensInfoChanged(lensInfo)
    }

    private fun logLensInfo() {
        for (lens in lensInfo) {
            val closest = lens.closestFocusMetres?.let { "%.2f m".format(it) } ?: "fixed focus"
            val photo = lens.photoSize?.let { "${it.width}x${it.height}" } ?: "-"
            Log.i("Camera2", "Lens ${lens.physicalId ?: "main"} at ${lens.zoomRatio}x: focal ${lens.focalLengthMm} mm, " +
                    "field ${lens.fieldOfView()}, ois ${lens.opticalStabilisation}, flash ${lens.flash}, closest focus $closest, " +
                    "photo $photo, switches down at ${lens.switchDownRatio}x, extensions ${lens.extensions}")
        }
    }

    /**
     * The flash to use for a shot. The app's choice, except on a lens that cannot use the flash (see
     * [LensInfoBuilder.flashPerLens]): there it is off, so a shot never asks for a flash the lens will not fire.
     */
    private fun effectiveFlash(): CameraFlash =
            if (flash == CameraFlash.ON && !flashUsableAtLens()) CameraFlash.OFF else flash

    private fun flashUsableAtLens(): Boolean {
        val index = zoomStops.ratios.indexOf(zoomStops.nearest(zoomRatio))
        return lensInfo.getOrNull(index)?.flash != false
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Closest focus
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * Feeds one finished preview frame to the "too close" detector. The lens that is active (from the result, or the
     * one the stop expects) is the one whose closest focus counts: autofocus that gives up while that lens is at the
     * close end of its range means the subject is nearer than it can focus.
     */
    private fun trackCloseFocus(result: CaptureResult) {
        if (calibrating) return // the lens is being moved about, and the frames say nothing about the scene
        val afState = result.get(CaptureResult.CONTROL_AF_STATE)
        val unfocused = afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED ||
                afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
        val activeId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID) ?: zoomStops.physicalIdOf(zoomRatio)
        val lens = if (activeId == null) ownLensProfile else lensProfiles[activeId]
        val atClosest = ClosestFocus.atClosest(result.get(CaptureResult.LENS_FOCUS_DISTANCE), lens?.minFocusDiopters ?: 0f)
        val tooClose = tooCloseDetector.onFrame(unfocused, atClosest) ?: return
        val better = if (tooClose) betterStopFor(activeId) else null
        Log.i("Camera2", "Subject too close: $tooClose on lens ${activeId ?: "main"}, closest focus " +
                "${lens?.closestFocusMetres}, a closer lens is at ${better}x")
        onSubjectTooClose(tooClose, better)
    }

    /** The zoom stop of a lens that focuses clearly closer than the one at [activeId], or null when there is none. */
    private fun betterStopFor(activeId: String?): Float? {
        val current = if (activeId == null) {
            zoomStops.ratios.indexOf(zoomStops.nearest(zoomRatio))
        } else {
            zoomStops.physicalIds.indexOf(activeId)
        }
        if (current < 0) return null
        val index = ClosestFocus.betterStop(lensInfo.map { it.closestFocusMetres }, current) ?: return null
        return zoomStops.ratios.getOrNull(index)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Latency and the JPEG warm-up
    // ---------------------------------------------------------------------------------------------------------------

    private fun saveLatency() {
        val id = openCameraId ?: return
        latencyPrefs.edit().putString(id, latency.snapshot()).apply()
    }

    private fun logFirstFrame() {
        val now = SystemClock.uptimeMillis()
        val sinceOpen = latency.onFirstFrame(now)
        Log.i("Camera2", "Latency: the preview session showed its first frame after ${now - previewRequestedAt} ms" +
                (if (sinceOpen != null) ", the camera ${sinceOpen} ms after it was opened" else ""))
    }

    /** Hands the JPEG to the app, and reports how long the shot took from the press. */
    private fun deliverPhoto(jpeg: ByteArray) {
        val callback = photoCallback
        photoCallback = null
        val lag = latency.onJpegDelivered(SystemClock.uptimeMillis())
        if (lag != null) {
            val warmup = if (jpegWarmup.hasRun) "warm-up ran" else "no warm-up"
            Log.i("Camera2", "Latency: $lag, $warmup, frame interval ${"%.1f".format(latency.frameIntervalMillis)} ms")
            saveLatency()
        }
        callback?.invoke(jpeg)
    }

    /**
     * Takes the warm-up still once per session, when the preview has run for a few frames and nothing else is going
     * on. Not in the dark (a long exposure would stall the viewfinder), not with an extension (its own pipeline and
     * reader), not while the lenses are calibrated or the extensions probed.
     */
    private fun maybeWarmUp() {
        if (!JPEG_WARMUP || jpegWarmup.hasRun) return
        if (framesSinceSession < WARMUP_AFTER_FRAMES) {
            framesSinceSession++
            return
        }
        if (calibrating || probing || extensionSession != null || captureState != STATE_PREVIEW) return
        if (photoCallback != null || burst != null || lowLightDetector.isLowLight) return
        startWarmup()
    }

    private fun startWarmup() {
        val session = captureSession ?: return
        val cameraDevice = cameraDevice ?: return
        val reader = imageReader ?: return
        try {
            val builder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            builder.addTarget(reader.surface)
            applyContinuousAf(builder)
            builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            applyStillQuality(builder)
            applyExposureCompensation(builder)
            applyZoom(builder)
            jpegWarmup.begin(SystemClock.uptimeMillis())
            warmupAnnounce = true
            cameraHandler.postDelayed(warmupWatchdog, WARMUP_TIMEOUT_MILLIS)
            session.capture(builder.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    jpegWarmup.onResult(true, SystemClock.uptimeMillis())
                    afterWarmupStep()
                }

                override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                    jpegWarmup.onResult(false, SystemClock.uptimeMillis())
                    afterWarmupStep()
                }
            }, cameraHandler)
        } catch (e: Exception) {
            Log.w("Camera2", "The JPEG warm-up still could not be taken", e)
            jpegWarmup.abandon(SystemClock.uptimeMillis())
            afterWarmupStep()
        }
    }

    /** Runs after every step of the warm-up: when it is over, a shot that waited for it starts. */
    private fun afterWarmupStep() {
        if (jpegWarmup.isRunning || !warmupAnnounce) return
        warmupAnnounce = false
        cameraHandler.removeCallbacks(warmupWatchdog)
        Log.i("Camera2", "Latency: the JPEG warm-up took ${jpegWarmup.durationMillis} ms")
        if (deferredShot) startShot()
    }

    private fun onWarmupTimeout() {
        if (!jpegWarmup.isRunning) return
        Log.w("Camera2", "The JPEG warm-up did not finish in $WARMUP_TIMEOUT_MILLIS ms")
        jpegWarmup.abandon(SystemClock.uptimeMillis())
        afterWarmupStep()
    }

    /** A new session or reader: the old warm-up does not count, and a new one may run. */
    private fun resetWarmup() {
        cameraHandler.removeCallbacks(warmupWatchdog)
        jpegWarmup.reset()
        framesSinceSession = 0
        warmupAnnounce = false
        // A shot that waited for the warm-up has nothing left to start it: it fails now, on the camera thread (this
        // runs on the app's thread too), rather than being dropped with its callback still waiting.
        if (deferredShot) failShotOnCameraThread("The session restarted while the shot waited for the warm-up")
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Extension probing
    // ---------------------------------------------------------------------------------------------------------------

    private fun probeKey(cameraId: String, physicalId: String?, extension: CameraExtension) =
            "ext/$cameraId/${physicalId ?: "-"}/${extension.name}"

    /**
     * The combinations of extension and lens that still have to be tried on this camera. What a previous launch
     * found is not tried again, and is dropped when the device build changed (an update can change what an extension
     * does). Null when the camera has no extensions, which costs nothing.
     */
    private fun planExtensionProbes(cameraId: String, stops: ZoomStops, extensions: Array<CameraExtension>): ExtensionProbePlan? {
        if (!EXTENSION_PROBING || extensions.isEmpty()) return null
        if (probePrefs.getString(PROBE_BUILD_KEY, null) != Build.FINGERPRINT) {
            probePrefs.edit().clear().putString(PROBE_BUILD_KEY, Build.FINGERPRINT).apply()
        }
        return ExtensionProbePlan(stops.ratios, extensions.toList()) { index, extension ->
            when (probePrefs.getInt(probeKey(cameraId, stops.physicalIds.getOrNull(index), extension), PROBE_UNKNOWN)) {
                1 -> true
                0 -> false
                else -> null
            }
        }
    }

    /**
     * Starts trying the extensions on the lenses, one combination at a time, each for real: an extension session is
     * configured on the logical camera with the zoom ratio of the lens, and it works when it delivers a frame. The
     * regular preview session is taken down first (an extension session replaces it), so this runs behind the
     * first-launch cover, and the regular preview is started again afterwards (see [completeCalibration]).
     *
     * Returns false, having done nothing, when there is nothing to try or the camera is not ready.
     */
    private fun startExtensionProbes(): Boolean {
        val plan = probePlan ?: return false
        if (!plan.hasNext) return false
        if (cameraDevice == null || previewSurfaceTexture == null || extensionCharacteristics == null) return false

        probing = true
        Log.i("Camera2", "Trying ${plan.remaining} extension and lens combinations")
        cameraHandler.postDelayed(probeBudgetTimeout, EXTENSION_PROBE_BUDGET_MILLIS)
        sessionGeneration++
        previewStarted = false
        val session = captureSession
        captureSession = null
        if (session != null) {
            try {
                session.stopRepeating()
                session.abortCaptures()
                session.close()
            } catch (e: Exception) {
            }
        }
        cameraHandler.postDelayed({ probeNext() }, PROBE_START_DELAY_MILLIS)
        return true
    }

    private fun probeNext() {
        if (!probing) return
        val combo = probePlan?.next()
        if (combo == null) {
            endProbing()
            return
        }
        probeCombo = combo
        probeAttempt = 0
        runProbe(combo)
    }

    private fun runProbe(combo: ExtensionProbePlan.Combo) {
        if (!probing) return
        val cameraDevice = cameraDevice
        val texture = previewSurfaceTexture
        val characteristics = extensionCharacteristics
        val previewTarget = requestedPreviewSize
        val photoTarget = requestedPhotoSize
        if (cameraDevice == null || texture == null || characteristics == null || previewTarget == null || photoTarget == null) {
            stopProbing("the camera is not ready")
            return
        }

        val platformId = combo.extension.toPlatformId()
        // The same plan the real session would be built from: if it has none, the app would fall back to the regular one.
        val plan = planExtensionSession(characteristics, platformId, previewTarget, photoTarget)
        if (plan == null) {
            finishProbe(combo, false, "no preview size with the viewfinder's aspect ratio", retry = false)
            return
        }
        val ratio = zoomStops.ratios[combo.stopIndex]
        val takesZoom = plan.requestKeys.contains(CaptureRequest.CONTROL_ZOOM_RATIO)
        if (zoomStops.hasChoice && ratio != ZoomStops.MAIN_RATIO && !takesZoom) {
            finishProbe(combo, false, "it does not take a zoom ratio, so it stays on the main lens", retry = false)
            return
        }

        val generation = ++probeGeneration
        val surface = Surface(texture)
        val reader = ImageReader.newInstance(plan.photoSize.width, plan.photoSize.height, ImageFormat.JPEG, 2)
        probeSurface = surface
        probeReader = reader
        texture.setDefaultBufferSize(plan.previewSize.width, plan.previewSize.height)

        val stateCallback = object : CameraExtensionSession.StateCallback() {
            override fun onConfigured(session: CameraExtensionSession) {
                if (generation != probeGeneration) {
                    closeQuietly(session)
                    return
                }
                probeSession = session
                try {
                    val builder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                    builder.addTarget(surface)
                    builder.setIfSupported(plan.requestKeys, CaptureRequest.CONTROL_AF_MODE,
                            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    if (zoomStops.hasChoice && takesZoom) builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, ratio)
                    session.setRepeatingRequest(builder.build(), cameraExecutor, object : CameraExtensionSession.ExtensionCaptureCallback() {
                        override fun onCaptureResultAvailable(session: CameraExtensionSession, request: CaptureRequest, result: TotalCaptureResult) {
                            if (generation == probeGeneration) finishProbe(combo, true, "it delivers frames")
                        }
                    })
                } catch (e: Exception) {
                    finishProbe(combo, false, "its request was refused (${e.message})")
                }
            }

            override fun onConfigureFailed(session: CameraExtensionSession) {
                if (generation == probeGeneration) finishProbe(combo, false, "the session could not be configured")
            }

            override fun onClosed(session: CameraExtensionSession) {
                if (session === closingProbeSession) runProbeNextStep()
            }
        }

        cameraHandler.postDelayed(probeTimeout, EXTENSION_PROBE_TIMEOUT_MILLIS)
        try {
            cameraDevice.createExtensionSession(ExtensionSessionConfiguration(
                    platformId,
                    listOf(OutputConfiguration(surface), OutputConfiguration(reader.surface)),
                    cameraExecutor,
                    stateCallback))
        } catch (e: Exception) {
            finishProbe(combo, false, "the session was refused (${e.message})")
        }
    }

    private fun onProbeTimeout() {
        val combo = probeCombo ?: return
        finishProbe(combo, false, "no frame within $EXTENSION_PROBE_TIMEOUT_MILLIS ms")
    }

    /**
     * One try of [combo] is over. A failure that could be a hiccup is tried once more before it counts; one that is
     * certain (no size, no zoom ratio) is not. The outcome is remembered, and the next combination starts once the
     * probe session has closed.
     */
    private fun finishProbe(combo: ExtensionProbePlan.Combo, works: Boolean, reason: String, retry: Boolean = true) {
        if (!probing) return
        cameraHandler.removeCallbacks(probeTimeout)
        probeGeneration++ // whatever still arrives from this try is ignored
        if (!works && retry && probeAttempt < PROBE_ATTEMPTS - 1) {
            probeAttempt++
            Log.i("Camera2", "Extension ${combo.extension} at ${zoomStops.ratios[combo.stopIndex]}x did not start ($reason), trying again")
            closeProbeThen { runProbe(combo) }
            return
        }
        probePlan?.record(combo, works)
        val cameraId = openCameraId
        if (cameraId != null) {
            probePrefs.edit()
                    .putInt(probeKey(cameraId, zoomStops.physicalIds.getOrNull(combo.stopIndex), combo.extension), if (works) 1 else 0)
                    .apply()
        }
        Log.i("Camera2", "Extension ${combo.extension} at ${zoomStops.ratios[combo.stopIndex]}x: " +
                if (works) "works" else "would fall back to the regular session, because $reason")
        closeProbeThen { probeNext() }
    }

    /** Closes the probe session and the outputs it used, then runs [step]. Waits for the close, but not for ever. */
    private fun closeProbeThen(step: () -> Unit) {
        probeNextStep = step
        val session = probeSession
        probeSession = null
        if (session == null) {
            runProbeNextStep()
            return
        }
        closingProbeSession = session
        cameraHandler.postDelayed(probeCloseTimeout, PROBE_CLOSE_TIMEOUT_MILLIS)
        closeQuietly(session)
    }

    private fun runProbeNextStep() {
        cameraHandler.removeCallbacks(probeCloseTimeout)
        closingProbeSession = null
        releaseProbeOutputs()
        val step = probeNextStep
        probeNextStep = null
        step?.invoke()
    }

    private fun releaseProbeOutputs() {
        try {
            probeReader?.close()
            probeSurface?.release()
        } catch (e: Exception) {
        }
        probeReader = null
        probeSurface = null
    }

    /** Ends the probing early (out of time, camera gone). What is recorded stays; the rest is tried on a later launch. */
    private fun stopProbing(reason: String) {
        if (!probing) return
        Log.i("Camera2", "Extension probing stopped, $reason (${probePlan?.remaining ?: 0} combinations not tried)")
        cameraHandler.removeCallbacks(probeTimeout)
        probeGeneration++
        probePlan?.stop()
        closeProbeThen { endProbing() }
    }

    private fun endProbing() {
        cameraHandler.removeCallbacks(probeBudgetTimeout)
        cameraHandler.removeCallbacks(probeTimeout)
        probing = false
        probeCombo = null
        Log.i("Camera2", "Extension probing is over")
        publishLensInfo()
        completeCalibration(restartPreview = true)
    }

    /** Drops a probe in progress (the preview was stopped, the camera released). The combinations not tried stay planned. */
    private fun cancelProbing() {
        cameraHandler.removeCallbacks(probeTimeout)
        cameraHandler.removeCallbacks(probeCloseTimeout)
        cameraHandler.removeCallbacks(probeBudgetTimeout)
        probeGeneration++
        probeNextStep = null
        closingProbeSession = null
        probeSession?.let { closeQuietly(it) }
        probeSession = null
        releaseProbeOutputs()
        probing = false
        probeCombo = null
    }

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {

        private fun process(result: CaptureResult) {
            reportFocus(result)
            result.get(CaptureResult.SCALER_CROP_REGION)?.let { lastCropRegion = it }
            trackFaces(result)
            trackLowLight(result)
            logActiveLens(result)
            stepCalibration(result)
            when (captureState) {
                STATE_PREVIEW -> {
                    if (pendingPhotoResize && !captureBusy()) {
                        pendingPhotoResize = false
                        cameraHandler.post { resizePhotoForLens() }
                    }
                    val image = imageReader?.acquireLatestImage()
                    if (image != null) {
                        if (jpegWarmup.onImage(SystemClock.uptimeMillis())) {
                            // The warm-up still's JPEG: dropped, never handed to the app.
                            image.close()
                            afterWarmupStep()
                        } else {
                            val buffer = image.planes[0].buffer
                            val bytes = ByteArray(buffer.remaining())
                            buffer.get(bytes)
                            image.close()
                            deliverPhoto(bytes)
                        }
                    }
                }
                STATE_WAITING_PRECAPTURE -> {
                    val aeState = result.get(CaptureResult.CONTROL_AE_STATE)
                    val now = SystemClock.uptimeMillis()
                    if (aeState == CaptureResult.CONTROL_AE_STATE_SEARCHING) precaptureSawSearching = true
                    if (aeState == null ||
                            aeState == CaptureResult.CONTROL_AE_STATE_PRECAPTURE ||
                            aeState == CaptureRequest.CONTROL_AE_STATE_FLASH_REQUIRED) {
                        if (aeState != null) {
                            latency.onPrecaptureAck(now)?.let { Log.i("Camera2", "Latency: pre-capture answered after $it ms") }
                            saveLatency()
                        }
                        captureState = STATE_WAITING_NON_PRECAPTURE
                    } else if (now - precaptureStartedAt >= latency.precaptureTimeoutMillis()) {
                        // The camera never reported the pre-capture state: shoot rather than wait for ever. The time
                        // is learned from how this camera answered before (see LatencyTracker).
                        val settled = !precaptureSawSearching
                        Log.i("Camera2", "Latency: no pre-capture state after ${now - precaptureStartedAt} ms " +
                                "(limit ${latency.precaptureTimeoutMillis()} ms, exposure ${if (settled) "settled" else "still searching"})")
                        latency.onPrecaptureTimeout(settled)
                        saveLatency()
                        takeStill()
                    }
                }
                STATE_WAITING_NON_PRECAPTURE -> {
                    val aeState = result.get(CaptureResult.CONTROL_AE_STATE)
                    if (aeState == null || aeState != CaptureResult.CONTROL_AE_STATE_PRECAPTURE) {
                        captureState = STATE_PICTURE_TAKEN
                        captureStillPicture()
                    }
                }
            }
        }

        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            if (!previewStarted) {
                onPreviewStarted()
                releaseCalibrationCover()
                previewStarted = true
                logFirstFrame()
            }

            result.get(CaptureResult.SENSOR_TIMESTAMP)?.let { latency.onFrame(it) }
            trackCloseFocus(result)
            process(result)
            maybeWarmUp()
        }

        override fun onCaptureProgressed(session: CameraCaptureSession, request: CaptureRequest, partialResult: CaptureResult) {
            process(partialResult)
        }

    }

    /** Callback for the extension session's preview and still requests. */
    private val extensionCaptureCallback = object : CameraExtensionSession.ExtensionCaptureCallback() {

        override fun onCaptureStarted(session: CameraExtensionSession, request: CaptureRequest, timestamp: Long) {
            if (!previewStarted) {
                previewStarted = true
                onPreviewStarted()
                releaseCalibrationCover()
                logFirstFrame()
            }
        }

        override fun onCaptureResultAvailable(session: CameraExtensionSession, request: CaptureRequest, result: TotalCaptureResult) {
            reportFocus(result)
            trackLowLight(result)
            trackCloseFocus(result)
        }

    }

    companion object {
        /** Where the calibrated telephoto switch ratios are remembered. */
        private const val CALIBRATION_PREFS = "nuadyr_zoom_calibration"

        /** The longest the first-launch calibration may block the app before it is dropped and the estimates stay. */
        private const val CALIBRATION_TIMEOUT_MILLIS = 10_000L

        /** The longest the app stays blocked for the extension preview that follows the calibration. */
        private const val EXTENSION_SWAP_TIMEOUT_MILLIS = 4_000L

        /** Side of the metered square around a tap, as a share of the shorter side of the picture. */
        private const val TAP_REGION_FRACTION = 0.15f

        /** How long a tap holds the autofocus lock, and how long the tapped point keeps metering exposure. */
        private const val TAP_FOCUS_LOCK_MILLIS = 4_000L
        private const val TAP_LOCK_RETRY_MILLIS = 500L
        private const val TAP_REGION_HOLD_MILLIS = 10_000L

        /** Face following: lowest detector score used, frames without a face before the point is let go, and the
         * margins a face must move or grow by (as a share of its own size) before the point follows. */
        private const val FACE_MIN_SCORE = 50
        private const val FACE_LOST_FRAMES = 10
        private const val FACE_UPDATE_MILLIS = 400L
        private const val FACE_MOVE_FRACTION = 0.35f
        private const val FACE_SIZE_RATIO = 1.4f

        private const val STATE_PREVIEW = 0
        private const val STATE_WAITING_PRECAPTURE = 2
        private const val STATE_WAITING_NON_PRECAPTURE = 3
        private const val STATE_PICTURE_TAKEN = 4

        /** JPEG_QUALITY for still captures. Camera HALs usually default to 90-95; 100 trades file size for fidelity. */
        private const val STILL_JPEG_QUALITY: Byte = 100

        /**
         * Automatic edge tuning for stills (see applyNoiseAndEdge). Switch off to shoot with the fixed baseline (high
         * quality noise reduction and edge in every scene) when comparing photos from two builds.
         */
        private const val STILL_AUTO_TUNING = true

        /** Edge enhancement only drops to FAST when metering reaches these limits (very low light, not a dim room). */
        private const val VERY_LOW_LIGHT_ENTER_ISO = 1600
        private const val VERY_LOW_LIGHT_EXIT_ISO = 1000
        private const val VERY_LOW_LIGHT_ENTER_EXPOSURE_NS = 100_000_000L // 1/10 s
        private const val VERY_LOW_LIGHT_EXIT_EXPOSURE_NS = 66_000_000L   // ~1/15 s

        /** Where what the camera's latency taught (see LatencyTracker) is remembered, per camera. */
        private const val LATENCY_PREFS = "nuadyr_latency"

        /** Where the outcome of every extension on every lens is remembered, per device build. */
        private const val EXTENSION_PROBE_PREFS = "nuadyr_extension_probe"
        private const val PROBE_BUILD_KEY = "build"
        private const val PROBE_UNKNOWN = -1

        private const val RATIO_EPSILON = 0.001f

        /**
         * Take each lens's JPEG size from its own binned readout instead of from the main lens's (see
         * [LensPhotoSize]). Off keeps the one size for every lens.
         */
        private const val PER_LENS_PHOTO_SIZE = true

        /**
         * Ask for optical stabilisation on a lens that has it even where the logical camera does not list it (see
         * [applyStabilization]). Off asks only where the logical camera lists it.
         */
        private const val OIS_FROM_PHYSICAL_LENS = true

        /** Start every extension on every lens once, behind the first-launch cover (see [startExtensionProbes]). */
        private const val EXTENSION_PROBING = true

        /** Take one throwaway still when the preview is idle, so the first real shot does not pay for the cold JPEG pipeline. */
        private const val JPEG_WARMUP = true

        /** Preview frames after a session starts before the warm-up still is taken. */
        private const val WARMUP_AFTER_FRAMES = 15

        /** The longest a warm-up is waited for; a shot pressed meanwhile goes ahead after it. */
        private const val WARMUP_TIMEOUT_MILLIS = 4_000L

        /** The longest the extension probing may take in all; combinations not reached stay unknown and are tried next launch. */
        private const val EXTENSION_PROBE_BUDGET_MILLIS = 12_000L

        /** The longest one extension may take to deliver a frame on one lens. */
        private const val EXTENSION_PROBE_TIMEOUT_MILLIS = 3_000L

        /** The longest a probe session is waited for to close before the next one starts. */
        private const val PROBE_CLOSE_TIMEOUT_MILLIS = 1_500L

        /** Pause between taking the regular session down and the first probe. */
        private const val PROBE_START_DELAY_MILLIS = 150L

        /** A combination that fails is tried this many times before it is recorded as not working. */
        private const val PROBE_ATTEMPTS = 2

        /** Last step of [retryRegularPreview]: 1 is a smaller preview, 2 adds a smaller JPEG. */
        private const val LAST_SESSION_ATTEMPT = 2

        /** Zero shutter lag trades photo quality for speed (see applyStillQuality). Leave off for the sharpest stills. */
        private const val STILL_USE_ZSL = false

        private const val NANOS_PER_MILLI = 1_000_000L

        /** CONTROL_POST_RAW_SENSITIVITY_BOOST value that means no extra gain. */
        private const val POST_RAW_BOOST_NONE = 100

        /** RAW_SENSOR is 16 bits per pixel; the DNG adds a header and metadata of well under a megabyte. */
        private const val RAW_BYTES_PER_PIXEL = 2
        private const val DNG_HEADER_SLACK_BYTES = 1 shl 20

        /**
         * Noise reduction modes for stills, first supported one wins. High quality first: a still is one frame with
         * none of the frame averaging the viewfinder gets, so it needs the camera's strongest noise reduction to
         * look as clean as the preview does.
         */
        private val STILL_NOISE_REDUCTION_ORDER = intArrayOf(
                CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY,
                CaptureRequest.NOISE_REDUCTION_MODE_FAST,
                CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL)
    }

    private class Attributes(cameraCharacteristics: CameraCharacteristics,
                             cameraFacing: CameraFacing,
                             cameraExtensions: Array<CameraExtension>,
                             binnedStream: BinnedStream,
                             zoomStops: ZoomStops,
                             lensInfo: List<LensInfo>) : CameraAttributes {

        override val facing: CameraFacing = cameraFacing

        override val sensorOrientation: Int = cameraCharacteristics.getSensorOrientation()

        // Both lists are limited to the binned readout, so whatever size the preview picks from them is a binned one.
        override val previewSizes: Array<CameraSize> = binnedStream.limit(cameraCharacteristics.getPreviewSizes())

        override val photoSizes: Array<CameraSize> = binnedStream.limit(cameraCharacteristics.getPhotoSizes())

        override val flashes: Array<CameraFlash> = cameraCharacteristics.getFlashes()

        override val extensions: Array<CameraExtension> = cameraExtensions

        override val exposureCompensationRange: IntRange = cameraCharacteristics.getExposureCompensationRange()

        override val exposureCompensationStep: Float = cameraCharacteristics.getExposureCompensationStep()

        override val zoomStops: FloatArray = zoomStops.ratios.toFloatArray()

        override val lenses: List<LensInfo> = lensInfo

    }

}
