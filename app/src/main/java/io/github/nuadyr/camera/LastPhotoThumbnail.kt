package io.github.nuadyr.camera

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private val ThumbnailSize = 56.dp
private val ThumbnailShape = RoundedCornerShape(10.dp)
private val SpinnerSize = 22.dp
private val BadgeSize = 18.dp

/** The fly-in: from the middle of the viewfinder, at this many times its size, to the corner. */
private const val FLY_IN_MILLIS = 320
private const val FLY_IN_START_SCALE = 3f

/** The scrim over a thumbnail whose photo is still being saved. */
private const val SAVING_SCRIM_ALPHA = 0.45f

/** Counts above this show as "9+" on the badge. */
private const val BADGE_MAX = 9

/**
 * The photo last taken, as the UI knows it. [image] is its thumbnail, set when it has been decoded from the camera's
 * JPEG; [uri] is where the saved photo can be opened, set when the save has finished (still null while it runs, and
 * when it failed).
 */
@Stable
class LastPhoto(val id: Int) {
    var image by mutableStateOf<ImageBitmap?>(null)
    var uri by mutableStateOf<Uri?>(null)
}

/**
 * The thumbnail of the last photo, in a corner of the viewfinder. It flies in from the middle of the screen when a
 * new photo arrives. While any save is running ([saving] is the number of them, queued ones included) it carries a
 * spinner, and a count when more than one is running, so overlapping saves do not replace each other's message. A tap
 * opens the saved photo once it has been saved.
 */
@Composable
fun LastPhotoThumbnail(
    photo: LastPhoto,
    saving: Int,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val image = photo.image ?: return
    val progress = remember(photo.id) { Animatable(0f) }
    LaunchedEffect(photo.id) {
        progress.animateTo(1f, tween(FLY_IN_MILLIS, easing = FastOutSlowInEasing))
    }

    // Where the thumbnail rests, so the fly-in can start from the middle of the screen whatever the insets are.
    var center by remember { mutableStateOf(Offset.Unspecified) }
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val screenCenter = with(density) {
        Offset(configuration.screenWidthDp.dp.toPx() / 2f, configuration.screenHeightDp.dp.toPx() / 2f)
    }

    val description = if (saving > 0) {
        stringResource(R.string.last_photo_saving, saving)
    } else {
        stringResource(R.string.last_photo)
    }
    val openLabel = stringResource(R.string.last_photo_open)

    Box(
        modifier = modifier
            .size(ThumbnailSize)
            .onGloballyPositioned { coordinates ->
                center = coordinates.positionInRoot() +
                    Offset(coordinates.size.width / 2f, coordinates.size.height / 2f)
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = progress.value
                    val from = if (center.isSpecified) screenCenter - center else Offset.Zero
                    translationX = from.x * (1f - p)
                    translationY = from.y * (1f - p)
                    val scale = FLY_IN_START_SCALE + (1f - FLY_IN_START_SCALE) * p
                    scaleX = scale
                    scaleY = scale
                    alpha = (p * 4f).coerceAtMost(1f)
                }
                .clip(ThumbnailShape)
                .border(2.dp, Color.White, ThumbnailShape)
                .clickable(enabled = photo.uri != null, onClickLabel = openLabel, role = Role.Button, onClick = onOpen)
                .semantics { contentDescription = description },
        ) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (saving > 0) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = SAVING_SCRIM_ALPHA)),
                ) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(SpinnerSize),
                    )
                }
                if (saving > 1) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(2.dp)
                            .size(BadgeSize)
                            .background(Color.White, CircleShape),
                    ) {
                        Text(
                            text = if (saving > BADGE_MAX) "$BADGE_MAX+" else saving.toString(),
                            color = Color.Black,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }
}

/** Opens a saved photo in the gallery app. Does nothing when no app can show it. */
fun openInGallery(context: Context, uri: Uri) {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, "image/jpeg")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
    }
}
