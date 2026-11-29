package com.camerakit.api.camera2

import android.content.Context
import android.content.Context.CAMERA_SERVICE
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.hardware.camera2.params.ExtensionSessionConfiguration
import android.hardware.camera2.params.OutputConfiguration
import android.media.ImageReader
import android.os.SystemClock
import androidx.annotation.RequiresApi
import android.util.Log
import android.view.Surface
import com.camerakit.api.CameraApi
import com.camerakit.api.CameraAttributes
import com.camerakit.api.CameraEvents
import com.camerakit.api.CameraHandler
import com.camerakit.api.camera2.ext.*
import com.camerakit.type.CameraExtension
import com.camerakit.type.CameraFacing
import com.camerakit.type.CameraFlash
import com.camerakit.type.CameraSize
import java.util.concurrent.Executor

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
    private var photoCallback: ((jpeg: ByteArray) -> Unit)? = null

    private var flash: CameraFlash = CameraFlash.OFF
    private var previewStarted = false
    private var cameraFacing: CameraFacing = CameraFacing.BACK
    private var waitingFrames: Int = 0
    private var focusLocked = false

    private var requestedPreviewSize: CameraSize? = null
    private var requestedPhotoSize: CameraSize? = null

    // Exposure compensation index (EV = index * step) the app asked for. It is kept across preview restarts and
    // clamped to the open camera's range whenever it is applied, so it can be set before the camera has opened.
    private var exposureCompensation = 0

    // Camera extensions. `requestedExtension` is what the app asked for; an extension session is only built when the
    // open camera advertises it and its sizes fit the viewfinder. In every other case the regular session above runs.
    private var requestedExtension: CameraExtension? = null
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

    // Watches the metering of the running preview to tell a dark scene from a bright one. Noise reduction, edge
    // sharpening and low light boost follow it automatically (see applyNoiseAndEdge, applyLowLightBoost).
    private val lowLightDetector = LowLightDetector()

    // The binned readout of the open camera (see BinnedStream): sizes are limited to it, requests pin its pixel mode.
    private var binnedStream: BinnedStream = BinnedStream.UNKNOWN

    // True once a result of the current preview session has been checked for the binned pixel mode.
    @Volatile
    private var binnedVerified = false

    @Synchronized
    override fun open(facing: CameraFacing) {
        cameraFacing = facing
        val cameraId = cameraManager.getCameraId(facing) ?: throw RuntimeException()
        val cameraCharacteristics = cameraManager.getCameraCharacteristics(cameraId)
        val binnedStream = cameraCharacteristics.getBinnedStream()
        // Extensions are optional: a camera without any, or an OEM extension service that does not answer, just
        // leaves this empty and the regular session is used.
        val extensionCharacteristics = cameraManager.getExtensionCharacteristicsOrNull(cameraId)
        val extensions: Array<CameraExtension> =
                extensionCharacteristics?.getUsableExtensions() ?: emptyArray<CameraExtension>()
        cameraManager.whenDeviceAvailable(cameraId, cameraHandler) {
            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(cameraDevice: CameraDevice) {
                    val cameraAttributes = Attributes(cameraCharacteristics, facing, extensions, binnedStream)
                    this@Camera2.binnedStream = binnedStream
                    this@Camera2.cameraDevice = cameraDevice
                    this@Camera2.cameraAttributes = cameraAttributes
                    this@Camera2.cameraCharacteristics = cameraCharacteristics
                    this@Camera2.extensionCharacteristics = extensionCharacteristics
                    onCameraOpened(cameraAttributes)
                }

                override fun onDisconnected(cameraDevice: CameraDevice) {
                    cameraDevice.close()
                    this@Camera2.cameraDevice = null
                    this@Camera2.captureSession = null
                    this@Camera2.extensionSession = null
                    onCameraClosed()
                }

                override fun onError(cameraDevice: CameraDevice, error: Int) {
                    cameraDevice.close()
                    this@Camera2.cameraDevice = null
                    this@Camera2.captureSession = null
                    this@Camera2.extensionSession = null
                }
            }, cameraHandler)
        }
    }

    @Synchronized
    override fun release() {
        sessionGeneration++
        lowLightDetector.reset()
        closeExtensionSession()
        cameraDevice?.close()
        cameraDevice = null
        captureSession?.close()
        captureSession = null
        cameraAttributes = null
        cameraCharacteristics = null
        extensionCharacteristics = null
        binnedStream = BinnedStream.UNKNOWN
        imageReader?.close()
        imageReader = null
        previewStarted = false
        focusLocked = false
        releasingFocus = false
        focusResetUntil = 0L
        afTriggered = false
        lastAfState = null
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
            binnedVerified = false
            val surface = Surface(surfaceTexture)
            val extension = requestedExtension
            if (extension != null &&
                    startExtensionPreview(cameraDevice, surfaceTexture, surface, extension)) {
                return
            }

            startRegularPreview(cameraDevice, surface, imageReader)
        }
    }

    private fun startRegularPreview(cameraDevice: CameraDevice, surface: Surface, imageReader: ImageReader) {
        sessionGeneration++
        cameraDevice.getCaptureSession(surface, imageReader, cameraHandler) { captureSession ->

            if(captureSession != null) {
                this.captureSession = captureSession
            }
            
            if (captureSession != null) {
                val previewRequestBuilder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                previewRequestBuilder.addTarget(surface)
                previewRequestBuilder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                previewRequestBuilder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                applyLowLightBoost(previewRequestBuilder)
                applyStabilization(previewRequestBuilder)
                applyBinning(previewRequestBuilder)
                applyExposureCompensation(previewRequestBuilder)

                captureSession.setRepeatingRequest(previewRequestBuilder.build(), captureCallback, cameraHandler)
                this.previewRequestBuilder = previewRequestBuilder
            }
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
                    applyBinning(previewBuilder, requestKeys)
                    applyExposureCompensation(previewBuilder, requestKeys)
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
            startRegularPreview(cameraDevice, surface, imageReader)
        } catch (e: Exception) {
            Log.e("Camera2", "Could not fall back to the regular session", e)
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
        this.imageReader = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2)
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

    @Synchronized
    override fun capturePhoto(callback: (jpeg: ByteArray) -> Unit) {
        this.photoCallback = callback

        if (extensionSession != null) {
            captureExtensionStill()
        } else if (cameraFacing == CameraFacing.BACK) {
            lockFocus()
        } else {
            captureStillPicture()
        }
    }

    private fun lockFocus() {
        val previewRequestBuilder = previewRequestBuilder
        val captureSession = captureSession
        if (previewRequestBuilder != null && captureSession != null) {
            if (lastAfState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED) {
                // Continuous AF has already focused (the green ring), so lock nothing: with no lock there is no
                // lock to get stuck, and the lens keeps following the scene after the photo. A lock that is already
                // held (FOCUSED_LOCKED) is not skipped, so the cancel after this photo clears it.
                afTriggered = false
                cameraHandler.post {
                    try {
                        runPreCaptureSequence()
                    } catch (e: Exception) {
                        Log.e("Camera2", "Pre-capture failed", e)
                        unlockFocus()
                    }
                }
                return
            }

            try {
                previewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                afTriggered = true
                captureState = STATE_WAITING_LOCK
                waitingFrames = 0
                captureSession.capture(previewRequestBuilder.build(), captureCallback, cameraHandler)
                previewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, null)
            } catch (e: Exception) {
                // Never leave the trigger on the shared builder: every later repeating request would carry it.
                previewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, null)
                afTriggered = false
                captureState = STATE_PREVIEW
            }
        }
    }

    private fun runPreCaptureSequence() {
        val previewRequestBuilder = previewRequestBuilder
        val captureSession = captureSession
        if (previewRequestBuilder != null && captureSession != null) {
            previewRequestBuilder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START)
            captureState = STATE_WAITING_PRECAPTURE
            captureSession.capture(previewRequestBuilder.build(), captureCallback, cameraHandler)
            previewRequestBuilder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, null)
            previewRequestBuilder.set(CaptureRequest.FLASH_MODE, when (this.flash) {
                CameraFlash.ON -> CaptureRequest.FLASH_MODE_TORCH
                else -> CaptureRequest.FLASH_MODE_OFF
            })
            // A still is metered and taken under the plain AE mode, so the pre-capture converges under that mode too.
            // Metering under low light boost and then shooting under plain AE would hand the still an exposure that
            // was never settled for it (and the torch only works under the plain mode as well). unlockFocus puts the
            // boost back for the preview.
            previewRequestBuilder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            captureSession.setRepeatingRequest(previewRequestBuilder.build(), captureCallback, cameraHandler)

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
        if (captureSession != null && cameraDevice != null && imageReader != null) {
            val captureBuilder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            captureBuilder.addTarget(imageReader.surface)
            captureBuilder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            captureBuilder.set(CaptureRequest.FLASH_MODE, when (flash) {
                CameraFlash.ON -> CaptureRequest.FLASH_MODE_SINGLE
                else -> CaptureRequest.FLASH_MODE_OFF
            })
            applyStillQuality(captureBuilder)
            applyExposureCompensation(captureBuilder)

            val delay = when (flash) {
                CameraFlash.ON -> 75L
                else -> 0L
            }

            cameraHandler.postDelayed({
                try {
                    captureSession.capture(captureBuilder.build(), object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                            logStillResult(result)
                            unlockFocus()
                        }

                        // A failed still must release the focus lock too, or the lock outlives the capture.
                        override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                            unlockFocus()
                        }
                    }, cameraHandler)
                } catch (e: Exception) {
                    Log.e("Camera2", "Still capture failed", e)
                    unlockFocus()
                }
            }, delay)
        }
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

        applyBinning(builder)

        val characteristics = cameraCharacteristics ?: return
        applyNoiseAndEdge(builder, characteristics)
        setHighQuality(builder, characteristics, CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES,
                CaptureRequest.HOT_PIXEL_MODE, CaptureRequest.HOT_PIXEL_MODE_HIGH_QUALITY)
        setHighQuality(builder, characteristics, CameraCharacteristics.SHADING_AVAILABLE_MODES,
                CaptureRequest.SHADING_MODE, CaptureRequest.SHADING_MODE_HIGH_QUALITY)
        setHighQuality(builder, characteristics, CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES,
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY)
        setHighQuality(builder, characteristics, CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES,
                CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_HIGH_QUALITY)
        if (characteristics.supportsZsl()) {
            // ZSL answers a still with an older preview-pipeline frame: no full-quality noise reduction and an
            // exposure that was never metered for the photo. It also cannot carry a flash. Quality wins here, so it
            // stays off unless STILL_USE_ZSL is switched on.
            builder.set(CaptureRequest.CONTROL_ENABLE_ZSL, STILL_USE_ZSL && flash != CameraFlash.ON)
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
     * OIS is used when the lens has it. Electronic stabilisation is only the fallback for cameras without OIS,
     * because running both together is discouraged (the two corrections fight each other).
     *
     * [supportedKeys] is set for extension sessions, which reject keys outside the set they advertise.
     */
    private fun applyStabilization(builder: CaptureRequest.Builder,
                                   supportedKeys: Set<CaptureRequest.Key<*>>? = null) {
        val characteristics = cameraCharacteristics ?: return
        if (characteristics.supportsOpticalStabilization()) {
            if (supportedKeys == null || supportedKeys.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE)) {
                builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
            }
        } else if (characteristics.supportsVideoStabilization()) {
            if (supportedKeys == null || supportedKeys.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE)) {
                builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)
            }
        }
    }

    /**
     * Sensor binning, gapless. The binned readout is the camera's default one, so it is chosen by which streams are
     * configured, not switched per frame. The sizes offered are limited to the binned array (see [BinnedStream]) and
     * this pins [CaptureRequest.SENSOR_PIXEL_MODE] to the default (binned) mode on every request, so a vendor pipeline
     * never falls back to the full-resolution readout, which is far noisier in the dark. A camera that does not list
     * the key has no other readout than the default one, so the binned stream still holds without it.
     *
     * [supportedKeys] is set for extension sessions, whose own key list decides.
     */
    private fun applyBinning(builder: CaptureRequest.Builder,
                             supportedKeys: Set<CaptureRequest.Key<*>>? = null) {
        val allowed = if (supportedKeys != null) {
            supportedKeys.contains(CaptureRequest.SENSOR_PIXEL_MODE)
        } else {
            cameraCharacteristics?.supportsSensorPixelMode() == true
        }
        if (allowed) {
            builder.set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_DEFAULT)
        }
    }

    /**
     * Checks once per preview session that the camera really ran the binned readout. A result that reports another
     * pixel mode is logged, since it means a request or a stream left the binned stream. Cameras that do not report
     * the mode are treated as binned (their only readout is the default one).
     */
    private fun verifyBinned(result: CaptureResult) {
        if (binnedVerified) return
        binnedVerified = true
        val mode = result.get(CaptureResult.SENSOR_PIXEL_MODE)
        if (mode != null && mode != CameraMetadata.SENSOR_PIXEL_MODE_DEFAULT) {
            Log.w("Camera2", "Not the binned readout: sensor pixel mode $mode, binning x${binnedStream.binningFactor}")
        } else {
            Log.i("Camera2", "Binned readout: mode=$mode array=${binnedStream.activeArray} " +
                    "full=${binnedStream.fullResolution} x${binnedStream.binningFactor}")
        }
    }

    /**
     * Noise reduction against sharpness, automatic. Both fight each other: strong noise reduction smooths away fine
     * detail, and strong edge enhancement sharpens the noise too. Noise is the worse flaw in a binned 12 MP photo,
     * and it shows in the shadows of an evenly lit scene as well, where the metered ISO stays low. So noise
     * reduction never drops below high quality, and the automatic part is the edge enhancement:
     *  - Bright scene (low ISO, short exposure): high quality edge enhancement for the most detail.
     *  - Dark scene (see [lowLightDetector]): the lighter edge enhancement, so it does not bring the remaining
     *    noise back out.
     * Each mode is only set when the camera lists it, falling back to the nearest one it does.
     */
    private fun applyNoiseAndEdge(builder: CaptureRequest.Builder, characteristics: CameraCharacteristics) {
        // With the automatic tuning off, stills use the fixed baseline: high quality noise reduction and edge.
        val dark = STILL_AUTO_TUNING && lowLightDetector.isLowLight

        val noiseMode = characteristics.firstSupportedMode(
                CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
                CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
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

    /**
     * Low light, automatic. With the Android 15 low light boost AE mode the camera brightens a dark preview by itself
     * and stops when the scene is bright again, so it can stay selected all the time. It replaces the plain AE mode,
     * and the torch only works under the plain one, so it is not used while the flash is forced on. Cameras without
     * the mode keep the plain AE mode. Stills run on the plain AE mode; their dark-scene handling is the noise and
     * edge tuning above (and the Night extension, where the camera has it).
     */
    private fun applyLowLightBoost(builder: CaptureRequest.Builder) {
        val characteristics = cameraCharacteristics ?: return
        val boost = flash != CameraFlash.ON && characteristics.supportsLowLightBoost()
        builder.set(CaptureRequest.CONTROL_AE_MODE, if (boost) {
            CameraMetadata.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY
        } else {
            CameraMetadata.CONTROL_AE_MODE_ON
        })
    }

    /** Feeds the metering of one preview frame to [lowLightDetector]. */
    private fun trackLowLight(result: CaptureResult) {
        lowLightDetector.update(
                result.get(CaptureResult.SENSOR_SENSITIVITY),
                result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
                result.get(CaptureResult.CONTROL_LOW_LIGHT_BOOST_STATE) ==
                        CameraMetadata.CONTROL_LOW_LIGHT_BOOST_STATE_ACTIVE)
    }

    /** What the camera actually did for a still, to check against the saved photo's EXIF when a result looks soft. */
    private fun logStillResult(result: TotalCaptureResult) {
        val exposureMs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.div(1_000_000.0)
        Log.i("Camera2", "Still: exposure=${exposureMs}ms iso=${result.get(CaptureResult.SENSOR_SENSITIVITY)} " +
                "ois=${result.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE)} " +
                "nr=${result.get(CaptureResult.NOISE_REDUCTION_MODE)} edge=${result.get(CaptureResult.EDGE_MODE)} " +
                "lowLight=${lowLightDetector.isLowLight} autoTuning=$STILL_AUTO_TUNING ae=${result.get(CaptureResult.CONTROL_AE_MODE)} pixelMode=${result.get(CaptureResult.SENSOR_PIXEL_MODE)} " +
                "af=${result.get(CaptureResult.CONTROL_AF_STATE)} focus=${result.get(CaptureResult.LENS_FOCUS_DISTANCE)}")
    }

    /**
     * Still capture in an extension session. The extension picks its own noise reduction, edge, HDR / night
     * processing and focus handling, so the quality keys above are not used. Only keys the session advertises are
     * set, and the finished JPEG arrives through [extensionImageReader] (see [deliverExtensionPhoto]).
     */
    private fun captureExtensionStill() {
        val session = extensionSession ?: return
        val cameraDevice = cameraDevice ?: return
        val reader = extensionImageReader ?: return
        val keys = extensionRequestKeys
        try {
            val builder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            builder.addTarget(reader.surface)
            builder.setIfSupported(keys, CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            builder.setIfSupported(keys, CaptureRequest.FLASH_MODE, when (flash) {
                CameraFlash.ON -> CaptureRequest.FLASH_MODE_SINGLE
                else -> CaptureRequest.FLASH_MODE_OFF
            })
            builder.setIfSupported(keys, CaptureRequest.JPEG_QUALITY, STILL_JPEG_QUALITY)
            applyStabilization(builder, keys)
            applyBinning(builder, keys)
            applyExposureCompensation(builder, keys)
            session.capture(builder.build(), cameraExecutor, extensionCaptureCallback)
        } catch (e: Exception) {
            Log.e("Camera2", "Extension still capture failed", e)
        }
    }

    private fun deliverExtensionPhoto(reader: ImageReader) {
        val image = reader.acquireNextImage() ?: return
        try {
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            val callback = photoCallback
            photoCallback = null
            callback?.invoke(bytes)
        } finally {
            image.close()
        }
    }

    private fun unlockFocus() {
        val previewRequestBuilder = previewRequestBuilder
        val captureSession = captureSession
        captureState = STATE_PREVIEW
        if (previewRequestBuilder == null || captureSession == null) return

        try {
            if (afTriggered) {
                afTriggered = false
                // Frames already in flight still report the old lock; reportFocus ignores it until it clears.
                releasingFocus = true
                focusResetUntil = SystemClock.uptimeMillis() + FOCUS_RESET_HOLD_MILLIS

                // Some cameras ignore a plain cancel while in continuous mode and keep the lock. Switching the AF
                // mode together with the cancel resets the AF state machine; continuous AF is restored right after.
                if (supportsAutoFocusMode()) {
                    previewRequestBuilder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                }
                previewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                captureSession.capture(previewRequestBuilder.build(), captureCallback, cameraHandler)
                previewRequestBuilder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                previewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, null)
            }
            previewRequestBuilder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            applyLowLightBoost(previewRequestBuilder)
            captureSession.setRepeatingRequest(previewRequestBuilder.build(), captureCallback, cameraHandler)
        } catch (e: Exception) {
            releasingFocus = false
            previewRequestBuilder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            previewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, null)
            Log.e("Camera2", "Could not release the focus lock", e)
        }
    }

    private fun supportsAutoFocusMode(): Boolean {
        val modes = cameraCharacteristics?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        return modes != null && modes.contains(CaptureRequest.CONTROL_AF_MODE_AUTO)
    }

    @Volatile
    private var captureState: Int = STATE_PREVIEW

    // True while a capture holds an AF lock that unlockFocus still has to cancel.
    private var afTriggered = false

    // The latest AF state the camera reported, used to tell whether continuous AF is already focused.
    @Volatile
    private var lastAfState: Int? = null

    // True from the moment the focus lock is cancelled until the camera stops reporting a locked AF state.
    private var releasingFocus = false

    // Until this uptime the focus is reported as lost after a photo that held a lock. Continuous AF in a still scene
    // refocuses within a frame or two, which the screen cannot show, so the reset is held long enough to be seen.
    private var focusResetUntil = 0L

    /** Reports autofocus transitions: "focused" is a passive (continuous AF) or locked focus. */
    private fun reportFocus(result: CaptureResult) {
        val afState = result.get(CaptureResult.CONTROL_AF_STATE)
        lastAfState = afState
        var focused = afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED
        if (releasingFocus) {
            if (afState == null) return
            if (afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                    afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED) {
                focused = false
            } else {
                releasingFocus = false
            }
        }
        if (SystemClock.uptimeMillis() < focusResetUntil) focused = false
        if (focused != focusLocked) {
            focusLocked = focused
            onFocusChanged(focused)
        }
    }

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {

        private fun process(result: CaptureResult) {
            reportFocus(result)
            trackLowLight(result)
            verifyBinned(result)
            when (captureState) {
                STATE_PREVIEW -> {
                    val image = imageReader?.acquireLatestImage()
                    if (image != null) {
                        val buffer = image.planes[0].buffer
                        val bytes = ByteArray(buffer.remaining())
                        buffer.get(bytes)
                        photoCallback?.invoke(bytes)
                        photoCallback = null
                        image.close()
                    }
                }
                STATE_WAITING_LOCK -> {
                    val afState = result.get(CaptureResult.CONTROL_AF_STATE)
                    if (CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED == afState || CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED == afState) {
                        runPreCaptureSequence()
                    } else if (null == afState || CaptureResult.CONTROL_AF_STATE_INACTIVE == afState) {
                        takeStill()
                    } else if (waitingFrames >= 5) {
                        waitingFrames = 0
                        takeStill()
                    } else {
                        waitingFrames++
                    }
                }
                STATE_WAITING_PRECAPTURE -> {
                    val aeState = result.get(CaptureResult.CONTROL_AE_STATE)
                    if (aeState == null ||
                            aeState == CaptureResult.CONTROL_AE_STATE_PRECAPTURE ||
                            aeState == CaptureRequest.CONTROL_AE_STATE_FLASH_REQUIRED) {
                        captureState = STATE_WAITING_NON_PRECAPTURE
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
                previewStarted = true
            }

            process(result)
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
            }
        }

        override fun onCaptureResultAvailable(session: CameraExtensionSession, request: CaptureRequest, result: TotalCaptureResult) {
            reportFocus(result)
            trackLowLight(result)
            verifyBinned(result)
        }

    }

    companion object {
        private const val STATE_PREVIEW = 0
        private const val STATE_WAITING_LOCK = 1
        private const val STATE_WAITING_PRECAPTURE = 2
        private const val STATE_WAITING_NON_PRECAPTURE = 3
        private const val STATE_PICTURE_TAKEN = 4

        /** How long the focus counts as lost after a photo, so the ring and controls visibly reset. */
        private const val FOCUS_RESET_HOLD_MILLIS = 800L

        /** JPEG_QUALITY for still captures. Camera HALs usually default to 90-95; 100 trades file size for fidelity. */
        private const val STILL_JPEG_QUALITY: Byte = 100

        /**
         * Automatic edge tuning for stills (see applyNoiseAndEdge). Switch off to shoot with the fixed baseline (high
         * quality noise reduction and edge in every scene) when comparing photos from two builds.
         */
        private const val STILL_AUTO_TUNING = true

        /** Zero shutter lag trades photo quality for speed (see applyStillQuality). Leave off for the sharpest stills. */
        private const val STILL_USE_ZSL = false
    }

    private class Attributes(cameraCharacteristics: CameraCharacteristics,
                             cameraFacing: CameraFacing,
                             cameraExtensions: Array<CameraExtension>,
                             binnedStream: BinnedStream) : CameraAttributes {

        override val facing: CameraFacing = cameraFacing

        override val sensorOrientation: Int = cameraCharacteristics.getSensorOrientation()

        // Both lists are limited to the binned readout, so whatever size the preview picks from them is a binned one.
        override val previewSizes: Array<CameraSize> = binnedStream.limit(cameraCharacteristics.getPreviewSizes())

        override val photoSizes: Array<CameraSize> = binnedStream.limit(cameraCharacteristics.getPhotoSizes())

        override val flashes: Array<CameraFlash> = cameraCharacteristics.getFlashes()

        override val extensions: Array<CameraExtension> = cameraExtensions

        override val exposureCompensationRange: IntRange = cameraCharacteristics.getExposureCompensationRange()

        override val exposureCompensationStep: Float = cameraCharacteristics.getExposureCompensationStep()

    }

}
