package io.github.nuadyr.camera

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val NOTICE_MILLIS = 2_500L

private const val MILLIS_PER_SECOND = 1_000L

/** Front-camera screen flash: time for the white screen to light the face and for auto exposure to settle. */
private const val SCREEN_FLASH_LEAD_MILLIS = 400L

private const val NO_COUNTDOWN = 0

private const val BAR_SCRIM_ALPHA = 0.4f

/** How far two fingers must spread (or close) to move one lens stop: a quarter of the starting distance. */
private const val PINCH_STEP_SCALE = 1.25f

/** How long the ring stays on the viewfinder after a tap to focus, and its size. */
private const val TAP_RING_MILLIS = 1_500L
private val TapRingDiameter = 64.dp

/** Where the viewfinder was last tapped; [id] tells two taps on the same spot apart. */
private data class TapMark(val position: Offset, val id: Int)

private const val ZOOM_SELECTED_CONTAINER_ALPHA = 0.9f
private const val ZOOM_IDLE_CONTAINER_ALPHA = 0.16f

private const val DISABLED_CONTAINER_ALPHA = 0.08f
private const val DISABLED_CONTENT_ALPHA = 0.5f

/** Fade of the loading cover; short so a quick preview start does not flash a spinner for long. */
private const val LOADING_FADE_MILLIS = 200

/** Smallest side of a zoom stop button, the usual touch target size. */
private val ZoomStopMinSize = 48.dp

private val LoadingIndicatorSize = 48.dp
private val LoadingIndicatorStroke = 4.dp

internal val FocusGreen = Color(0xFF34C759)

/** A short message shown over the viewfinder. The id makes the same text show again when repeated. */
private data class Notice(val text: String, val id: Long = System.nanoTime())

@Composable
fun CameraScreen(shutterKeys: ShutterKeys) {
    val context = LocalContext.current
    var hasPermission by remember { mutableStateOf(context.hasCameraPermission()) }
    var denied by rememberSaveable { mutableStateOf(false) }

    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
        denied = !granted
    }

    // Also catches the user coming back from the system settings screen.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasPermission = context.hasCameraPermission()
    }
    LaunchedEffect(Unit) {
        if (!hasPermission) requestPermission.launch(Manifest.permission.CAMERA)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (hasPermission) Color.Black else MaterialTheme.colorScheme.background),
    ) {
        if (hasPermission) {
            CameraContent(shutterKeys)
        } else {
            PermissionPrompt(
                showSettings = denied,
                onRequest = { requestPermission.launch(Manifest.permission.CAMERA) },
                onOpenSettings = {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                    )
                },
            )
        }
    }
}

