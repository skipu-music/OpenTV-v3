package com.opentv.app.player

/** The decisions behind the small floating video window (kept free of Android classes so they can be tested). */
object FloatingRules {
    /** The window starts about [WIDTH_DP] x [HEIGHT_DP] (16:9); two fingers make it bigger or smaller (never below [MIN_WIDTH_DP]). */
    const val WIDTH_DP = 200
    const val HEIGHT_DP = 113
    const val MIN_WIDTH_DP = 140

    /**
     * Whether the small window should be on screen:
     * the viewer wants it, Android allows "Display over other apps", something plays, the big player is NOT on
     * screen (it would show the same picture twice) and no blocking screen (update) is showing.
     */
    fun wanted(
        enabled: Boolean,
        permitted: Boolean,
        playing: Boolean,
        onPlayerScreen: Boolean,
        blocked: Boolean,
    ): Boolean = enabled && permitted && playing && !onPlayerScreen && !blocked

    /** Whether to ask for "Display over other apps" now: wanted and playing, but not allowed yet and never asked. */
    fun shouldAsk(
        enabled: Boolean,
        permitted: Boolean,
        alreadyAsked: Boolean,
        playing: Boolean,
        onPlayerScreen: Boolean,
        blocked: Boolean,
    ): Boolean = enabled && !permitted && !alreadyAsked && playing && !onPlayerScreen && !blocked

    /** Keeps a window start [pos] inside a screen of [screen] pixels for a window of [size] pixels. */
    fun clamp(pos: Int, size: Int, screen: Int): Int = pos.coerceIn(0, maxOf(0, screen - size))

    /** A touch that moved no further than [slop] pixels is a tap (opens the app), anything more is a drag. */
    fun isTap(dx: Float, dy: Float, slop: Float): Boolean = dx * dx + dy * dy <= slop * slop

    /** Where the window starts: the bottom right corner, above the "now playing" bar. Returns x to y. */
    fun startPosition(screenW: Int, screenH: Int, w: Int, h: Int, margin: Int, bottomReserve: Int): Pair<Int, Int> =
        clamp(screenW - w - margin, w, screenW) to clamp(screenH - h - bottomReserve, h, screenH)

    /** A saved position that no longer fits (other orientation, smaller screen) is moved back inside. */
    fun restore(savedX: Int, savedY: Int, screenW: Int, screenH: Int, w: Int, h: Int): Pair<Int, Int> =
        clamp(savedX, w, screenW) to clamp(savedY, h, screenH)

    /** The window is always 16:9: its height for a [width]. */
    fun heightFor(width: Int): Int = (width.toLong() * 9L / 16L).toInt()

    /** The biggest window that fits the screen (16:9): as wide as the screen, but not taller than it. */
    fun maxWidth(screenW: Int, screenH: Int): Int = minOf(screenW.toLong(), screenH.toLong() * 16L / 9L).toInt()

    /**
     * The width after a pinch: [current] times [factor] (above 1 = fingers moving apart), kept between [min] and [max].
     * A factor that makes no sense (0, negative, not a number) changes nothing.
     */
    fun scaledWidth(current: Int, factor: Float, min: Int, max: Int): Int {
        val hi = maxOf(min, max)
        if (factor.isNaN() || factor <= 0f || factor.isInfinite()) return current.coerceIn(min, hi)
        return Math.round(current * factor).coerceIn(min, hi)
    }

    /** The saved width (pixels, 0 or less = never set) or the [default], inside what fits now. */
    fun restoreWidth(saved: Int, default: Int, min: Int, max: Int): Int =
        (if (saved <= 0) default else saved).coerceIn(min, maxOf(min, max))

    /** A window that changes size grows and shrinks around its middle, and stays on screen. */
    fun resizedPosition(x: Int, y: Int, oldW: Int, oldH: Int, newW: Int, newH: Int, screenW: Int, screenH: Int): Pair<Int, Int> =
        clamp(x + (oldW - newW) / 2, newW, screenW) to clamp(y + (oldH - newH) / 2, newH, screenH)

    /** Whether the small window offers "previous / next channel": a live channel plays (a saved recording has no neighbours). */
    fun canChangeChannel(channelPlaying: Boolean, recordingPlaying: Boolean): Boolean = channelPlaying && !recordingPlaying
}
