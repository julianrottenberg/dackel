package nod.client.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import nod.client.R

@OptIn(ExperimentalTextApi::class)
private fun face(resource: Int, weight: FontWeight, style: FontStyle = FontStyle.Normal) = Font(
    resId = resource,
    weight = weight,
    style = style,
    variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
)

/** Names and titles. Round and a little playful, like the face it stands next to. */
val TitleFont = FontFamily(
    face(R.font.gabarito, FontWeight.Medium),
    face(R.font.gabarito, FontWeight.SemiBold),
    face(R.font.gabarito, FontWeight.Bold),
)

/** Everything that is read: answers, labels, buttons. */
val ReadingFont = FontFamily(
    face(R.font.atkinson, FontWeight.Normal),
    face(R.font.atkinson, FontWeight.Medium),
    face(R.font.atkinson, FontWeight.SemiBold),
    face(R.font.atkinson, FontWeight.Bold),
    face(R.font.atkinson_italic, FontWeight.Normal, FontStyle.Italic),
    face(R.font.atkinson_italic, FontWeight.Bold, FontStyle.Italic),
)

val CodeFont = FontFamily(
    face(R.font.atkinson_mono, FontWeight.Normal),
    face(R.font.atkinson_mono, FontWeight.SemiBold),
)

private fun title(size: Int, line: Int, weight: FontWeight) = TextStyle(
    fontFamily = TitleFont,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = weight,
    letterSpacing = 0.sp,
)

private fun reading(size: Int, line: Int, weight: FontWeight) = TextStyle(
    fontFamily = ReadingFont,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = weight,
    letterSpacing = 0.sp,
)

val NodTypography = Typography(
    displaySmall = title(34, 40, FontWeight.Bold),
    headlineMedium = title(30, 36, FontWeight.Bold),
    headlineSmall = title(24, 30, FontWeight.Bold),
    titleLarge = title(21, 27, FontWeight.SemiBold),
    titleMedium = title(18, 24, FontWeight.SemiBold),
    titleSmall = title(16, 22, FontWeight.SemiBold),
    bodyLarge = reading(17, 25, FontWeight.Normal),
    bodyMedium = reading(15, 22, FontWeight.Normal),
    bodySmall = reading(14, 20, FontWeight.Normal),
    labelLarge = reading(16, 22, FontWeight.SemiBold),
    labelMedium = reading(14, 19, FontWeight.Medium),
    // Mostly times and dates. The zeros of the reading font carry a slash, which is too much here.
    labelSmall = title(12, 16, FontWeight.Medium),
)
