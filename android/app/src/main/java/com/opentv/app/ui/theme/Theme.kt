package com.opentv.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.opentv.app.R
import com.opentv.app.ui.findActivity

// ---- Brand: the cream, chocolate and orange of the OpenTV logo --------------------------

/** The orange of the logo's button. Used for actions and, on top of video, for highlights. */
val Accent = Color(0xFFFF8A3D)

/** The cream of the logo's TV body. */
val Cream = Color(0xFFF7F1E6)

/** The dark brown of the logo's screen: the tile behind the OpenTV picture. */
val Chocolate = Color(0xFF2B1D14)

/** Light tile behind channel logos: most logos are drawn for a light background, so they read on both themes. */
val LogoTile = Color(0xFFF4F2EC)

val LiveRed = Color(0xFFFF3B4E)
val PlayingGreen = Color(0xFF3DDC84)
val FavoriteGold = Color(0xFFFFC44D)
val PausedAmber = Color(0xFFFFB300)

private val DarkScheme = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF240E00),
    primaryContainer = Color(0xFF3A2315),
    onPrimaryContainer = Color(0xFFFFCBA8),
    secondary = Color(0xFFE9DCC3),
    onSecondary = Color(0xFF2B2414),
    secondaryContainer = Color(0xFF2A3042),
    onSecondaryContainer = Color(0xFFF0E6D2),
    background = Color(0xFF0C0F16),
    onBackground = Color(0xFFF3F0E9),
    surface = Color(0xFF131824),
    onSurface = Color(0xFFF3F0E9),
    surfaceVariant = Color(0xFF1C2333),
    onSurfaceVariant = Color(0xFFA2ABBE),
    surfaceContainerLowest = Color(0xFF090C12),
    surfaceContainerLow = Color(0xFF111622),
    surfaceContainer = Color(0xFF151B29),
    surfaceContainerHigh = Color(0xFF1C2333),
    surfaceContainerHighest = Color(0xFF252D41),
    outline = Color(0xFF49546C),
    outlineVariant = Color(0xFF262E41),
    error = Color(0xFFFF7A7A),
    onError = Color(0xFF3B0004),
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFFAF4408),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDCC5),
    onPrimaryContainer = Color(0xFF3A1400),
    secondary = Color(0xFF6B5B3E),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF0E4CD),
    onSecondaryContainer = Color(0xFF241A05),
    background = Color(0xFFF8F6F1),
    onBackground = Color(0xFF171A22),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF171A22),
    surfaceVariant = Color(0xFFEFEBE1),
    onSurfaceVariant = Color(0xFF545A69),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFCFAF6),
    surfaceContainer = Color(0xFFF3F0E9),
    surfaceContainerHigh = Color(0xFFEDE9DF),
    surfaceContainerHighest = Color(0xFFE5E0D4),
    outline = Color(0xFF8B8577),
    outlineVariant = Color(0xFFDDD7C9),
    error = Color(0xFFB3261E),
    onError = Color.White,
)

// ---- Type: Manrope (Latin); other scripts (Bengali, Arabic...) fall back to the phone's fonts ----

val AppFont = FontFamily(
    Font(R.font.manrope_regular, FontWeight.Normal),
    Font(R.font.manrope_medium, FontWeight.Medium),
    Font(R.font.manrope_semibold, FontWeight.SemiBold),
    Font(R.font.manrope_bold, FontWeight.Bold),
    Font(R.font.manrope_extrabold, FontWeight.ExtraBold),
)

private fun style(size: Int, line: Int, weight: FontWeight, spacing: Float = 0f) = TextStyle(
    fontFamily = AppFont,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = weight,
    letterSpacing = spacing.sp,
)

private val AppTypography = Typography(
    displayLarge = style(48, 56, FontWeight.ExtraBold, -0.5f),
    displayMedium = style(40, 46, FontWeight.ExtraBold, -0.5f),
    displaySmall = style(32, 38, FontWeight.ExtraBold, -0.25f),
    headlineLarge = style(28, 34, FontWeight.ExtraBold),
    headlineMedium = style(24, 30, FontWeight.ExtraBold),
    headlineSmall = style(22, 28, FontWeight.Bold),
    titleLarge = style(19, 26, FontWeight.Bold),
    titleMedium = style(16, 22, FontWeight.SemiBold),
    titleSmall = style(14, 20, FontWeight.SemiBold),
    bodyLarge = style(16, 24, FontWeight.Normal),
    bodyMedium = style(14, 20, FontWeight.Normal),
    bodySmall = style(12, 17, FontWeight.Normal),
    labelLarge = style(14, 18, FontWeight.SemiBold),
    labelMedium = style(12, 16, FontWeight.SemiBold),
    labelSmall = style(11, 14, FontWeight.Bold, 0.3f),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

val LocalDarkTheme = compositionLocalOf { true }

/**
 * The look of the player's full-screen panels: no background of their own, so the picture stays visible.
 * Text on it is always light (it sits over video, like all player UI).
 */
object Glass {
    val Text = Color.White
    val Muted = Color.White.copy(alpha = 0.74f)
    val Accent = Color(0xFFFFB482)
    val Row = Color.White.copy(alpha = 0.10f)
    val RowOn = Color.White.copy(alpha = 0.22f)
    val Border = Color.White.copy(alpha = 0.30f)
}

@Composable
fun OpenTvTheme(dark: Boolean, content: @Composable () -> Unit) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        // Keep status/navigation bar icons readable for the *app* theme (not the system one).
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }
    CompositionLocalProvider(LocalDarkTheme provides dark) {
        MaterialTheme(
            colorScheme = if (dark) DarkScheme else LightScheme,
            typography = AppTypography,
            shapes = AppShapes,
            content = content,
        )
    }
}