@Composable
private fun CameraContent(shutterKeys: ShutterKeys) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember { CameraController(context) }
    val settings = remember { CameraSettings(context) }
    val hostView = LocalView.current

    var busy by remember { mutableStateOf(false) }
    var secondsLeft by remember { mutableIntStateOf(NO_COUNTDOWN) }
    var screenFlashLit by remember { mutableStateOf(false) }
    var shotJob by remember { mutableStateOf<Job?>(null) }

    var notice by remember { mutableStateOf<Notice?>(null) }
    var tapMark by remember { mutableStateOf<TapMark?>(null) }

    val savedText = stringResource(R.string.photo_saved)
    val failedText = stringResource(R.string.photo_failed)

    CameraLifecycle(controller)

    LaunchedEffect(notice) {
        if (notice != null) {
            delay(NOTICE_MILLIS)
            notice = null
        }
    }

    // While a countdown runs the shutter cancels it; once the capture itself has started it is ignored.
    val takePhoto: () -> Unit = {
        if (secondsLeft != NO_COUNTDOWN) {
            shotJob?.cancel()
        } else if (!busy && !controller.calibrating) {
            busy = true
            shotJob = scope.launch {
                try {
                    for (second in settings.timerSeconds downTo 1) {
                        secondsLeft = second
                        delay(MILLIS_PER_SECOND)
                    }
                    secondsLeft = NO_COUNTDOWN
                    if (controller.isFront && controller.screenFlashOn) {
                        screenFlashLit = true
                        delay(SCREEN_FLASH_LEAD_MILLIS)
                    }
                    val jpeg = controller.capture()
                    if (jpeg == null) {
                        notice = Notice(failedText)
                    } else {
                        // Saved in the background, so the shutter is free again as soon as the camera has the shot.
                        controller.saveInBackground(jpeg, controller.shotStamp) { saved ->
                            notice = Notice(if (saved) savedText else failedText)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    notice = Notice(failedText)
                } finally {
                    secondsLeft = NO_COUNTDOWN
                    screenFlashLit = false
                    busy = false
                }
            }
        }
    }

    // The volume keys are the shutter whenever this screen is showing; there is no setting for it.
    val currentShutter by rememberUpdatedState(takePhoto)
    DisposableEffect(shutterKeys) {
        shutterKeys.onPress = { currentShutter() }
        onDispose { shutterKeys.onPress = null }
    }

    ScreenFlashBrightness(lit = screenFlashLit)

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            factory = { controller.view },
            // A pinch jumps to the next lens and never rests between lenses. The gesture is only watched, not
            // consumed, so taps and the rest of the viewfinder behave as before.
            modifier = Modifier
                .fillMaxSize()
                .pinchBetweenStops { direction ->
                    if (controller.stepZoom(direction)) {
                        hostView.performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
                    }
                }
                // A tap focuses on that spot and meters the exposure for it. Also only watched, never consumed.
                .tapToFocus { position, size ->
                    if (!controller.calibrating && !controller.previewLoading && size.width > 0 && size.height > 0) {
                        controller.focusAt(position.x / size.width, position.y / size.height)
                        tapMark = TapMark(position, (tapMark?.id ?: 0) + 1)
                    }
                },
        )

        if (settings.gridOn) GridOverlay(modifier = Modifier.fillMaxSize())
        if (settings.levelOn) LevelOverlay(modifier = Modifier.fillMaxSize())

        FocusRing(focused = controller.focused, modifier = Modifier.align(Alignment.Center))

        tapMark?.let { TapFocusRing(center = it.position, focused = controller.focused) }
        LaunchedEffect(tapMark) {
            if (tapMark != null) {
                delay(TAP_RING_MILLIS)
                tapMark = null
            }
        }

        // Covers the viewfinder while the next preview starts (after a flip, or on start / resume). It sits under
        // the controls, which stay usable.
        LoadingCover(
            visible = controller.previewLoading || controller.previewFailed,
            failed = controller.previewFailed,
            modifier = Modifier.fillMaxSize(),
        )

        // Front-camera screen flash: a white sheet over the viewfinder, under the controls.
        if (screenFlashLit) Box(modifier = Modifier.fillMaxSize().background(Color.White))

        if (secondsLeft != NO_COUNTDOWN) {
            CountdownBadge(seconds = secondsLeft, modifier = Modifier.align(Alignment.Center))
        }

        notice?.let {
            NoticeBanner(
                text = it.text,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(top = 24.dp, start = 16.dp, end = 16.dp),
            )
        }

        // The lens in use cannot focus this close. The text names a lens that can, when there is one.
        if (notice == null && controller.subjectTooClose) {
            val closer = controller.closerLensStop
            NoticeBanner(
                text = if (closer != null) {
                    stringResource(R.string.too_close_try_lens, zoomLabel(closer))
                } else {
                    stringResource(R.string.too_close)
                },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(top = 24.dp, start = 16.dp, end = 16.dp),
            )
        }

        Column(modifier = Modifier.align(Alignment.BottomCenter)) {
            if (controller.zoomAvailable) {
                ZoomStopBar(
                    stops = controller.zoomStops,
                    selected = controller.zoomStop,
                    onSelect = { stop ->
                        if (stop != controller.zoomStop) {
                            controller.selectZoomStop(stop)
                            hostView.performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
                        }
                    },
                )
            }
            OptionsBar(settings = settings)
            ControlBar(
                controller = controller,
                busy = busy && secondsLeft == NO_COUNTDOWN,
                onShutter = takePhoto,
            )
        }

        // First launch on a device: the lens stops are calibrated. Everything is covered and no touch gets through
        // until they are final.
        if (controller.calibrating) {
            LoadingCover(
                visible = true,
                failed = false,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) awaitPointerEvent().changes.forEach { it.consume() }
                        }
                    },
            )
        }
    }
}

/** Starts and stops the camera with the activity lifecycle, and releases it if the screen leaves earlier. */
@Composable
private fun CameraLifecycle(controller: CameraController) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, controller) {
        val lifecycle = lifecycleOwner.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> controller.view.onStart()
                Lifecycle.Event.ON_RESUME -> controller.view.onResume()
                Lifecycle.Event.ON_PAUSE -> controller.view.onPause()
                Lifecycle.Event.ON_STOP -> controller.view.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) controller.view.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) controller.view.onStop()
        }
    }
}

