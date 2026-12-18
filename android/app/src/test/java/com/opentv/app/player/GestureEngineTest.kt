package com.opentv.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GestureEngineTest {
    /** Writes down what the engine reported, as short strings. */
    private class Log : GestureListener {
        val events = mutableListOf<String>()
        val deltas = mutableListOf<Float>()
        val moves = mutableListOf<Float>()
        override fun onTap(zone: TapZone) { events += "tap:$zone" }
        override fun onMultiTap(zone: TapZone, count: Int) { events += "multi:$zone:$count" }
        override fun onSwipeMove(dx: Float) { moves += dx; if (events.lastOrNull() != "swipe") events += "swipe" }
        override fun onSwipeEnd(direction: Int, commit: Boolean) { events += "swipeEnd:$direction:$commit" }
        override fun onLevelStart(kind: LevelKind) { events += "levelStart:$kind" }
        override fun onLevelDelta(kind: LevelKind, delta: Float) { deltas += delta; events += "level:$kind" }
        override fun onLevelEnd(kind: LevelKind) { events += "levelEnd:$kind" }
    }

    // A 2000 x 1000 px picture; slop 20 px, edges 40 px (sideways) / 0 (inline: top and bottom are not screen edges).
    private fun config(edgeY: Float = 0f) = GestureConfig(
        width = 2000f, height = 1000f, slop = 20f, edgeX = 40f, edgeY = edgeY,
        doubleTapRadius = 200f, flickDistance = 60f, flickVelocity = 1800f,
    )

    private fun engine(log: Log, edgeY: Float = 0f) = PlayerGestureEngine(config(edgeY), log)

    private fun PlayerGestureEngine.tap(t: Long, x: Float, y: Float = 500f, holdMs: Long = 60L) {
        down(t, x, y)
        up(t + holdMs, x, y)
    }

    /** Finger goes from (x0,y0) to (x1,y1) in [steps] equal moves, [stepMs] apart; returns the time of the last move. */
    private fun PlayerGestureEngine.drag(t: Long, x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 10, stepMs: Long = 16L): Long {
        down(t, x0, y0)
        var time = t
        for (i in 1..steps) {
            time += stepMs
            move(time, x0 + (x1 - x0) * i / steps, y0 + (y1 - y0) * i / steps)
        }
        return time
    }

    // ---- taps -------------------------------------------------------------------------------------------

    @Test fun aSingleTapActsAtOnce() {
        val log = Log(); val e = engine(log)
        e.tap(1000, 1000f)
        assertEquals(listOf("tap:CENTER"), log.events)
    }

    @Test fun zonesAreLeftCenterRight() {
        val log = Log(); val e = engine(log)
        e.tap(1000, 200f)
        e.tap(5000, 1000f)
        e.tap(9000, 1800f)
        assertEquals(listOf("tap:LEFT", "tap:CENTER", "tap:RIGHT"), log.events)
    }

    @Test fun zoneBoundaries() {
        assertEquals(TapZone.LEFT, GestureMath.zoneOf(699f, 2000f))
        assertEquals(TapZone.CENTER, GestureMath.zoneOf(700f, 2000f))
        assertEquals(TapZone.CENTER, GestureMath.zoneOf(1300f, 2000f))
        assertEquals(TapZone.RIGHT, GestureMath.zoneOf(1301f, 2000f))
        assertEquals(TapZone.CENTER, GestureMath.zoneOf(5f, 0f))
    }

    @Test fun twoQuickTapsOnTheSameSpotAreADoubleTap() {
        val log = Log(); val e = engine(log)
        e.tap(1000, 1800f)
        e.tap(1200, 1810f, 510f)
        assertEquals(listOf("tap:RIGHT", "multi:RIGHT:2"), log.events)
    }

    @Test fun tapsInARowKeepCounting() {
        val log = Log(); val e = engine(log)
        e.tap(1000, 200f)
        e.tap(1200, 200f)
        e.tap(1400, 200f)
        e.tap(1600, 200f)
        assertEquals(listOf("tap:LEFT", "multi:LEFT:2", "multi:LEFT:3", "multi:LEFT:4"), log.events)
    }

    @Test fun theDoubleTapWindowRunsFromLiftingTheFirstFingerToPuttingDownTheSecond() {
        val log = Log(); val e = engine(log)
        e.tap(1000, 1000f)                          // lifted at 1060
        e.tap(1060 + 300, 1000f, holdMs = 140L)     // pressed 300 ms later and held a bit: still a double tap
        assertEquals(listOf("tap:CENTER", "multi:CENTER:2"), log.events)
    }

    @Test fun aSlowSecondTapIsANewSingleTap() {
        val log = Log(); val e = engine(log)
        e.tap(1000, 1000f)
        e.tap(1000 + 60 + 351, 1000f)       // more than 350 ms after the first one was lifted
        assertEquals(listOf("tap:CENTER", "tap:CENTER"), log.events)
    }

    @Test fun aSecondTapFarAwayIsANewSingleTap() {
        val log = Log(); val e = engine(log)
        e.tap(1000, 300f)
        e.tap(1200, 1000f)
        assertEquals(listOf("tap:LEFT", "tap:CENTER"), log.events)
    }

    @Test fun afterARowOfTapsTheCountStartsOver() {
        val log = Log(); val e = engine(log)
        e.tap(1000, 1000f)
        e.tap(1200, 1000f)
        e.tap(5000, 1000f)
        assertEquals(listOf("tap:CENTER", "multi:CENTER:2", "tap:CENTER"), log.events)
    }

    @Test fun aLongPressIsNotATap() {
        val log = Log(); val e = engine(log)
        e.tap(1000, 1000f, holdMs = 900L)
        assertTrue(log.events.isEmpty())
    }

    @Test fun fingerJitterStillCountsAsATap() {
        val log = Log(); val e = engine(log)
        e.down(1000, 1000f, 500f)
        e.move(1020, 1008f, 506f)
        e.move(1040, 1012f, 503f)
        e.up(1060, 1010f, 502f)
        assertEquals(listOf("tap:CENTER"), log.events)
    }

    // ---- edges ------------------------------------------------------------------------------------------

    @Test fun touchesInTheSideEdgesAreIgnored() {
        val log = Log(); val e = engine(log)
        e.tap(1000, 10f)
        e.tap(2000, 1990f)
        e.drag(3000, 10f, 800f, 10f, 200f)
        e.up(3300, 10f, 200f)
        assertTrue(log.events.isEmpty())
    }

    @Test fun justInsideTheEdgeWorks() {
        val log = Log(); val e = engine(log)
        e.tap(1000, 41f)
        assertEquals(listOf("tap:LEFT"), log.events)
    }

    @Test fun topAndBottomEdgesOnlyCountWhenConfigured() {
        val inline = Log(); val a = engine(inline, edgeY = 0f)
        a.tap(1000, 1000f, 5f)
        assertEquals(listOf("tap:CENTER"), inline.events)

        val full = Log(); val b = engine(full, edgeY = 50f)
        b.tap(1000, 1000f, 5f)
        b.tap(3000, 1000f, 995f)
        b.tap(5000, 1000f, 60f)
        assertEquals(listOf("tap:CENTER"), full.events)
    }

    @Test fun aSwipeThatBeginsInTheEdgeNeverChangesTheChannel() {
        val log = Log(); val e = engine(log)
        val t = e.drag(1000, 20f, 500f, 900f, 500f)
        e.up(t + 16, 900f, 500f)
        assertTrue(log.events.isEmpty())
    }

    // ---- volume / brightness ------------------------------------------------------------------------------

    @Test fun draggingUpOnTheLeftHalfRaisesTheBrightness() {
        val log = Log(); val e = engine(log)
        val t = e.drag(1000, 400f, 800f, 400f, 300f)
        e.up(t + 16, 400f, 300f)
        assertEquals("levelStart:BRIGHTNESS", log.events.first())
        assertEquals("levelEnd:BRIGHTNESS", log.events.last())
        assertTrue(log.deltas.all { it > 0f })
        // The finger travelled 500 px on a 1000 px picture; the first 50 px step is used up to find the direction.
        val counted = 500f - 50f
        assertEquals(counted / 1000f * 1.3f, log.deltas.sum(), 0.001f)
    }

    @Test fun draggingDownOnTheRightHalfLowersTheVolume() {
        val log = Log(); val e = engine(log)
        val t = e.drag(1000, 1600f, 300f, 1600f, 700f)
        e.up(t + 16, 1600f, 700f)
        assertEquals("levelStart:VOLUME", log.events.first())
        assertTrue(log.deltas.all { it < 0f })
        assertTrue(log.deltas.sum() < -0.3f)
    }

    @Test fun theHalfIsDecidedWhereTheFingerWentDown() {
        val log = Log(); val e = engine(log)
        val t = e.drag(1000, 999f, 800f, 1010f, 300f)
        e.up(t + 16, 1010f, 300f)
        assertEquals("levelStart:BRIGHTNESS", log.events.first())
    }

    @Test fun onceVolumeIsChosenSidewaysMovementIsIgnored() {
        val log = Log(); val e = engine(log)
        e.down(1000, 1600f, 800f)
        e.move(1016, 1600f, 700f)
        e.move(1032, 1600f, 600f)
        e.move(1048, 1100f, 600f)          // wanders far to the left
        e.up(1064, 1100f, 600f)
        assertFalse(log.events.any { it.startsWith("swipe") })
        assertEquals("levelEnd:VOLUME", log.events.last())
    }

    // ---- channel swipe ------------------------------------------------------------------------------------

    @Test fun aLongSlowSwipeToTheLeftSwitchesToTheNextChannel() {
        val log = Log(); val e = engine(log)
        val t = e.drag(1000, 1500f, 500f, 800f, 500f, steps = 20, stepMs = 40L)
        e.up(t + 40, 800f, 500f)
        assertEquals("swipe", log.events.first())
        assertEquals("swipeEnd:1:true", log.events.last())
    }

    @Test fun aLongSlowSwipeToTheRightSwitchesToThePreviousChannel() {
        val log = Log(); val e = engine(log)
        val t = e.drag(1000, 300f, 500f, 1200f, 500f, steps = 20, stepMs = 40L)
        e.up(t + 40, 1200f, 500f)
        assertEquals("swipeEnd:-1:true", log.events.last())
    }

    @Test fun aShortSlowSwipeSnapsBack() {
        val log = Log(); val e = engine(log)
        val t = e.drag(1000, 1000f, 500f, 900f, 500f, steps = 10, stepMs = 50L)
        e.up(t + 50, 900f, 500f)
        assertEquals("swipeEnd:1:false", log.events.last())
    }

    @Test fun aShortQuickFlickSwitches() {
        val log = Log(); val e = engine(log)
        // 140 px left in 60 ms = 2300 px/s: over the flick speed, and over the flick distance after the slop
        val t = e.drag(1000, 1000f, 500f, 860f, 500f, steps = 4, stepMs = 15L)
        e.up(t + 15, 850f, 500f)
        assertEquals("swipeEnd:1:true", log.events.last())
    }

    @Test fun aQuickJerkBackTheOtherWayDoesNotSwitch() {
        val log = Log(); val e = engine(log)
        // The swipe starts at x = 960. The finger drags on to 100 px left of that, then jerks back 30 px
        // (3000 px/s to the right) just before lifting: it still ends 70 px to the left, but moving the other way.
        e.down(1000, 1000f, 500f)
        e.move(1100, 960f, 500f)
        e.move(1200, 880f, 500f)
        e.move(1300, 860f, 500f)
        e.move(1310, 890f, 500f)
        e.up(1310, 890f, 500f)
        assertEquals("swipeEnd:1:false", log.events.last())
    }

    @Test fun aQuickFlickBackAndForthOverTheFlickDistanceInTheSameDirectionSwitches() {
        val log = Log(); val e = engine(log)
        e.down(1000, 1000f, 500f)
        e.move(1100, 960f, 500f)
        e.move(1200, 940f, 500f)
        e.move(1210, 900f, 500f)        // 4000 px/s to the left, 60 px from the start of the swipe
        e.up(1210, 900f, 500f)
        assertEquals("swipeEnd:1:true", log.events.last())
    }

    @Test fun thePictureFollowsTheFingerFromZero() {
        val log = Log(); val e = engine(log)
        e.down(1000, 1000f, 500f)
        e.move(1016, 970f, 500f)        // 30 px: direction found, swipe starts here
        e.move(1032, 900f, 500f)
        e.move(1048, 800f, 500f)
        assertEquals(listOf(0f, -70f, -170f), log.moves)
    }

    @Test fun aDiagonalMovementWaitsUntilItIsClear() {
        val log = Log(); val e = engine(log)
        e.down(1000, 1000f, 500f)
        e.move(1016, 1025f, 530f)       // 25 / 30: not clear
        assertTrue(log.events.isEmpty())
        e.move(1032, 1040f, 570f)       // 40 / 70: vertical wins
        assertEquals("levelStart:BRIGHTNESS".replace("BRIGHTNESS", "VOLUME"), log.events.first())
    }

    @Test fun aDiagonalThatStaysUnclearIsDecidedBySize() {
        val log = Log(); val e = engine(log)
        e.down(1000, 600f, 500f)
        e.move(1016, 640f, 540f)
        e.move(1032, 680f, 580f)
        e.move(1048, 725f, 575f)        // 125 / 75: far enough, sideways is bigger
        assertEquals("swipe", log.events.first())
    }

    // ---- cancel -------------------------------------------------------------------------------------------

    @Test fun cancelDuringASwipeSnapsBack() {
        val log = Log(); val e = engine(log)
        e.drag(1000, 1500f, 500f, 900f, 500f)
        e.cancel()
        assertEquals("swipeEnd:1:false", log.events.last())
        assertFalse(e.dragging)
    }

    @Test fun cancelDuringALevelDragEndsIt() {
        val log = Log(); val e = engine(log)
        e.drag(1000, 400f, 800f, 400f, 300f)
        e.cancel()
        assertEquals("levelEnd:BRIGHTNESS", log.events.last())
    }

    @Test fun cancelWithoutATouchDoesNothing() {
        val log = Log(); val e = engine(log)
        e.cancel()
        assertTrue(log.events.isEmpty())
    }

    @Test fun aNewTouchWhileOneIsUnfinishedCancelsTheOldOne() {
        val log = Log(); val e = engine(log)
        e.drag(1000, 1500f, 500f, 900f, 500f)
        e.down(3000, 1000f, 500f)
        assertEquals("swipeEnd:1:false", log.events.last())
        e.up(3050, 1000f, 500f)
        assertEquals("tap:CENTER", log.events.last())
    }

    @Test fun draggingFlagIsTrueOnlyWhileADragRuns() {
        val log = Log(); val e = engine(log)
        e.down(1000, 1000f, 500f)
        assertFalse(e.dragging)
        e.move(1016, 1000f, 450f)
        assertTrue(e.dragging)
        e.up(1032, 1000f, 450f)
        assertFalse(e.dragging)
    }

    // ---- the small calculations ---------------------------------------------------------------------------

    @Test fun neighbourWrapsAround() {
        assertEquals(1, GestureMath.neighbour(5, 0, 1))
        assertEquals(0, GestureMath.neighbour(5, 4, 1))
        assertEquals(4, GestureMath.neighbour(5, 0, -1))
        assertEquals(0, GestureMath.neighbour(5, -1, 0))      // nothing playing yet: counts from the first
        assertEquals(-1, GestureMath.neighbour(0, 0, 1))
        assertEquals(0, GestureMath.neighbour(1, 0, -1))
    }

    @Test fun stepMatchesThePlayersOwnStepRule() {
        // PlaybackManager.step: list[((if (i < 0) 0 else i) + delta + size) % size]
        for (size in 1..6) for (i in -1 until size) for (d in listOf(-1, 1)) {
            val own = ((if (i < 0) 0 else i) + d + size) % size
            assertEquals(own, GestureMath.neighbour(size, i, d))
        }
    }

    @Test fun seekStaysInsideWhatTheStreamAllows() {
        assertEquals(10_000L, GestureMath.seekBehind(0L, 120_000L, 10_000L))
        assertEquals(0L, GestureMath.seekBehind(5_000L, 120_000L, -10_000L))
        assertEquals(120_000L, GestureMath.seekBehind(115_000L, 120_000L, 10_000L))
        assertEquals(0L, GestureMath.seekBehind(0L, 0L, 10_000L))
        assertEquals(30_000L, GestureMath.seekBehind(40_000L, 120_000L, -10_000L))
    }

    @Test fun ticksAreFeltWhenAMarkIsCrossed() {
        assertTrue(GestureMath.tickCrossed(0.49f, 0.51f, 10))
        assertFalse(GestureMath.tickCrossed(0.51f, 0.53f, 10))
        assertTrue(GestureMath.tickCrossed(0.55f, 0.45f, 10))
        assertFalse(GestureMath.tickCrossed(0.1f, 0.9f, 0))
    }

    @Test fun limitsAreReportedOnlyWhenReached() {
        assertTrue(GestureMath.reachedLimit(0.9f, 1f, 0f, 1f))
        assertFalse(GestureMath.reachedLimit(1f, 1f, 0f, 1f))
        assertTrue(GestureMath.reachedLimit(0.1f, 0.02f, 0.02f, 1f))
        assertFalse(GestureMath.reachedLimit(0.5f, 0.6f, 0.02f, 1f))
    }

    @Test fun percentIsRoundedAndClamped() {
        assertEquals(0, GestureMath.percent(-0.2f))
        assertEquals(50, GestureMath.percent(0.5f))
        assertEquals(100, GestureMath.percent(1.4f))
        assertEquals(33, GestureMath.percent(0.333f))
    }

    @Test fun swipeVisualsFadeAndNeverVanish() {
        assertEquals(1f, GestureMath.swipeAlpha(0f, 2000f), 0.001f)
        assertTrue(GestureMath.swipeAlpha(500f, 2000f) < 1f)
        assertTrue(GestureMath.swipeAlpha(-5000f, 2000f) >= 0.34f)
        assertEquals(GestureMath.swipeAlpha(300f, 2000f), GestureMath.swipeAlpha(-300f, 2000f), 0.0001f)
        assertEquals(1f, GestureMath.swipeScale(0f, 2000f), 0.001f)
        assertTrue(GestureMath.swipeScale(5000f, 2000f) >= 0.95f)
        assertEquals(60f, GestureMath.swipeShift(100f), 0.001f)
        assertEquals(1f, GestureMath.swipeAlpha(100f, 0f), 0.001f)
    }

    @Test fun exitOffsetTakesThePictureCompletelyOffTheScreen() {
        // next channel (+1): the picture leaves to the left; previous (-1): to the right
        val next = GestureMath.exitDx(1, 2000f)
        val previous = GestureMath.exitDx(-1, 2000f)
        assertTrue(next < 0f && previous > 0f)
        assertTrue(GestureMath.swipeShift(next) <= -2000f + 0.01f)
        assertTrue(GestureMath.swipeShift(previous) >= 2000f - 0.01f)
        // it comes back in from the opposite side
        assertEquals(-previous, next, 0.001f)
    }

    @Test fun progressReachesOneAtTheSwitchingDistance() {
        val c = config()
        assertEquals(0f, GestureMath.swipeProgress(0f, c), 0.001f)
        assertEquals(1f, GestureMath.swipeProgress(-2000f * 0.18f, c), 0.001f)
        assertEquals(1f, GestureMath.swipeProgress(900f, c), 0.001f)
        assertTrue(abs(GestureMath.swipeProgress(180f, c) - 0.5f) < 0.001f)
    }
}
