package com.opentv.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollHiderTest {
    private fun hider() = ScrollHider(hideAfterPx = 60f, showAfterPx = 24f)

    @Test
    fun theBarIsThereAtFirst() {
        assertTrue(hider().shown)
    }

    @Test
    fun scrollingTheListOnHidesTheBarAfterAShortWay() {
        val h = hider()
        assertTrue("a few pixels change nothing", h.onScroll(-10f))
        assertTrue(h.onScroll(-30f))
        assertFalse("60 pixels in all", h.onScroll(-25f))
        assertFalse("it stays hidden while the list keeps going", h.onScroll(-500f))
    }

    @Test
    fun aSmallScrollTheOtherWayBringsItBack() {
        val h = hider()
        h.onScroll(-200f)
        assertFalse(h.shown)
        assertFalse("not yet: 20 of 24 pixels", h.onScroll(20f))
        assertTrue(h.onScroll(5f))
        assertTrue("and it stays", h.onScroll(300f))
    }

    @Test
    fun aTurnAroundStartsCountingAgain() {
        val h = hider()
        // 50 pixels up, then 10 down (not enough to show or hide), then 50 up again: the first 50 no longer count
        h.onScroll(-50f)
        h.onScroll(10f)
        assertTrue("only 50 pixels since the turn", h.onScroll(-50f))
        assertFalse(h.onScroll(-15f))
    }

    @Test
    fun aShakingFingerDoesNotFlicker() {
        val h = hider()
        for (i in 0 until 50) h.onScroll(if (i % 2 == 0) -8f else 8f)
        assertTrue(h.shown)
    }

    @Test
    fun anotherScreenStartsWithTheBarVisible() {
        val h = hider()
        h.onScroll(-400f)
        h.reset()
        assertTrue(h.shown)
        assertTrue("and counting starts again", h.onScroll(-30f))
    }

    @Test
    fun nonsenseStepsAreIgnored() {
        val h = hider()
        h.onScroll(-100f)
        assertFalse(h.onScroll(Float.NaN))
        assertFalse(h.onScroll(0f))
    }
}
