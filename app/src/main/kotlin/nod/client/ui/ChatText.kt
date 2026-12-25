package nod.client.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import kotlin.math.roundToInt

/**
 * Text in a chat at the size the owner chose, on top of the phone's own font size. Only text
 * grows: the rest of the page keeps its measures.
 */
@Composable
internal fun ChatTextScale(scale: Float, content: @Composable () -> Unit) {
    val base = LocalDensity.current
    if (scale == 1f) {
        content()
        return
    }
    val scaled = remember(base, scale) { ScaledText(base, scale) }
    CompositionLocalProvider(LocalDensity provides scaled, content = content)
}

/** Keeps the phone's curve for large fonts, and multiplies what comes out of it. */
private class ScaledText(private val base: Density, private val scale: Float) : Density by base {
    override val fontScale: Float get() = base.fontScale * scale

    override fun TextUnit.toDp(): Dp = with(base) { this@toDp.toDp() } * scale

    override fun Dp.toSp(): TextUnit = with(base) { (this@toSp / scale).toSp() }

    override fun TextUnit.toPx(): Float = with(base) { this@toPx.toDp().toPx() } * scale

    override fun TextUnit.roundToPx(): Int = toPx().roundToInt()
}
