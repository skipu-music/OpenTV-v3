package com.opentv.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingRulesTest {
    @Test
    fun shownOnlyWhenEverythingFits() {
        assertTrue(FloatingRules.wanted(enabled = true, permitted = true, playing = true, onPlayerScreen = false, blocked = false))
        assertFalse("switched off", FloatingRules.wanted(false, true, true, false, false))
        assertFalse("no permission", FloatingRules.wanted(true, false, true, false, false))
        assertFalse("nothing plays", FloatingRules.wanted(true, true, false, false, false))
        assertFalse("the big player shows the same picture", FloatingRules.wanted(true, true, true, true, false))
        assertFalse("an update blocks the app", FloatingRules.wanted(true, true, true, false, true))
    }

    @Test
    fun asksForThePermissionOnlyOnceAndOnlyWhenUseful() {
        assertTrue(FloatingRules.shouldAsk(enabled = true, permitted = false, alreadyAsked = false, playing = true, onPlayerScreen = false, blocked = false))
        assertFalse("already allowed", FloatingRules.shouldAsk(true, true, false, true, false, false))
        assertFalse("asked before: no nagging", FloatingRules.shouldAsk(true, false, true, true, false, false))
        assertFalse("switched off", FloatingRules.shouldAsk(false, false, false, true, false, false))
        assertFalse("nothing plays", FloatingRules.shouldAsk(true, false, false, false, false, false))
        assertFalse("not while watching the big player", FloatingRules.shouldAsk(true, false, false, true, true, false))
        assertFalse("not over the update screen", FloatingRules.shouldAsk(true, false, false, true, false, true))
    }

    @Test
    fun clampKeepsTheWindowOnScreen() {
        assertEquals(0, FloatingRules.clamp(-50, 200, 1080))
        assertEquals(880, FloatingRules.clamp(2000, 200, 1080))
        assertEquals(300, FloatingRules.clamp(300, 200, 1080))
        assertEquals("a window bigger than the screen sits at 0", 0, FloatingRules.clamp(40, 1200, 1080))
    }

    @Test
    fun smallMovementIsATap() {
        assertTrue(FloatingRules.isTap(2f, -3f, 8f))
        assertTrue(FloatingRules.isTap(8f, 0f, 8f))
        assertFalse(FloatingRules.isTap(9f, 0f, 8f))
        assertFalse(FloatingRules.isTap(6f, 6f, 8f))
    }

    @Test
    fun startsInTheBottomRightAboveTheBar() {
        val (x, y) = FloatingRules.startPosition(1080, 2400, 560, 315, margin = 24, bottomReserve = 300)
        assertEquals(1080 - 560 - 24, x)
        assertEquals(2400 - 315 - 300, y)
    }

    @Test
    fun startPositionStaysInsideOnATinyScreen() {
        val (x, y) = FloatingRules.startPosition(500, 300, 560, 315, margin = 24, bottomReserve = 300)
        assertEquals(0, x)
        assertEquals(0, y)
    }

    @Test
    fun savedPositionIsPulledBackAfterRotation() {
        // was bottom right in portrait (1080 x 2400); now landscape (2400 x 1080)
        val (x, y) = FloatingRules.restore(500, 1800, 2400, 1080, 560, 315)
        assertEquals(500, x)
        assertEquals(1080 - 315, y)
    }
}
