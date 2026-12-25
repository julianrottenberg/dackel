package nod.client.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import nod.client.R
import nod.client.logic.ConnectionState
import nod.client.logic.FaceLogic
import nod.client.logic.FaceMood
import nod.client.logic.HelperLook
import nod.client.model.Artifact
import nod.client.model.Bot
import nod.client.ui.components.BarIcon
import nod.client.ui.components.Face
import nod.client.ui.components.NodFace
import nod.client.ui.components.faceColor

/** Nod's face, or the one the owner gave a helper. */
@Composable
internal fun ChatFace(
    controller: NodController,
    bot: Bot?,
    mood: FaceMood,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    if (bot == null) {
        NodFace(mood, size, modifier)
        return
    }
    when (val look = remember(bot.avatar, bot.id) { FaceLogic.lookOf(bot.avatar, bot.id) }) {
        is HelperLook.Drawn -> Face(look.shape, look.tone, mood, size, modifier)
        is HelperLook.Emoji -> Box(
            modifier = modifier.size(size).background(faceColor(look.tone).copy(alpha = 0.45f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            val textSize = with(LocalDensity.current) { (size * 0.52f).toSp() }
            Text(look.emoji, fontSize = textSize, lineHeight = textSize, modifier = Modifier.clearAndSetSemantics { })
        }
        is HelperLook.Picture -> {
            val picture = rememberPicture(controller, look.artifactId)
            if (picture is Picture.Ready) {
                Image(
                    bitmap = remember(picture) { picture.bitmap.asImageBitmap() },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = modifier.size(size).clip(CircleShape),
                )
            } else {
                Face(look.fallback.shape, look.fallback.tone, mood, size, modifier)
            }
        }
    }
}

internal sealed interface Picture {
    data object Loading : Picture
    data class Failed(val retry: () -> Unit) : Picture
    data class Ready(val bitmap: Bitmap) : Picture
}

@Composable
internal fun rememberPicture(controller: NodController, artifactId: String, known: Artifact? = null): Picture {
    var picture by remember(artifactId) {
        mutableStateOf(AttachmentImageCache.get(artifactId)?.let { Picture.Ready(it) } ?: Picture.Loading)
    }
    var attempt by remember(artifactId) { mutableIntStateOf(0) }
    // A picture that did not arrive is tried again as soon as Nod can be reached.
    val online = controller.connectionState is ConnectionState.Connected
    LaunchedEffect(artifactId, online, attempt) {
        if (picture is Picture.Ready) return@LaunchedEffect
        picture = Picture.Loading
        picture = controller.library.loadPicture(artifactId, known)?.let { Picture.Ready(it) } ?: Picture.Failed { attempt++ }
    }
    return picture
}

/** A picture in a chat. A tap shows it on the whole screen. */
@Composable
internal fun ChatPicture(
    controller: NodController,
    artifactId: String,
    name: String,
    modifier: Modifier = Modifier,
    known: Artifact? = null,
    shape: Shape = MaterialTheme.shapes.large,
    maxHeight: Dp = 340.dp,
) {
    var open by rememberSaveable(artifactId) { mutableStateOf(false) }
    val retryLabel = stringResource(R.string.retry)
    when (val picture = rememberPicture(controller, artifactId, known)) {
        Picture.Loading -> Box(
            modifier = modifier
                .size(width = 220.dp, height = 140.dp)
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) { CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp) }
        is Picture.Failed -> Surface(
            onClick = picture.retry,
            modifier = modifier.semantics { onClick(label = retryLabel, action = null) },
            shape = shape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ) {
            Text(
                text = stringResource(R.string.attachment_load_failed),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            )
        }
        is Picture.Ready -> {
            val image = remember(picture) { picture.bitmap.asImageBitmap() }
            Image(
                bitmap = image,
                contentDescription = name.ifBlank { null },
                contentScale = ContentScale.Fit,
                modifier = modifier
                    .widthIn(max = 420.dp)
                    .heightIn(max = maxHeight)
                    .clip(shape)
                    .clickable(onClickLabel = stringResource(R.string.attachment_view_fullscreen)) { open = true },
            )
            if (open) FullScreenPicture(picture.bitmap, name) { open = false }
        }
    }
}

@Composable
private fun FullScreenPicture(bitmap: Bitmap, name: String, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var zoom by remember { mutableFloatStateOf(1f) }
        var shift by remember { mutableStateOf(Offset.Zero) }
        var frame by remember { mutableStateOf(IntSize.Zero) }
        val gestures = rememberTransformableState { center, change, pan, _ ->
            val before = zoom
            zoom = (zoom * change).coerceIn(1f, 6f)
            // What lies between the fingers stays there.
            val from = if (center.isSpecified) center - Offset(frame.width / 2f, frame.height / 2f) else Offset.Zero
            val next = from - (from - shift) * (zoom / before) + pan
            // The picture stays on the screen, however far the fingers go.
            val roomX = frame.width * (zoom - 1) / 2
            val roomY = frame.height * (zoom - 1) / 2
            shift = Offset(next.x.coerceIn(-roomX, roomX), next.y.coerceIn(-roomY, roomY))
        }
        Box(Modifier.fillMaxSize().background(Color.Black).onSizeChanged { frame = it }) {
            Image(
                bitmap = remember(bitmap) { bitmap.asImageBitmap() },
                contentDescription = name.ifBlank { null },
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .transformable(gestures)
                    .graphicsLayer {
                        scaleX = zoom
                        scaleY = zoom
                        translationX = shift.x
                        translationY = shift.y
                    },
            )
            BarIcon(
                icon = R.drawable.ic_close,
                label = stringResource(R.string.close),
                onClick = onClose,
                tint = Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .safeDrawingPadding()
                    .padding(12.dp)
                    .background(Color.Black.copy(alpha = 0.5f), CircleShape),
            )
        }
    }
}
