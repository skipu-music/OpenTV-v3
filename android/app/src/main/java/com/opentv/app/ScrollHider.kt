package com.opentv.app

/**
 * Decides when the bottom bar (Home, Browse, Favorites, Recordings) slides away: it hides when the list is scrolled
 * on (the finger moves up) so the whole list can be seen, and comes back as soon as the list is scrolled the other
 * way a little. Tiny movements and a shaking finger change nothing. Pure Kotlin so it can be unit-tested.
 *
 * @param hideAfterPx how far the finger must go up (in one direction, without turning back) before the bar hides
 * @param showAfterPx how far the finger must go down before the bar returns (smaller: "a small scroll down" is enough)
 */
class ScrollHider(private val hideAfterPx: Float, private val showAfterPx: Float) {
    /** True while the bar should be visible. */
    var shown: Boolean = true
        private set

    private var run = 0f

    /**
     * One scroll step of the finger: [dy] is negative when the finger moves up (the list moves on), positive when it
     * moves down. Returns whether the bar should be visible now.
     */
    fun onScroll(dy: Float): Boolean {
        if (dy == 0f || dy.isNaN()) return shown
        // A turn around starts counting again from zero.
        if (run != 0f && (dy < 0f) != (run < 0f)) run = 0f
        run += dy
        if (run <= -hideAfterPx) shown = false else if (run >= showAfterPx) shown = true
        return shown
    }

    /** A new screen (another tab): the bar is there again. */
    fun reset() {
        shown = true
        run = 0f
    }
}
