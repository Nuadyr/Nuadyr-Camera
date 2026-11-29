package io.github.nuadyr.camera

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val NOTICE_MILLIS = 2_500L

private const val MILLIS_PER_SECOND = 1_000L

/** Front-camera screen flash: time for the white screen to light the face and for auto exposure to settle. */
private const val SCREEN_FLASH_LEAD_MILLIS = 400L

private const val NO_COUNTDOWN = 0

private const val BAR_SCRIM_ALPHA = 0.4f

/** Autofocus can flip between focused and searching quickly; wait this long before bringing the controls back. */
private const val CONTROLS_RETURN_DELAY_MILLIS = 400L

/** The controls only go away once focus has held this long without a break, so they do not vanish at every blink. */
private const val CONTROLS_HIDE_DELAY_MILLIS = 1_000L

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

    var busy by remember { mutableStateOf(false) }
    var secondsLeft by remember { mutableIntStateOf(NO_COUNTDOWN) }
    var screenFlashLit by remember { mutableStateOf(false) }
    var shotJob by remember { mutableStateOf<Job?>(null) }

    // Once autofocus has stayed green for a second only the shutter stays; the other controls return shortly after
    // focus is lost. Losing focus restarts the wait, so only continuous focus hides them.
    var controlsHidden by remember { mutableStateOf(false) }
    LaunchedEffect(controller.focused) {
        if (controller.focused) {
            delay(CONTROLS_HIDE_DELAY_MILLIS)
            controlsHidden = true
        } else {
            delay(CONTROLS_RETURN_DELAY_MILLIS)
            controlsHidden = false
        }
    }

    var notice by remember { mutableStateOf<Notice?>(null) }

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
        } else if (!busy) {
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
                    notice = if (jpeg == null) {
                        Notice(failedText)
                    } else {
                        withContext(Dispatchers.IO) { PhotoStore.save(context, jpeg) }
                        Notice(savedText)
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
        AndroidView(factory = { controller.view }, modifier = Modifier.fillMaxSize())

        if (settings.gridOn) GridOverlay(modifier = Modifier.fillMaxSize())
        if (settings.levelOn) LevelOverlay(modifier = Modifier.fillMaxSize())

        FocusRing(focused = controller.focused, modifier = Modifier.align(Alignment.Center))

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

        Column(modifier = Modifier.align(Alignment.BottomCenter)) {
            AnimatedVisibility(visible = !controlsHidden) {
                OptionsBar(settings = settings)
            }
            ControlBar(
                controller = controller,
                busy = busy && secondsLeft == NO_COUNTDOWN,
                controlsHidden = controlsHidden,
                onShutter = takePhoto,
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

/**
 * Flip, Shutter (in the middle) and Flash (only when the active camera has one). While [controlsHidden] only the
 * shutter remains, in the same place, so it never moves under the thumb.
 */
@Composable
private fun ControlBar(
    controller: CameraController,
    busy: Boolean,
    controlsHidden: Boolean,
    onShutter: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrim by animateColorAsState(Color.Black.copy(alpha = if (controlsHidden) 0f else BAR_SCRIM_ALPHA), label = "scrim")
    val flashLabel = when {
        controller.isFront && controller.screenFlashOn -> R.string.screen_flash_on
        controller.isFront -> R.string.screen_flash_off
        controller.flashOn -> R.string.flash_on
        else -> R.string.flash_off
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .background(scrim)
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 20.dp),
    ) {
        Slot {
            AnimatedVisibility(visible = !controlsHidden) {
                ControlButton(
                    label = stringResource(R.string.flip),
                    description = stringResource(R.string.flip_description),
                    onClick = controller::flip,
                )
            }
        }
        // Three equal slots put the shutter in the middle of the screen.
        Slot { ShutterButton(busy = busy, onClick = onShutter) }
        // The slot stays reserved when there is no flash, so the other controls do not jump around.
        Slot {
            AnimatedVisibility(visible = controller.flashControlVisible && !controlsHidden) {
                ControlButton(
                    label = stringResource(flashLabel),
                    description = if (controller.isFront) stringResource(R.string.screen_flash_description) else null,
                    onClick = controller::toggleFlash,
                )
            }
        }
    }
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
) {
    FilledTonalButton(
        onClick = onClick,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = Color.White.copy(alpha = 0.16f),
            contentColor = Color.White,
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
