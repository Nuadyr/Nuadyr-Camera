package io.github.nuadyr.camera

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private val HqButtonSize = 48.dp
private val HqGlyphSize = 24.dp

private const val HQ_ON_CONTAINER_ALPHA = 0.32f
private const val HQ_OFF_CONTAINER_ALPHA = 0.16f
private const val HQ_ON_GLYPH_ALPHA = 1f
private const val HQ_OFF_GLYPH_ALPHA = 0.6f
private const val HQ_UNAVAILABLE_ALPHA = 0.3f

/**
 * Icon-only switch for full-resolution photos. The icon is the vector `ic_hq` (an SVG-style path: a frame holding the
 * letters H and Q); "off" is the same icon dimmed, and "not offered by this phone" is dimmer still and cannot be
 * switched. It is only shown while the main lens (1x) is selected, because that is the one lens HQ applies to. Press
 * and hold shows a tooltip, which also says why the button is dimmed when the phone has no such mode.
 */
@Composable
fun HqButton(on: Boolean, available: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val name = stringResource(R.string.hq)
    val tooltip = stringResource(if (available) R.string.hq_tooltip else R.string.hq_unavailable_tooltip)
    val lit = on && available
    HoldTooltip(title = name, text = tooltip, modifier = modifier) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(HqButtonSize)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = if (lit) HQ_ON_CONTAINER_ALPHA else HQ_OFF_CONTAINER_ALPHA))
                .toggleable(value = lit, enabled = available, role = Role.Switch, onValueChange = { onToggle() })
                .semantics { contentDescription = name },
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_hq),
                contentDescription = null,
                tint = Color.White.copy(
                    alpha = when {
                        !available -> HQ_UNAVAILABLE_ALPHA
                        on -> HQ_ON_GLYPH_ALPHA
                        else -> HQ_OFF_GLYPH_ALPHA
                    },
                ),
                modifier = Modifier.size(HqGlyphSize),
            )
        }
    }
}
