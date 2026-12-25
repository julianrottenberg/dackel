package nod.client.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import nod.client.data.ColorChoice

/**
 * The other colour choices are pine turned to another hue in OKLCH. Lightness stays, so every
 * pair of text and background keeps the contrast it has in pine. Nod's yellow, red for what
 * went wrong and green for what went well stay as they are.
 */
internal object Palette {
    private val pineHue = Oklch.of(Color(0xFF17443A)).h

    /** The hue in degrees and how much of pine's colourfulness is left. */
    private fun turn(choice: ColorChoice): Pair<Double, Double>? = when (choice) {
        ColorChoice.PINE, ColorChoice.PHONE -> null
        ColorChoice.OCEAN -> 245.0 to 1.0
        ColorChoice.PLUM -> 318.0 to 0.95
        ColorChoice.BERRY -> 2.0 to 0.95
        ColorChoice.GRAPHITE -> pineHue to 0.12
    }

    fun shift(color: Color, choice: ColorChoice): Color {
        val (hue, chroma) = turn(choice) ?: return color
        val from = Oklch.of(color)
        val to = from.copy(c = from.c * chroma, h = from.h - pineHue + hue)
        return to.toColor(color.alpha)
    }

    fun scheme(base: ColorScheme, choice: ColorChoice): ColorScheme {
        if (turn(choice) == null) return base
        fun Color.s() = shift(this, choice)
        return base.copy(
            primary = base.primary.s(),
            onPrimary = base.onPrimary.s(),
            primaryContainer = base.primaryContainer.s(),
            onPrimaryContainer = base.onPrimaryContainer.s(),
            inversePrimary = base.inversePrimary.s(),
            secondary = base.secondary.s(),
            onSecondary = base.onSecondary.s(),
            secondaryContainer = base.secondaryContainer.s(),
            onSecondaryContainer = base.onSecondaryContainer.s(),
            background = base.background.s(),
            onBackground = base.onBackground.s(),
            surface = base.surface.s(),
            onSurface = base.onSurface.s(),
            surfaceVariant = base.surfaceVariant.s(),
            onSurfaceVariant = base.onSurfaceVariant.s(),
            surfaceTint = base.surfaceTint.s(),
            inverseSurface = base.inverseSurface.s(),
            inverseOnSurface = base.inverseOnSurface.s(),
            outline = base.outline.s(),
            outlineVariant = base.outlineVariant.s(),
            surfaceBright = base.surfaceBright.s(),
            surfaceDim = base.surfaceDim.s(),
            surfaceContainerLowest = base.surfaceContainerLowest.s(),
            surfaceContainerLow = base.surfaceContainerLow.s(),
            surfaceContainer = base.surfaceContainer.s(),
            surfaceContainerHigh = base.surfaceContainerHigh.s(),
            surfaceContainerHighest = base.surfaceContainerHighest.s(),
        )
    }

    fun tones(base: NodTones, choice: ColorChoice): NodTones {
        if (turn(choice) == null) return base
        fun Color.s() = shift(this, choice)
        return base.copy(
            mine = base.mine.s(),
            onMine = base.onMine.s(),
            onMineSoft = base.onMineSoft.s(),
            hero = base.hero.s(),
            onHero = base.onHero.s(),
            onHeroSoft = base.onHeroSoft.s(),
        )
    }

    /** The dark theme with black where it had its darkest green-grey. */
    fun black(scheme: ColorScheme): ColorScheme = scheme.copy(
        background = Color.Black,
        surface = Color.Black,
        surfaceDim = Color.Black,
        surfaceContainerLowest = Color.Black,
    )
}

/** OKLCH: lightness, chroma and hue in degrees (Björn Ottosson's OKLab in polar form). */
internal data class Oklch(val l: Double, val c: Double, val h: Double) {
    fun toColor(alpha: Float = 1f): Color {
        // Out of the sRGB gamut, chroma gives way until the colour fits.
        var low = 0.0
        var high = c
        var rgb = rgb(c)
        if (rgb.fits()) return rgb.color(alpha)
        repeat(24) {
            val mid = (low + high) / 2
            if (rgb(mid).fits()) low = mid else high = mid
        }
        rgb = rgb(low)
        return rgb.color(alpha)
    }

    private fun rgb(chroma: Double): DoubleArray {
        val rad = Math.toRadians(h)
        val a = chroma * cos(rad)
        val b = chroma * sin(rad)
        val l1 = (l + 0.3963377774 * a + 0.2158037573 * b).pow(3)
        val m1 = (l - 0.1055613458 * a - 0.0638541728 * b).pow(3)
        val s1 = (l - 0.0894841775 * a - 1.2914855480 * b).pow(3)
        return doubleArrayOf(
            4.0767416621 * l1 - 3.3077115913 * m1 + 0.2309699292 * s1,
            -1.2684380046 * l1 + 2.6097574011 * m1 - 0.3413193965 * s1,
            -0.0041960863 * l1 - 0.7034186147 * m1 + 1.7076147010 * s1,
        )
    }

    private fun DoubleArray.fits() = all { it in -0.0005..1.0005 }

    private fun DoubleArray.color(alpha: Float) = Color(
        red = gamma(this[0]),
        green = gamma(this[1]),
        blue = gamma(this[2]),
        alpha = alpha,
    )

    companion object {
        fun of(color: Color): Oklch {
            val r = linear(color.red)
            val g = linear(color.green)
            val b = linear(color.blue)
            val l1 = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
            val m1 = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
            val s1 = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
            val l = 0.2104542553 * l1 + 0.7936177850 * m1 - 0.0040720468 * s1
            val a = 1.9779984951 * l1 - 2.4285922050 * m1 + 0.4505937099 * s1
            val bb = 0.0259040371 * l1 + 0.7827717662 * m1 - 0.8086757660 * s1
            val hue = Math.toDegrees(atan2(bb, a))
            return Oklch(l, hypot(a, bb), if (hue < 0) hue + 360 else hue)
        }

        private fun linear(channel: Float): Double {
            val c = channel.toDouble()
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }

        private fun gamma(channel: Double): Float {
            val c = channel.coerceIn(0.0, 1.0)
            return (if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1 / 2.4) - 0.055).toFloat().coerceIn(0f, 1f)
        }
    }
}
