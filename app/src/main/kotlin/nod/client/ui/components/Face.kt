package nod.client.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import nod.client.R
import nod.client.logic.FaceMood
import nod.client.logic.FaceShape
import nod.client.logic.FaceTone
import nod.client.ui.theme.tones

@Composable
fun faceColor(tone: FaceTone): Color = when (tone) {
    FaceTone.SUNFLOWER -> MaterialTheme.tones.nod
    FaceTone.PINK -> Color(0xFFFF9DB4)
    FaceTone.TANGERINE -> Color(0xFFFF9B62)
    FaceTone.BUTTER -> Color(0xFFF3DC8B)
    FaceTone.LEAF -> Color(0xFF9FCC62)
    FaceTone.MINT -> Color(0xFF7FD9BE)
    FaceTone.SKY -> Color(0xFF8CC2F5)
    FaceTone.IRIS -> Color(0xFFB8A7F3)
    FaceTone.INK -> Color(0xFF9AA9B4)
}

/**
 * A drawn face, the one thing in this app that moves by itself: it nods while its owner
 * works. Android's "remove animations" setting stops it. Decoration only, so screen readers
 * skip it and the state is always written next to it as well.
 */
@Composable
fun Face(
    shape: FaceShape,
    tone: FaceTone,
    mood: FaceMood,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val color = faceColor(tone)
    val ink = MaterialTheme.tones.nodInk
    val sleeping = lerp(color, MaterialTheme.colorScheme.surfaceVariant, 0.55f)
    val body = remember(shape) { bodyPath(shape) }
    val nod = if (mood == FaceMood.WORKING) nodding() else 0f
    Canvas(modifier.size(size)) {
        val unit = this.size.minDimension / UNIT
        scale(unit, unit, Offset.Zero) {
            translate(top = nod * 5f) {
                val fill = if (mood == FaceMood.ASLEEP) sleeping else color
                drawPath(body, fill)
                if (shape in roundedByStroke) {
                    drawPath(body, fill, style = Stroke(width = 12f, join = StrokeJoin.Round, cap = StrokeCap.Round))
                }
                translate(top = nod * 4f) { features(shape, mood, ink) }
            }
        }
    }
}

/** Nod itself. */
@Composable
fun NodFace(mood: FaceMood, size: Dp, modifier: Modifier = Modifier) =
    Face(FaceShape.BUBBLE, FaceTone.SUNFLOWER, mood, size, modifier)

/** The app's own mark, as on its icon. It rises and falls like a boat on the water while the app is [working]. */
@Composable
fun AppFace(working: Boolean, size: Dp, modifier: Modifier = Modifier) {
    val nod = if (working) nodding() else 0f
    Box(
        modifier.size(size).clip(RoundedCornerShape(percent = 24)).background(colorResource(R.color.ic_launcher_background)),
        contentAlignment = Alignment.Center,
    ) {
        // A launcher icon keeps a wide margin that is of no use here.
        Image(
            painter = painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = null,
            modifier = Modifier.requiredSize(size * 1.25f).graphicsLayer { translationY = nod * this.size.height * 0.05f },
        )
    }
}

@Composable
private fun nodding(): Float {
    val transition = rememberInfiniteTransition(label = "nod")
    val value by transition.animateFloat(
        initialValue = 0f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = keyframes {
                durationMillis = 1_700
                0f at 0 using FastOutSlowInEasing
                1f at 260 using FastOutSlowInEasing
                0f at 520 using FastOutSlowInEasing
                1f at 780 using FastOutSlowInEasing
                0f at 1_060
                0f at 1_700
            },
            repeatMode = RepeatMode.Restart,
        ),
        label = "nod",
    )
    return value
}

private const val UNIT = 100f
private val roundedByStroke = setOf(FaceShape.CRYSTAL, FaceShape.EARS)

private data class Eyes(val left: Offset, val right: Offset, val scale: Float = 1f)

private fun eyesOf(shape: FaceShape): Eyes = when (shape) {
    FaceShape.BUBBLE -> Eyes(Offset(35f, 43f), Offset(65f, 43f), 1.1f)
    FaceShape.BALL -> Eyes(Offset(35f, 48f), Offset(65f, 48f))
    FaceShape.DROP -> Eyes(Offset(36f, 62f), Offset(64f, 62f))
    FaceShape.GHOST -> Eyes(Offset(36f, 44f), Offset(64f, 44f))
    FaceShape.HEART -> Eyes(Offset(35f, 42f), Offset(65f, 42f))
    FaceShape.FLOWER -> Eyes(Offset(38f, 50f), Offset(62f, 50f), 0.9f)
    FaceShape.CRYSTAL -> Eyes(Offset(36f, 49f), Offset(64f, 49f))
    FaceShape.EARS -> Eyes(Offset(35f, 56f), Offset(65f, 56f))
    FaceShape.FROG -> Eyes(Offset(29f, 29f), Offset(71f, 29f), 0.95f)
    FaceShape.BEAK -> Eyes(Offset(34f, 42f), Offset(66f, 42f), 0.95f)
}

