package com.opentv.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.opentv.app.ui.findActivity

// ---- Dark palette -------------------------------------------------------------------
val Bg = Color(0xFF0E1116)
val Surface1 = Color(0xFF171C24)
val Surface2 = Color(0xFF212835)

/** Blue used on top of video (always over a dark scrim), independent of the app theme. */
val Accent = Color(0xFF4DA3FF)

private val DarkScheme = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF00213D),
    background = Bg,
    onBackground = Color(0xFFE8ECF2),   // light text on dark background
    surface = Surface1,
    onSurface = Color(0xFFE8ECF2),
    surfaceVariant = Surface2,
    onSurfaceVariant = Color(0xFFA9B4C4),
    outline = Color(0xFF3A4455),
    error = Color(0xFFFF6B6B),
)

// ---- Light palette ------------------------------------------------------------------
private val LightScheme = lightColorScheme(
    primary = Color(0xFF0B63C5),
    onPrimary = Color.White,
    background = Color(0xFFF4F6FA),
    onBackground = Color(0xFF0E1116),   // dark text on light background
    surface = Color.White,
    onSurface = Color(0xFF0E1116),
    surfaceVariant = Color(0xFFE4EAF2),
    onSurfaceVariant = Color(0xFF4A5565),
    outline = Color(0xFFB5BFCC),
    error = Color(0xFFB3261E),
)

val LocalDarkTheme = compositionLocalOf { true }

/**
 * "Water glass" look for the player's side panels: translucent blue so the picture stays
 * visible underneath. Text on it is always white (it sits over video, like all player UI).
 */
object Glass {
    val Text = Color.White
    val Muted = Color.White.copy(alpha = 0.72f)
    val Accent = Color(0xFF9AD1FF)
    val Row = Color.White.copy(alpha = 0.10f)
    val RowOn = Color.White.copy(alpha = 0.22f)
    val Border = Color.White.copy(alpha = 0.30f)

    fun water(dark: Boolean): Brush = if (dark) {
        Brush.verticalGradient(listOf(Color(0x8F205F8F), Color(0x8F0A2A45)))
    } else {
        Brush.verticalGradient(listOf(Color(0x8F48A9E6), Color(0x8F1C78B5)))
    }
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
        MaterialTheme(colorScheme = if (dark) DarkScheme else LightScheme, content = content)
    }
}
