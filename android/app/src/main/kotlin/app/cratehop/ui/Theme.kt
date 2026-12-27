package app.cratehop.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.cratehop.R

/* The look: glass over softly blurred covers, soft shapes, one quiet accent. The accent follows the wallpaper from Android 12 on;
 * the colours below are for older phones. */

internal val light = lightColorScheme(
    primary = Color(0xFF3F6650), onPrimary = Color.White, primaryContainer = Color(0xFFD3E8DA), onPrimaryContainer = Color(0xFF0F2A1C), inversePrimary = Color(0xFFAED3BB),
    secondary = Color(0xFF4F6256), onSecondary = Color.White, secondaryContainer = Color(0xFFDDE8E0), onSecondaryContainer = Color(0xFF17231C),
    tertiary = Color(0xFF735D36), onTertiary = Color.White, tertiaryContainer = Color(0xFFF1E3C8), onTertiaryContainer = Color(0xFF2E230C),
    background = Color(0xFFF4F6F4), onBackground = Color(0xFF171A18), surface = Color(0xFFF4F6F4), onSurface = Color(0xFF171A18), onSurfaceVariant = Color(0xFF3F4642),
    surfaceVariant = Color(0xFFDFE5E1), surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF0F3F0), surfaceContainer = Color(0xFFEAEEEB),
    surfaceContainerHigh = Color(0xFFE4E9E5), surfaceContainerHighest = Color(0xFFDDE3DF), surfaceTint = Color(0xFF3F6650),
    inverseSurface = Color(0xFF2B312D), inverseOnSurface = Color(0xFFEEF1EE), outline = Color(0xFF6C7670), outlineVariant = Color(0xFFC4CCC7),
    error = Color(0xFFA23B32), onError = Color.White, errorContainer = Color(0xFFF9DEDA), onErrorContainer = Color(0xFF400E09))

internal val dark = darkColorScheme(
    primary = Color(0xFFAED3BB), onPrimary = Color(0xFF12261A), primaryContainer = Color(0xFF2B4636), onPrimaryContainer = Color(0xFFD3E8DA), inversePrimary = Color(0xFF3F6650),
    secondary = Color(0xFFB9CBBF), onSecondary = Color(0xFF223128), secondaryContainer = Color(0xFF33433A), onSecondaryContainer = Color(0xFFDDE8E0),
    tertiary = Color(0xFFDFC898), onTertiary = Color(0xFF2E230C), tertiaryContainer = Color(0xFF43371F), onTertiaryContainer = Color(0xFFF1E3C8),
    background = Color(0xFF101211), onBackground = Color(0xFFEEF1EE), surface = Color(0xFF101211), onSurface = Color(0xFFEEF1EE), onSurfaceVariant = Color(0xFFC3CAC5),
    surfaceVariant = Color(0xFF2B302D), surfaceContainerLowest = Color(0xFF0B0D0C), surfaceContainerLow = Color(0xFF161917), surfaceContainer = Color(0xFF1B1E1C),
    surfaceContainerHigh = Color(0xFF242826), surfaceContainerHighest = Color(0xFF2E3330), surfaceTint = Color(0xFFAED3BB),
    inverseSurface = Color(0xFFE6EAE7), inverseOnSurface = Color(0xFF222724), outline = Color(0xFF8C9690), outlineVariant = Color(0xFF3E4541),
    error = Color(0xFFFFB4AA), onError = Color(0xFF5C1710), errorContainer = Color(0xFF7A2A22), onErrorContainer = Color(0xFFF9DEDA))

/** Google Sans Flex, SIL Open Font License: assets/licenses. Three weights, Latin only; other scripts use the phone's own font. */
private val flex = FontFamily(Font(R.font.flex_regular, FontWeight.Normal), Font(R.font.flex_medium, FontWeight.Medium), Font(R.font.flex_semibold, FontWeight.SemiBold))
private fun text(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, tight: Float = 0f) = TextStyle(fontFamily = flex, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, letterSpacing = tight.em)
private val bold = FontWeight.SemiBold
private val type = Typography(
    displaySmall = text(38, 42, bold, -.025f), headlineLarge = text(32, 36, bold, -.022f), headlineMedium = text(28, 33, bold, -.02f), headlineSmall = text(22, 27, bold, -.015f),
    titleLarge = text(19, 25, bold, -.01f), titleMedium = text(16, 21, bold), titleSmall = text(15, 20, FontWeight.Medium),
    bodyLarge = text(16, 23), bodyMedium = text(14, 20), bodySmall = text(13, 18), labelLarge = text(16, 21, bold), labelMedium = text(13, 17, FontWeight.Medium), labelSmall = text(12, 16, FontWeight.Medium))

private val shapes = Shapes(extraSmall = RoundedCornerShape(10.dp), small = RoundedCornerShape(14.dp), medium = RoundedCornerShape(22.dp), large = RoundedCornerShape(28.dp), extraLarge = RoundedCornerShape(34.dp))

internal val LocalDark = staticCompositionLocalOf { false }

@Composable fun CratehopTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) { val c = LocalContext.current
    val colors = if (Build.VERSION.SDK_INT < 31) (if (dark) app.cratehop.ui.dark else light) else if (dark) dynamicDarkColorScheme(c) else dynamicLightColorScheme(c)
    CompositionLocalProvider(LocalDark provides dark) { MaterialTheme(colorScheme = colors, typography = type, shapes = shapes, content = content) } }
