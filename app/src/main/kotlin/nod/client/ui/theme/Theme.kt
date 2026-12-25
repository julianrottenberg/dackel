package nod.client.ui.theme

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import nod.client.data.ColorChoice

/**
 * Yellow is Nod's colour and pine is the owner's. Nod's face, its questions and everything
 * that waits for an answer are sunflower; the owner's words and the buttons they press are
 * pine. Red only means that something went wrong.
 */
@Immutable
data class NodTones(
    /** The owner's bubble. */
    val mine: Color,
    val onMine: Color,
    val onMineSoft: Color,
    /** Nod's face and its eyes. */
    val nod: Color,
    val nodInk: Color,
    /** A card that waits for the owner. */
    val ask: Color,
    val onAsk: Color,
    val onAskSoft: Color,
    val askEdge: Color,
    /** The large Nod tile on the chat list. */
    val hero: Color,
    val onHero: Color,
    val onHeroSoft: Color,
    val good: Color,
    val goodContainer: Color,
    val onGoodContainer: Color,
    val dark: Boolean,
)

private val Pine = Color(0xFF17443A)
private val Sunflower = Color(0xFFFFC53D)
private val Ink = Color(0xFF1B2A23)

private val LightTones = NodTones(
    mine = Pine,
    onMine = Color(0xFFF3FAF5),
    onMineSoft = Color(0xFFB9D6C9),
    nod = Sunflower,
    nodInk = Ink,
    ask = Color(0xFFFFF0C7),
    onAsk = Color(0xFF2E2405),
    onAskSoft = Color(0xFF6B5713),
    askEdge = Color(0xFFF2CF72),
    hero = Pine,
    onHero = Color(0xFFF6FBF7),
    onHeroSoft = Color(0xFFBBD8CB),
    good = Color(0xFF2F7D4F),
    goodContainer = Color(0xFFD5EDDC),
    onGoodContainer = Color(0xFF103A22),
    dark = false,
)

private val DarkTones = NodTones(
    mine = Color(0xFF205848),
    onMine = Color(0xFFEAF7F0),
    onMineSoft = Color(0xFFA9CDBE),
    nod = Color(0xFFFFCB52),
    nodInk = Ink,
    ask = Color(0xFF332A11),
    onAsk = Color(0xFFFFEDC2),
    onAskSoft = Color(0xFFD9BF7E),
    askEdge = Color(0xFF5E4C1B),
    hero = Color(0xFF1A4337),
    onHero = Color(0xFFF1F9F4),
    onHeroSoft = Color(0xFFA9CDBE),
    good = Color(0xFF8AD3A3),
    goodContainer = Color(0xFF1D3D2A),
    onGoodContainer = Color(0xFFCBEFD6),
    dark = true,
)

val LocalNodTones = staticCompositionLocalOf { LightTones }

private val NodLight = lightColorScheme(
    primary = Pine,
    onPrimary = Color(0xFFF6FBF7),
    primaryContainer = Color(0xFFCFE6DA),
    onPrimaryContainer = Color(0xFF0D2A23),
    secondary = Color(0xFF4C6358),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDAEAE0),
    onSecondaryContainer = Color(0xFF16281F),
    tertiary = Color(0xFF7A5900),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFF0C7),
    onTertiaryContainer = Color(0xFF2E2405),
    background = Color(0xFFF5F8F4),
    onBackground = Color(0xFF17211C),
    surface = Color(0xFFF5F8F4),
    onSurface = Color(0xFF17211C),
    surfaceVariant = Color(0xFFE1E9E1),
    onSurfaceVariant = Color(0xFF526058),
    surfaceTint = Pine,
    inverseSurface = Color(0xFF2B3630),
    inverseOnSurface = Color(0xFFEDF3EE),
    inversePrimary = Color(0xFF86D9B7),
    error = Color(0xFFAF2F1E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFADFD9),
    onErrorContainer = Color(0xFF420D05),
    outline = Color(0xFF74827A),
    outlineVariant = Color(0xFFD2DCD4),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFD7DED7),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFEDF2EC),
    surfaceContainerHigh = Color(0xFFE5ECE4),
    surfaceContainerHighest = Color(0xFFDCE5DB),
)

