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

    // ---- pinch to resize ----------------------------------------------------------------------------
    @Test
    fun theWindowIsAlwaysSixteenByNine() {
        assertEquals(315, FloatingRules.heightFor(560))
        assertEquals(112, FloatingRules.heightFor(200))
        assertEquals(0, FloatingRules.heightFor(0))
    }

    @Test
    fun theBiggestWindowFitsTheScreenInPortraitAndLandscape() {
        assertEquals("portrait: as wide as the screen", 1080, FloatingRules.maxWidth(1080, 2400))
        assertEquals("landscape: not taller than the screen", 1920, FloatingRules.maxWidth(2400, 1080))
        assertTrue(FloatingRules.heightFor(FloatingRules.maxWidth(2400, 1080)) <= 1080)
    }

    @Test
    fun fingersMovingApartMakeItBiggerAndTogetherSmaller() {
        assertEquals(300, FloatingRules.scaledWidth(200, 1.5f, 140, 1080))
        assertEquals(150, FloatingRules.scaledWidth(300, 0.5f, 140, 1080))
        assertEquals("never below the smallest size", 140, FloatingRules.scaledWidth(200, 0.1f, 140, 1080))
        assertEquals("never above the biggest size", 1080, FloatingRules.scaledWidth(900, 3f, 140, 1080))
    }

    @Test
    fun aSmallPinchStepStillMovesTheWindow() {
        // the phone reports small steps (about 1.01 per touch event): they must add up, not be rounded away
        var w = 400
        repeat(20) { w = FloatingRules.scaledWidth(w, 1.02f, 140, 1080) }
        assertTrue("grew to $w", w > 550)
    }

    @Test
    fun nonsenseFactorsChangeNothing() {
        assertEquals(200, FloatingRules.scaledWidth(200, 0f, 140, 1080))
        assertEquals(200, FloatingRules.scaledWidth(200, -2f, 140, 1080))
        assertEquals(200, FloatingRules.scaledWidth(200, Float.NaN, 140, 1080))
        assertEquals(200, FloatingRules.scaledWidth(200, Float.POSITIVE_INFINITY, 140, 1080))
    }

    @Test
    fun aScreenSmallerThanTheSmallestWindowStillGivesAUsableSize() {
        assertEquals(140, FloatingRules.scaledWidth(200, 1.5f, 140, 100))
    }

    @Test
    fun theSavedSizeComesBackInsideWhatFitsNow() {
        assertEquals("never set: the normal size", 560, FloatingRules.restoreWidth(0, 560, 392, 1080))
        assertEquals(800, FloatingRules.restoreWidth(800, 560, 392, 1080))
        assertEquals("it was bigger than this screen", 1080, FloatingRules.restoreWidth(2000, 560, 392, 1080))
        assertEquals("too small", 392, FloatingRules.restoreWidth(50, 560, 392, 1080))
    }

    @Test
    fun theWindowGrowsAroundItsMiddleAndStaysOnScreen() {
        // 400 wide at x=300,y=500 grows to 600: the middle (500) stays
        val (x, y) = FloatingRules.resizedPosition(300, 500, 400, 225, 600, 337, 1080, 2400)
        assertEquals(200, x)
        assertEquals(500 - (337 - 225) / 2, y)
        // growing at the right edge: pushed back inside
        val (x2, _) = FloatingRules.resizedPosition(680, 500, 400, 225, 600, 337, 1080, 2400)
        assertEquals(480, x2)
        // shrinking at the top left corner: not outside the screen
        val (x3, y3) = FloatingRules.resizedPosition(0, 0, 600, 337, 300, 168, 1080, 2400)
        assertEquals(150, x3)
        assertEquals(84, y3)
        val (x4, y4) = FloatingRules.resizedPosition(0, 0, 300, 168, 600, 337, 1080, 2400)
        assertEquals(0, x4)
        assertEquals(0, y4)
    }

    @Test
    fun channelChangeIsOfferedOnlyForALiveChannel() {
        assertTrue(FloatingRules.canChangeChannel(channelPlaying = true, recordingPlaying = false))
        assertFalse("a saved recording has no other channels", FloatingRules.canChangeChannel(channelPlaying = false, recordingPlaying = true))
        assertFalse(FloatingRules.canChangeChannel(channelPlaying = false, recordingPlaying = false))
    }
}