/** Flip, Shutter (in the middle) and Flash (only when the active camera has one). */
@Composable
private fun ControlBar(
    controller: CameraController,
    busy: Boolean,
    onShutter: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val flashLabel = when {
        controller.isFront && controller.screenFlashOn -> R.string.screen_flash_on
        controller.isFront -> R.string.screen_flash_off
        !controller.flashUsable -> R.string.flash_unavailable
        controller.flashOn -> R.string.flash_on
        else -> R.string.flash_off
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = BAR_SCRIM_ALPHA))
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 20.dp),
    ) {
        Slot {
            ControlButton(
                label = stringResource(R.string.flip),
                description = stringResource(R.string.flip_description),
                onClick = controller::flip,
                // Off while a preview is loading, so camera swaps cannot overlap.
                enabled = !controller.previewLoading,
            )
        }
        // Three equal slots put the shutter in the middle of the screen.
        Slot { ShutterButton(busy = busy, onClick = onShutter) }
        // The slot stays reserved when there is no flash, so the other controls do not jump around.
        Slot {
            AnimatedVisibility(visible = controller.flashControlVisible) {
                ControlButton(
                    label = stringResource(flashLabel),
                    description = when {
                        controller.isFront -> stringResource(R.string.screen_flash_description)
                        !controller.flashUsable -> stringResource(R.string.flash_unavailable_description)
                        else -> null
                    },
                    onClick = controller::toggleFlash,
                    // A rear lens that does not fire the flash: the choice is kept for the next lens that does.
                    enabled = controller.isFront || controller.flashUsable,
                )
            }
        }
    }
}

/**
 * Watches for a two-finger pinch and reports one step per [PINCH_STEP_SCALE] of spread: +1 when the fingers move
 * apart (longer lens), -1 when they close (wider lens). Events are observed in the initial pass and never consumed.
 */
private fun Modifier.pinchBetweenStops(onStep: (direction: Int) -> Unit): Modifier = composed {
    val currentOnStep by rememberUpdatedState(onStep)
    pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var spread = 1f
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } >= 2) {
                    spread *= event.calculateZoom()
                    when {
                        spread >= PINCH_STEP_SCALE -> {
                            currentOnStep(+1)
                            spread = 1f
                        }
                        spread <= 1f / PINCH_STEP_SCALE -> {
                            currentOnStep(-1)
                            spread = 1f
                        }
                    }
                }
            } while (event.changes.any { it.pressed })
        }
    }
}

/**
 * Reports a single-finger tap (down and up within the touch slop and before a long press) with its position and the
 * size of the viewfinder. Like [pinchBetweenStops], events are observed in the initial pass and never consumed.
 */
private fun Modifier.tapToFocus(onTap: (position: Offset, size: IntSize) -> Unit): Modifier = composed {
    val currentOnTap by rememberUpdatedState(onTap)
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var isTap = true
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } >= 2) isTap = false
                val change = event.changes.firstOrNull { it.id == down.id }
                if (change != null) {
                    if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) isTap = false
                    if (change.uptimeMillis - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis) isTap = false
                }
            } while (event.changes.any { it.pressed })
            if (isTap) currentOnTap(down.position, size)
        }
    }
}

/** The ring shown where the viewfinder was tapped: white while the camera focuses, green once it has locked on. */
@Composable
private fun TapFocusRing(center: Offset, focused: Boolean, modifier: Modifier = Modifier) {
    val color by animateColorAsState(if (focused) FocusGreen else Color.White.copy(alpha = INDICATOR_IDLE_ALPHA), label = "tapRing")
    Canvas(
        modifier = modifier
            .offset {
                val half = TapRingDiameter.roundToPx() / 2
                IntOffset(center.x.roundToInt() - half, center.y.roundToInt() - half)
            }
            .size(TapRingDiameter),
    ) {
        val stroke = IndicatorStroke.toPx()
        drawCircle(color = color, radius = (size.minDimension - stroke) / 2, center = Offset(size.width / 2, size.height / 2), style = Stroke(width = stroke))
    }
}