private fun DrawScope.features(shape: FaceShape, mood: FaceMood, ink: Color) {
    val eyes = eyesOf(shape)
    for (center in listOf(eyes.left, eyes.right)) eye(center, mood, ink, eyes.scale)
    if (shape == FaceShape.BEAK) {
        val beak = Path().apply {
            moveTo(40f, 54f)
            lineTo(60f, 54f)
            lineTo(50f, 64f)
            close()
        }
        drawPath(beak, BeakColor)
        drawPath(beak, BeakColor, style = Stroke(width = 6f, join = StrokeJoin.Round))
    }
}

private fun DrawScope.eye(center: Offset, mood: FaceMood, ink: Color, scale: Float) {
    val line = Stroke(width = 6.5f * scale, cap = StrokeCap.Round)
    when (mood) {
        FaceMood.IDLE -> {
            val size = Size(11f * scale, 15f * scale)
            drawRoundRect(
                color = ink,
                topLeft = center - Offset(size.width / 2, size.height / 2),
                size = size,
                cornerRadius = CornerRadius(size.width / 2),
            )
        }
        FaceMood.NEEDS_YOU -> {
            drawCircle(ink, radius = 10.5f * scale, center = center)
            drawCircle(Color.White, radius = 3.4f * scale, center = center + Offset(3.2f, -3.6f) * scale)
        }
        // Lids down, looking at the work in front of it.
        FaceMood.WORKING, FaceMood.ASLEEP -> drawArc(
            color = ink,
            startAngle = 15f,
            sweepAngle = 150f,
            useCenter = false,
            topLeft = center - Offset(9f, 9f) * scale,
            size = Size(18f, 15f) * scale,
            style = line,
        )
        FaceMood.FAILED -> drawLine(
            color = ink,
            start = center - Offset(7.5f, 0f) * scale,
            end = center + Offset(7.5f, 0f) * scale,
            strokeWidth = 6.5f * scale,
            cap = StrokeCap.Round,
        )
    }
}

private val BeakColor = Color(0xFFE8792B)

private fun bodyPath(shape: FaceShape): Path = Path().apply {
    fillType = PathFillType.NonZero
    when (shape) {
        FaceShape.BUBBLE -> {
            addRoundRect(RoundRect(Rect(6f, 8f, 94f, 80f), CornerRadius(30f)))
            moveTo(18f, 66f)
            lineTo(20f, 90f)
            quadraticTo(20.5f, 95f, 25f, 92f)
            lineTo(48f, 78f)
            close()
        }
        FaceShape.BALL, FaceShape.BEAK -> addOval(Rect(6f, 6f, 94f, 94f))
        FaceShape.DROP -> {
            moveTo(50f, 3f)
            cubicTo(58f, 3f, 93f, 36f, 93f, 61f)
            cubicTo(93f, 82f, 75f, 97f, 50f, 97f)
            cubicTo(25f, 97f, 7f, 82f, 7f, 61f)
            cubicTo(7f, 36f, 42f, 3f, 50f, 3f)
            close()
        }
        FaceShape.GHOST -> {
            moveTo(9f, 47f)
            cubicTo(9f, 22f, 27f, 5f, 50f, 5f)
            cubicTo(73f, 5f, 91f, 22f, 91f, 47f)
            lineTo(91f, 88f)
            quadraticTo(91f, 97f, 83f, 92f)
            quadraticTo(76f, 86f, 69f, 92f)
            quadraticTo(60f, 99f, 50f, 92f)
            quadraticTo(40f, 85f, 31f, 92f)
            quadraticTo(24f, 98f, 17f, 93f)
            quadraticTo(9f, 98f, 9f, 88f)
            close()
        }
        FaceShape.HEART -> {
            moveTo(50f, 94f)
            cubicTo(22f, 76f, 4f, 56f, 4f, 35f)
            cubicTo(4f, 18f, 16f, 7f, 30f, 7f)
            cubicTo(39f, 7f, 46f, 11f, 50f, 18f)
            cubicTo(54f, 11f, 61f, 7f, 70f, 7f)
            cubicTo(84f, 7f, 96f, 18f, 96f, 35f)
            cubicTo(96f, 56f, 78f, 76f, 50f, 94f)
            close()
        }
        FaceShape.FLOWER -> {
            for (step in 0 until 6) {
                val angle = Math.toRadians(60.0 * step - 90.0)
                val x = 50f + 27f * kotlin.math.cos(angle).toFloat()
                val y = 50f + 27f * kotlin.math.sin(angle).toFloat()
                addOval(Rect(Offset(x, y), 20f))
            }
            addOval(Rect(Offset(50f, 50f), 30f))
        }
        FaceShape.CRYSTAL -> {
            moveTo(50f, 9f)
            lineTo(87f, 31f)
            lineTo(87f, 69f)
            lineTo(50f, 91f)
            lineTo(13f, 69f)
            lineTo(13f, 31f)
            close()
        }
        FaceShape.EARS -> {
            moveTo(17f, 12f)
            lineTo(39f, 25f)
            quadraticTo(50f, 22f, 61f, 25f)
            lineTo(83f, 12f)
            lineTo(87f, 44f)
            cubicTo(94f, 72f, 74f, 90f, 50f, 90f)
            cubicTo(26f, 90f, 6f, 72f, 13f, 44f)
            close()
        }
        FaceShape.FROG -> {
            addOval(Rect(Offset(29f, 29f), 19f))
            addOval(Rect(Offset(71f, 29f), 19f))
            addOval(Rect(5f, 28f, 95f, 94f))
        }
    }
}