private val NodDark = darkColorScheme(
    primary = Color(0xFF86D9B7),
    onPrimary = Color(0xFF05301F),
    primaryContainer = Color(0xFF205848),
    onPrimaryContainer = Color(0xFFE1F6EA),
    secondary = Color(0xFFB3CCBF),
    onSecondary = Color(0xFF1F352B),
    secondaryContainer = Color(0xFF2A3F35),
    onSecondaryContainer = Color(0xFFD3E8DC),
    tertiary = Color(0xFFFFCB52),
    onTertiary = Color(0xFF3A2B00),
    tertiaryContainer = Color(0xFF332A11),
    onTertiaryContainer = Color(0xFFFFEDC2),
    background = Color(0xFF0F1613),
    onBackground = Color(0xFFE3ECE6),
    surface = Color(0xFF0F1613),
    onSurface = Color(0xFFE3ECE6),
    surfaceVariant = Color(0xFF2B3832),
    onSurfaceVariant = Color(0xFFA5B5AC),
    surfaceTint = Color(0xFF86D9B7),
    inverseSurface = Color(0xFFE3ECE6),
    inverseOnSurface = Color(0xFF26312B),
    inversePrimary = Pine,
    error = Color(0xFFFFB4A5),
    onError = Color(0xFF5F1508),
    errorContainer = Color(0xFF562015),
    onErrorContainer = Color(0xFFFFDAD2),
    outline = Color(0xFF84948B),
    outlineVariant = Color(0xFF33413A),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF34423B),
    surfaceDim = Color(0xFF0F1613),
    surfaceContainerLowest = Color(0xFF0A100D),
    surfaceContainerLow = Color(0xFF18211D),
    surfaceContainer = Color(0xFF1C2622),
    surfaceContainerHigh = Color(0xFF24302A),
    surfaceContainerHighest = Color(0xFF2E3B34),
)

val NodShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** The owner's last bubble in a row points at the edge it was sent from. */
val MineBubble = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp)
val MineBubbleFollowed = RoundedCornerShape(20.dp)

@Composable
fun NodTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    colors: ColorChoice = ColorChoice.PINE,
    pureBlack: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val (scheme, tones) = remember(darkTheme, colors, pureBlack, context) { nodColors(context, darkTheme, colors, pureBlack) }
    CompositionLocalProvider(LocalNodTones provides tones) {
        MaterialTheme(
            colorScheme = scheme,
            typography = NodTypography,
            shapes = NodShapes,
            content = content,
        )
    }
}

/** The colours of one choice, for the app and for the tiles that show the choices. */
fun nodColors(context: Context, darkTheme: Boolean, colors: ColorChoice, pureBlack: Boolean = false): Pair<ColorScheme, NodTones> {
    val phone = if (colors == ColorChoice.PHONE) {
        runCatching { if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context) }.getOrNull()
    } else {
        null
    }
    val base = if (darkTheme) NodDark else NodLight
    val baseTones = if (darkTheme) DarkTones else LightTones
    var scheme = phone?.let { phoneScheme(it, base) } ?: Palette.scheme(base, colors)
    if (darkTheme && pureBlack) scheme = Palette.black(scheme)
    return scheme to (phone?.let { phoneTones(it, baseTones) } ?: Palette.tones(baseTones, colors))
}

val MaterialTheme.tones: NodTones
    @Composable get() = LocalNodTones.current

/** The phone's colours, but questions and Nod itself stay yellow, and errors red. */
private fun phoneScheme(phone: ColorScheme, base: ColorScheme): ColorScheme = phone.copy(
    tertiary = base.tertiary,
    onTertiary = base.onTertiary,
    tertiaryContainer = base.tertiaryContainer,
    onTertiaryContainer = base.onTertiaryContainer,
    error = base.error,
    onError = base.onError,
    errorContainer = base.errorContainer,
    onErrorContainer = base.onErrorContainer,
)

private fun phoneTones(phone: ColorScheme, base: NodTones): NodTones {
    val mine = if (base.dark) phone.primaryContainer else phone.primary
    val onMine = if (base.dark) phone.onPrimaryContainer else phone.onPrimary
    return base.copy(
        mine = mine,
        onMine = onMine,
        onMineSoft = lerp(onMine, mine, 0.3f),
        hero = mine,
        onHero = onMine,
        onHeroSoft = lerp(onMine, mine, 0.3f),
    )
}