/** One button per lens (for example 0.5×, 1×, 3×): the single-finger way to do what pinching does. */
@Composable
private fun ZoomStopBar(stops: List<Float>, selected: Float, onSelect: (Float) -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = BAR_SCRIM_ALPHA))
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .selectableGroup(),
    ) {
        stops.forEach { stop ->
            val isSelected = stop == selected
            val label = zoomLabel(stop)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = ZoomStopMinSize, minHeight = ZoomStopMinSize)
                    .clip(CircleShape)
                    .background(
                        if (isSelected) {
                            Color.White.copy(alpha = ZOOM_SELECTED_CONTAINER_ALPHA)
                        } else {
                            Color.White.copy(alpha = ZOOM_IDLE_CONTAINER_ALPHA)
                        },
                    )
                    .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onSelect(stop) })
                    .padding(horizontal = 12.dp)
                    .semantics { contentDescription = label },
            ) {
                Text(
                    text = label,
                    maxLines = 1,
                    color = if (isSelected) Color.Black else Color.White,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

/** 0.5 -> "0.5×", 3.0 -> "3×". */
@Composable
private fun zoomLabel(ratio: Float): String =
    if (ratio == ratio.toInt().toFloat()) {
        stringResource(R.string.zoom_stop_whole, ratio.toInt())
    } else {
        stringResource(R.string.zoom_stop_fraction, ratio)
    }

/** Timer and Grid (text buttons that state their setting) and Level (an icon-only switch). */
@Composable
private fun OptionsBar(settings: CameraSettings) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = BAR_SCRIM_ALPHA))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Slot {
            ControlButton(
                label = if (settings.timerSeconds == TIMER_OFF) {
                    stringResource(R.string.timer_off)
                } else {
                    stringResource(R.string.timer_seconds, settings.timerSeconds)
                },
                onClick = settings::cycleTimer,
            )
        }
        Slot {
            ControlButton(
                label = stringResource(if (settings.gridOn) R.string.grid_on else R.string.grid_off),
                onClick = settings::toggleGrid,
            )
        }
        Slot {
            LevelButton(on = settings.levelOn, onToggle = settings::toggleLevel)
        }
    }
}

/** Full screen brightness while the front-camera screen flash is lit; the user's own setting returns afterwards. */
@Composable
private fun ScreenFlashBrightness(lit: Boolean) {
    val window = LocalContext.current.findActivity()?.window
    DisposableEffect(lit, window) {
        if (lit && window != null) {
            window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL }
        }
        onDispose {
            if (lit && window != null) {
                window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Black cover shown while [visible]: a spinner while a camera loads, or a message when it [failed] to start (the
 * Flip button is enabled then). Announced to screen readers either way.
 */
@Composable
private fun LoadingCover(visible: Boolean, failed: Boolean, modifier: Modifier = Modifier) {
    val description = stringResource(if (failed) R.string.camera_failed else R.string.camera_loading)
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(LOADING_FADE_MILLIS)),
        exit = fadeOut(tween(LOADING_FADE_MILLIS)),
        modifier = modifier,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .semantics { liveRegion = LiveRegionMode.Polite; contentDescription = description },
        ) {
            if (failed) {
                Text(
                    text = description,
                    color = Color.White,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(32.dp),
                )
            } else {
                CircularProgressIndicator(
                    color = Color.White,
                    strokeWidth = LoadingIndicatorStroke,
                    modifier = Modifier.size(LoadingIndicatorSize),
                )
            }
        }
    }
}

/** Focus indicator: white while searching, green once autofocus has locked on. Small so it never hides the subject. */
@Composable
private fun FocusRing(focused: Boolean, modifier: Modifier = Modifier) {
    val color by animateColorAsState(if (focused) FocusGreen else Color.White.copy(alpha = INDICATOR_IDLE_ALPHA), label = "focusRing")
    Canvas(modifier = modifier.size(FocusRingDiameter)) {
        val stroke = IndicatorStroke.toPx()
        // Inset by half the stroke so the outline stays inside the canvas and the ring measures exactly its diameter.
        drawCircle(color = color, radius = (size.minDimension - stroke) / 2, center = Offset(size.width / 2, size.height / 2), style = Stroke(width = stroke))
    }
}

@Composable
private fun RowScope.Slot(content: @Composable () -> Unit) {
    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun ControlButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = Color.White.copy(alpha = 0.16f),
            contentColor = Color.White,
            disabledContainerColor = Color.White.copy(alpha = DISABLED_CONTAINER_ALPHA),
            disabledContentColor = Color.White.copy(alpha = DISABLED_CONTENT_ALPHA),
        ),
        contentPadding = PaddingValues(horizontal = 12.dp),
        modifier = if (description == null) modifier else modifier.semantics { contentDescription = description },
    ) {
        Text(text = label, maxLines = 1, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun ShutterButton(busy: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.shutter)
    Box(
        modifier = modifier
            .size(76.dp)
            .border(4.dp, Color.White, CircleShape)
            .padding(7.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = if (busy) 0.4f else 1f))
            .clickable(enabled = !busy, onClickLabel = label, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
    )
}

@Composable
private fun NoticeBanner(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = Color.White,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
        modifier = modifier
            .clip(RoundedCornerShape(24.dp))
            .background(Color.Black.copy(alpha = 0.7f))
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun PermissionPrompt(showSettings: Boolean, onRequest: () -> Unit, onOpenSettings: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(32.dp),
    ) {
        Text(
            text = stringResource(R.string.permission_needed),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onRequest) { Text(stringResource(R.string.permission_allow)) }
        if (showSettings) {
            TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.permission_settings)) }
        }
    }
}

private fun Context.hasCameraPermission(): Boolean =
    checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
