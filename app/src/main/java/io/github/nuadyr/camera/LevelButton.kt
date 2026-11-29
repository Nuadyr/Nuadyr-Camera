package io.github.nuadyr.camera

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.RichTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Touch target of an icon-only control. */
private val IconButtonSize = 48.dp
private val GlyphSize = 24.dp

private const val ON_CONTAINER_ALPHA = 0.32f
private const val OFF_CONTAINER_ALPHA = 0.16f
private const val ON_GLYPH_ALPHA = 1f
private const val OFF_GLYPH_ALPHA = 0.6f

/** How long a long-press tooltip stays up before it closes by itself. */
private const val TOOLTIP_VISIBLE_MILLIS = 3_500L

// The glyph is drawn on a 24 x 24 grid and scaled to the canvas.
private const val GRID = 24f
private const val GLYPH_STROKE = 1.8f
private const val BODY_LEFT = 2f
private const val BODY_TOP = 7.5f
private const val BODY_WIDTH = 20f
private const val BODY_HEIGHT = 9f
private const val BODY_CORNER = 2.5f
private const val VIAL_LEFT_X = 9f
private const val VIAL_RIGHT_X = 15f
private const val BUBBLE_CENTRE = 12f
private const val BUBBLE_RADIUS = 1.9f
private const val SLASH_NEAR = 3.5f
private const val SLASH_FAR = 20.5f

/**
 * Icon-only switch for the level overlay. The icon is a spirit level (a bar with a bubble in its vial), a symbol that
 * needs no words; "off" is the same icon dimmed and struck through. Press and hold shows a tooltip with the name and a
 * one-line description.
 */
@Composable
fun LevelButton(on: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val name = stringResource(R.string.level)
    HoldTooltip(title = name, text = stringResource(R.string.level_tooltip), modifier = modifier) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(IconButtonSize)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = if (on) ON_CONTAINER_ALPHA else OFF_CONTAINER_ALPHA))
                .toggleable(value = on, role = Role.Switch, onValueChange = { onToggle() })
                .semantics { contentDescription = name },
        ) {
            LevelGlyph(on = on)
        }
    }
}

@Composable
private fun LevelGlyph(on: Boolean, modifier: Modifier = Modifier) {
    val tint = Color.White.copy(alpha = if (on) ON_GLYPH_ALPHA else OFF_GLYPH_ALPHA)
    Canvas(modifier = modifier.size(GlyphSize)) {
        val unit = size.minDimension / GRID
        val stroke = GLYPH_STROKE * unit
        // The level's body.
        drawRoundRect(
            color = tint,
            topLeft = Offset(BODY_LEFT * unit, BODY_TOP * unit),
            size = Size(BODY_WIDTH * unit, BODY_HEIGHT * unit),
            cornerRadius = CornerRadius(BODY_CORNER * unit),
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        // The vial: two marks around the centre, with the bubble between them.
        drawLine(tint, Offset(VIAL_LEFT_X * unit, BODY_TOP * unit), Offset(VIAL_LEFT_X * unit, (BODY_TOP + BODY_HEIGHT) * unit), stroke)
        drawLine(tint, Offset(VIAL_RIGHT_X * unit, BODY_TOP * unit), Offset(VIAL_RIGHT_X * unit, (BODY_TOP + BODY_HEIGHT) * unit), stroke)
        drawCircle(color = tint, radius = BUBBLE_RADIUS * unit, center = Offset(BUBBLE_CENTRE * unit, BUBBLE_CENTRE * unit))
        if (!on) {
            drawLine(tint, Offset(SLASH_NEAR * unit, SLASH_FAR * unit), Offset(SLASH_FAR * unit, SLASH_NEAR * unit), stroke, StrokeCap.Round)
        }
    }
}

/**
 * Wraps an icon-only control so that pressing and holding it opens a small popover with the control's [title] and a
 * very short [text]. A plain tap still reaches the control. The popover closes by itself after a few seconds.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HoldTooltip(title: String, text: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val state = rememberTooltipState(isPersistent = true)
    LaunchedEffect(state.isVisible) {
        if (state.isVisible) {
            delay(TOOLTIP_VISIBLE_MILLIS)
            state.dismiss()
        }
    }
    TooltipBox(
        positionProvider = TooltipDefaults.rememberRichTooltipPositionProvider(),
        tooltip = {
            RichTooltip(title = { Text(title) }) { Text(text) }
        },
        state = state,
        modifier = modifier,
        content = content,
    )
}
