package io.github.nuadyr.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

private const val GRID_DIVISIONS = 3
private const val GRID_ALPHA = 0.4f
private val GridStroke = 1.dp

private const val LEVEL_TOLERANCE_DEGREES = 1f
private const val TILT_STEPS_PER_DEGREE = 10f
private const val HALF = 0.5f

/** Past this share of gravity lying across the screen plane the phone is too flat for a horizon to mean anything. */
private const val LEVEL_FLAT_FRACTION = 0.5f
private const val SCRIM_ALPHA = 0.5f

/** Shared by the focus ring and the level so the two read as one set: same hairline stroke, same idle tint. */
internal val IndicatorStroke = 1.5.dp
internal const val INDICATOR_IDLE_ALPHA = 0.85f

/** The focus ring sits at the centre of the horizon, in the gap the level line leaves for it. */
internal val FocusRingDiameter = 12.dp

private val LevelHalfLength = 56.dp
private val LevelHalfGap = 14.dp
private val LevelLabelOffset = 30.dp
private val LevelLabelPaddingH = 6.dp
private val LevelLabelPaddingV = 1.dp
private val LevelLabelCorner = 8.dp

private val CountdownSize = 120.dp

/** Rule-of-thirds lines. */
@Composable
fun GridOverlay(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val color = Color.White.copy(alpha = GRID_ALPHA)
        val stroke = GridStroke.toPx()
        for (i in 1 until GRID_DIVISIONS) {
            val x = size.width * i / GRID_DIVISIONS
            val y = size.height * i / GRID_DIVISIONS
            drawLine(color, Offset(x, 0f), Offset(x, size.height), stroke)
            drawLine(color, Offset(0f, y), Offset(size.width, y), stroke)
        }
    }
}

/**
 * Horizon hairline, split around the focus ring, that counter-rotates against the phone's roll so it stays parallel
 * to the real horizon. It turns green (and the readout reaches 0.0°) within [LEVEL_TOLERANCE_DEGREES]. Hidden when
 * the phone lies too flat. Reads the gravity sensor only while composed; no permission needed.
 */
@Composable
fun LevelOverlay(modifier: Modifier = Modifier) {
    val tilt by rememberTiltDegrees()
    val current = tilt ?: return
    val isLevel = abs(current) <= LEVEL_TOLERANCE_DEGREES
    val color = if (isLevel) FocusGreen else Color.White.copy(alpha = INDICATOR_IDLE_ALPHA)

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val centre = Offset(size.width * HALF, size.height * HALF)
            val gap = LevelHalfGap.toPx()
            val reach = LevelHalfLength.toPx()
            val stroke = IndicatorStroke.toPx()
            // Two short hairline segments either side of the focus ring, turned together against the phone's roll.
            rotate(degrees = current, pivot = centre) {
                drawLine(color, Offset(centre.x - reach, centre.y), Offset(centre.x - gap, centre.y), stroke, StrokeCap.Round)
                drawLine(color, Offset(centre.x + gap, centre.y), Offset(centre.x + reach, centre.y), stroke, StrokeCap.Round)
            }
        }
        // The number is the non-colour cue for "level".
        Text(
            text = stringResource(R.string.level_degrees, current),
            color = color,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier
                .offset(y = LevelLabelOffset)
                .clip(RoundedCornerShape(LevelLabelCorner))
                .background(Color.Black.copy(alpha = SCRIM_ALPHA))
                .padding(horizontal = LevelLabelPaddingH, vertical = LevelLabelPaddingV),
        )
    }
}

/** Big number counting down to the shutter. Announced to screen readers as it changes. */
@Composable
fun CountdownBadge(seconds: Int, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(CountdownSize)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = SCRIM_ALPHA)),
    ) {
        Text(
            text = seconds.toString(),
            color = Color.White,
            style = MaterialTheme.typography.displayLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** Roll of the phone in degrees, to rotate the horizon by; null when there is no sensor or the phone is too flat. */
@Composable
private fun rememberTiltDegrees(): State<Float?> {
    val context = LocalContext.current
    val tilt = remember { mutableStateOf<Float?>(null) }
    DisposableEffect(context) {
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                // The readout shows tenths of a degree, so a smaller change would redraw the same picture; the
                // state only changes (and the overlay only recomposes) when a tenth does.
                tilt.value = LevelMath.tiltDegrees(event.values[0], event.values[1], event.values[2])
                    ?.let { Math.round(it * TILT_STEPS_PER_DEGREE) / TILT_STEPS_PER_DEGREE }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (manager != null && sensor != null) manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { manager?.unregisterListener(listener) }
    }
    return tilt
}

internal object LevelMath {
    /**
     * Clockwise degrees to rotate a screen-space line so it stays level, from gravity in device axes (x right, y up the
     * screen, z out of it). Folded so an upside-down portrait phone reads the same as an upright one.
     */
    fun tiltDegrees(x: Float, y: Float, z: Float): Float? {
        val magnitude = sqrt(x * x + y * y + z * z)
        if (magnitude == 0f || hypot(x, y) < magnitude * LEVEL_FLAT_FRACTION) return null
        val sign = if (y < 0f) -1f else 1f
        return Math.toDegrees(atan2(x * sign, y * sign).toDouble()).toFloat()
    }
}
