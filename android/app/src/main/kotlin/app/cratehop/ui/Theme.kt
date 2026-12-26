package app.cratehop.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.cratehop.R

/* The look: a crate of records from the fifties. Petrol ink on cool paper, printed sleeves, square corners,
 * and mustard kept for one meaning only: "this needs you". */

internal val light = lightColorScheme(
    primary = Color(0xFF0B4F5C), onPrimary = Color.White, primaryContainer = Color(0xFFC4E4E8), onPrimaryContainer = Color(0xFF05313A), inversePrimary = Color(0xFF8AD3DF),
    secondary = Color(0xFF3D5A60), onSecondary = Color.White, secondaryContainer = Color(0xFFD5E3E5), onSecondaryContainer = Color(0xFF12292E),
    tertiary = Color(0xFF7A5700), onTertiary = Color.White, tertiaryContainer = Color(0xFFFFDF94), onTertiaryContainer = Color(0xFF382700),
    background = Color(0xFFF4F7F6), onBackground = Color(0xFF12201F), surface = Color(0xFFF4F7F6), onSurface = Color(0xFF12201F), onSurfaceVariant = Color(0xFF445456),
    surfaceVariant = Color(0xFFDFE7E7), surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFEDF2F1), surfaceContainer = Color(0xFFE6ECEC),
    surfaceContainerHigh = Color(0xFFDFE7E7), surfaceContainerHighest = Color(0xFFD7E1E1), surfaceTint = Color(0xFF0B4F5C),
    inverseSurface = Color(0xFF223335), inverseOnSurface = Color(0xFFE9F0EF), outline = Color(0xFF66777A), outlineVariant = Color(0xFFC0CCCC),
    error = Color(0xFFA62F1D), onError = Color.White, errorContainer = Color(0xFFFFDAD2), onErrorContainer = Color(0xFF410700))

internal val dark = darkColorScheme(
    primary = Color(0xFF8AD3DF), onPrimary = Color(0xFF00323B), primaryContainer = Color(0xFF134E5A), onPrimaryContainer = Color(0xFFC4E4E8), inversePrimary = Color(0xFF0B4F5C),
    secondary = Color(0xFFB3CBD0), onSecondary = Color(0xFF1D3338), secondaryContainer = Color(0xFF2C4247), onSecondaryContainer = Color(0xFFD5E3E5),
    tertiary = Color(0xFFF0C25A), onTertiary = Color(0xFF3B2A00), tertiaryContainer = Color(0xFF443300), onTertiaryContainer = Color(0xFFFFDF94),
    background = Color(0xFF0E1718), onBackground = Color(0xFFE4ECEB), surface = Color(0xFF0E1718), onSurface = Color(0xFFE4ECEB), onSurfaceVariant = Color(0xFFB0C0C1),
    surfaceVariant = Color(0xFF263638), surfaceContainerLowest = Color(0xFF091011), surfaceContainerLow = Color(0xFF141F20), surfaceContainer = Color(0xFF192627),
    surfaceContainerHigh = Color(0xFF213032), surfaceContainerHighest = Color(0xFF2B3B3D), surfaceTint = Color(0xFF8AD3DF),
    inverseSurface = Color(0xFFE4ECEB), inverseOnSurface = Color(0xFF1B2A2B), outline = Color(0xFF85989A), outlineVariant = Color(0xFF38494B),
    error = Color(0xFFFFB4A3), onError = Color(0xFF5F1304), errorContainer = Color(0xFF7E2412), onErrorContainer = Color(0xFFFFDAD2))

/** Barlow Semi Condensed, SIL Open Font License: assets/licenses. Narrow, so headlines still fit at 200% on a small phone. */
private val barlow = FontFamily(Font(R.font.barlow_semibold, FontWeight.SemiBold), Font(R.font.barlow_bold, FontWeight.Bold))
private fun label(size: Int, line: Int, weight: FontWeight = FontWeight.SemiBold) = TextStyle(fontFamily = barlow, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp)
private fun text(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(fontWeight = weight, fontSize = size.sp, lineHeight = line.sp)
private val type = Typography(
    displaySmall = label(40, 42, FontWeight.Bold), headlineLarge = label(34, 38, FontWeight.Bold), headlineMedium = label(30, 34, FontWeight.Bold), headlineSmall = label(24, 28),
    titleLarge = label(22, 26), titleMedium = label(19, 24), titleSmall = label(16, 20),
    bodyLarge = text(16, 24), bodyMedium = text(14, 20), bodySmall = text(13, 18), labelLarge = label(18, 22), labelMedium = text(13, 18, FontWeight.Medium), labelSmall = text(12, 16, FontWeight.Medium))

private val shapes = Shapes(extraSmall = RoundedCornerShape(3.dp), small = RoundedCornerShape(5.dp), medium = RoundedCornerShape(8.dp), large = RoundedCornerShape(10.dp), extraLarge = RoundedCornerShape(12.dp))

/** Printed-sleeve colours, the same in light and dark, for pictures only. Never carries meaning. */
internal object Ink {
    val petrol = Color(0xFF1F6F7D); val mustard = Color(0xFFE0A52E); val brick = Color(0xFFB4533D); val sand = Color(0xFFE2D5BC)
    val ink = Color(0xFF2B424A); val sage = Color(0xFF7F9C80); val plum = Color(0xFF6E4A63); val sky = Color(0xFF9CC3CB)
    val all = listOf(petrol, mustard, brick, sand, ink, sage, plum, sky)
}

@Composable fun CratehopTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (dark) app.cratehop.ui.dark else light, typography = type, shapes = shapes, content = content)
