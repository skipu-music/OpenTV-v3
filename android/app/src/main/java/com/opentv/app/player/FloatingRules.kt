package com.opentv.app.player

/** The decisions behind the small floating video window (kept free of Android classes so they can be tested). */
object FloatingRules {
    /** The window is about [WIDTH_DP] x [HEIGHT_DP] (16:9). */
    const val WIDTH_DP = 200
    const val HEIGHT_DP = 113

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
}
