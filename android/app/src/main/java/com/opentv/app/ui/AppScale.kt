package com.opentv.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/** The viewer's choice of "Display and text size" (1 = the app's normal size, see [ScaleRule.BASE_DISPLAY]). */
data class ScaleChoice(val display: Float = 1f, val text: Float = 1f)

val LocalScaleChoice = compositionLocalOf { ScaleChoice() }

/** The phone's own density, before the choice above was applied (for the preview while a slider is moved). */
val LocalPhoneDensity = compositionLocalOf<Density?> { null }

fun Density.scaledBy(choice: ScaleChoice): Density =
    Density(density * ScaleRule.BASE_DISPLAY * choice.display, fontScale * choice.text)

/** Around the whole app: everything inside is drawn at the chosen size. */
@Composable
fun AppScale(choice: ScaleChoice, content: @Composable () -> Unit) {
    val phone = LocalDensity.current
    // (always the same structure, so changing the size keeps the pages as they are)
    CompositionLocalProvider(
        LocalScaleChoice provides choice,
        LocalPhoneDensity provides phone,
        LocalDensity provides phone.scaledBy(choice),
        content = content,
    )
}

/**
 * A dialog and a drop-down menu are windows of their own and start again from the phone's size: their contents go
 * inside this, so that they follow the choice too.
 */
@Composable
fun Scaled(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalDensity provides LocalDensity.current.scaledBy(LocalScaleChoice.current), content = content)
}
