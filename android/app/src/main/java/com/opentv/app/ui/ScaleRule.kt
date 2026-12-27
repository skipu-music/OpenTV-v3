package com.opentv.app.ui

import kotlin.math.roundToInt

/** The limits of the two "Display and text size" sliders. 1.0 = the app's normal size. */
object ScaleRule {
    const val STEP = 0.05f

    /** What the app calls 100%: everything a little smaller than the phone's own size, so more fits on the screen. */
    const val BASE_DISPLAY = 0.85f
    const val DISPLAY_MIN = 0.85f
    const val DISPLAY_MAX = 1.35f
    const val TEXT_MIN = 0.85f
    const val TEXT_MAX = 1.30f

    /** [value] on the nearest 5% mark inside the limits (a damaged saved value gives the normal size). */
    fun snap(value: Float, min: Float, max: Float): Float =
        if (value.isNaN()) 1f else (((value.coerceIn(min, max)) / STEP).roundToInt() * 5) / 100f

    fun display(value: Float) = snap(value, DISPLAY_MIN, DISPLAY_MAX)

    fun text(value: Float) = snap(value, TEXT_MIN, TEXT_MAX)

    /** The number of stops between the two ends, as a slider wants it. */
    fun stops(min: Float, max: Float): Int = ((max - min) / STEP).roundToInt() - 1

    fun percent(value: Float): Int = (value * 100).roundToInt()
}
