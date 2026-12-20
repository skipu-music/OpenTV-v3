package com.opentv.app.record

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordPlanTest {
    private fun b(startS: Long, lengthS: Long) = BreakWindow(startS * 1000, lengthS * 1000)

    @Test
    fun aPlainPlanDoesNothing() {
        val plan = RecordPlan.NONE
        assertTrue(plan.isPlain)
        assertFalse(plan.stopDue(10_000_000_000L))
        assertFalse(plan.inBreak(5L))
        assertEquals(SegmentAction.KEEP, plan.decide(0, 4000))
        assertNull(plan.plannedVideoMs())
    }

    @Test
    fun stopsAtTheStopTimeAndNotBefore() {
        val plan = RecordPlan(stopAfterMs = 60_000)
        assertFalse(plan.stopDue(59_999))
        assertTrue(plan.stopDue(60_000))
        assertEquals(SegmentAction.KEEP, plan.decide(54_000, 4000))
        assertEquals("a piece that is mostly after the stop time is not kept", SegmentAction.STOP, plan.decide(58_000, 8000))
        assertEquals(SegmentAction.STOP, plan.decide(60_000, 4000))
    }

    @Test
    fun aBreakIsDecidedByTheMiddleOfEachPiece() {
        val plan = RecordPlan(breaks = listOf(b(10, 5))) // 10 s .. 15 s
        assertEquals(SegmentAction.KEEP, plan.decide(4_000, 4_000)) // 4..8
        assertEquals("starts before the break but is mostly inside it", SegmentAction.SKIP, plan.decide(8_000, 4_000)) // middle 10 s
        assertEquals(SegmentAction.SKIP, plan.decide(12_000, 4_000)) // middle 14 s
        assertEquals("middle at 16 s: after the break", SegmentAction.KEEP, plan.decide(14_000, 4_000)) // 14..18 -> middle 16
        assertEquals(SegmentAction.KEEP, plan.decide(16_000, 4_000))
    }

    @Test
    fun theBreakEndIsNotPartOfTheBreak() {
        val plan = RecordPlan(breaks = listOf(b(10, 5)))
        assertFalse(plan.inBreak(9_999))
        assertTrue(plan.inBreak(10_000))
        assertTrue(plan.inBreak(14_999))
        assertFalse(plan.inBreak(15_000))
    }

    @Test
    fun breaksAreSortedJoinedAndCleaned() {
        val plan = RecordPlan(
            breaks = listOf(b(30, 5), b(10, 5), b(12, 10), BreakWindow(50_000, 0), BreakWindow(70_000, -3_000), BreakWindow(-5_000, 8_000)),
        )
        // -5..3 s becomes 0..3 s; 10..15 and 12..22 join into 10..22; 30..35 stays; empty ones are dropped
        assertEquals(listOf(BreakWindow(0, 3_000), BreakWindow(10_000, 12_000), BreakWindow(30_000, 5_000)), plan.breaks)
        assertEquals(20_000L, plan.breakMs)
    }

    @Test
    fun touchingBreaksBecomeOne() {
        val plan = RecordPlan(breaks = listOf(b(10, 5), b(15, 5)))
        assertEquals(listOf(BreakWindow(10_000, 10_000)), plan.breaks)
    }

    @Test
    fun breaksAreCutToTheStopTime() {
        val plan = RecordPlan(stopAfterMs = 60_000, breaks = listOf(b(50, 30), b(70, 5)))
        assertEquals("the part after the stop time is meaningless", listOf(BreakWindow(50_000, 10_000)), plan.breaks)
        assertEquals(50_000L, plan.plannedVideoMs())
    }

    @Test
    fun plannedVideoCountsTheBreaksOut() {
        val plan = RecordPlan(stopAfterMs = 60 * 60_000L, breaks = listOf(b(12 * 60, 3 * 60)))
        assertEquals(57 * 60_000L, plan.plannedVideoMs())
    }

    @Test
    fun noMoreBreaksThanTheLimit() {
        val many = (0 until 100).map { b(it * 10L, 5) }
        assertEquals(RecordPlan.MAX_BREAKS, RecordPlan(breaks = many).breaks.size)
    }

    @Test
    fun theSafetyLimitGivesWayToALongerStopTime() {
        val day = 5 * 3_600_000L + 30 * 60_000L
        assertEquals(day, RecordPlan.NONE.ceilingMs(day))
        assertEquals(day, RecordPlan(stopAfterMs = 3_600_000L).ceilingMs(day))
        assertEquals(10 * 3_600_000L + 60_000L, RecordPlan(stopAfterMs = 10 * 3_600_000L).ceilingMs(day))
    }

    @Test
    fun sendsTheNumbersToTheServer() {
        val wire = RecordPlan(stopAfterMs = 90_000, breaks = listOf(b(10, 5))).toWire()
        assertEquals(90_000L, wire["stopAfterMs"])
        val list = wire["breaks"] as List<*>
        assertEquals(1, list.size)
        val first = list[0] as Map<*, *>
        assertEquals(10_000L, first["startMs"])
        assertEquals(5_000L, first["lengthMs"])
    }

    // ---- the form --------------------------------------------------------------------------------------------
    @Test
    fun formatsMinutes() {
        assertEquals("45 min", RecordPlanForm.minutes(45))
        assertEquals("2 h", RecordPlanForm.minutes(120))
        assertEquals("1 h 30 min", RecordPlanForm.minutes(90))
    }

    @Test
    fun theFormAcceptsAGoodPlan() {
        val r = RecordPlanForm.check(60, listOf(12L to 3L))
        assertNull(r.problem)
        val plan = r.plan!!
        assertEquals(3_600_000L, plan.stopAfterMs)
        assertEquals(listOf(BreakWindow(720_000, 180_000)), plan.breaks)
    }

    @Test
    fun theFormAcceptsBreaksWithoutAStopTime() {
        val r = RecordPlanForm.check(0, listOf(5L to 2L))
        assertNull(r.problem)
        assertEquals(0L, r.plan!!.stopAfterMs)
        assertEquals(1, r.plan!!.breaks.size)
    }

    @Test
    fun theFormExplainsWhatIsWrong() {
        assertEquals("The longest stop time is 24 hours", RecordPlanForm.check(24 * 60 + 1, emptyList()).problem)
        assertNotNull(RecordPlanForm.check(60, listOf(70L to 5L)).problem)
        assertEquals("Break 1: the length must be at least 1 minute", RecordPlanForm.check(60, listOf(10L to 0L)).problem)
        assertEquals("Break 2: the length must be at least 1 minute", RecordPlanForm.check(60, listOf(10L to 5L, 20L to 0L)).problem)
        assertNotNull(RecordPlanForm.check(-1, emptyList()).problem)
        assertNotNull(RecordPlanForm.check(0, (0..50).map { it.toLong() * 2 to 1L }).problem)
    }

    @Test
    fun describesThePlanInOneLine() {
        assertNull(RecordPlanForm.describe(RecordPlan.NONE))
        assertEquals("Stops after 1 h", RecordPlanForm.describe(RecordPlan.ofMinutes(60, emptyList())))
        assertEquals("Stops after 1 h · 1 break · about 57 min of video", RecordPlanForm.describe(RecordPlan.ofMinutes(60, listOf(12L to 3L))))
        assertEquals("2 breaks", RecordPlanForm.describe(RecordPlan.ofMinutes(0, listOf(5L to 1L, 20L to 2L))))
    }

    @Test
    fun countdownReadsLikeAClock() {
        assertNull(RecordPlanForm.countdown(RecordPlan.NONE, 1000))
        assertEquals("Stops in 59:00", RecordPlanForm.countdown(RecordPlan.ofMinutes(60, emptyList()), 60_000))
        assertEquals("Stops in 0:00", RecordPlanForm.countdown(RecordPlan.ofMinutes(1, emptyList()), 90_000))
    }

    @Test
    fun theLiveNoteTellsWhatMattersNow() {
        val plan = RecordPlan.ofMinutes(60, listOf(12L to 3L))
        assertNull(RecordPlanForm.liveNote(RecordPlan.NONE, false, false, 5_000))
        assertEquals("Stops in 59:00", RecordPlanForm.liveNote(plan, false, false, 60_000))
        assertEquals("On a break · not recording · Stops in 47:00", RecordPlanForm.liveNote(plan, false, true, 13 * 60_000L))
        assertEquals("Paused · not recording · Stops in 50:00", RecordPlanForm.liveNote(plan, true, true, 10 * 60_000L))
        assertEquals("Paused · not recording", RecordPlanForm.liveNote(RecordPlan.NONE, true, true, 10 * 60_000L))
    }

    @Test
    fun wholeNumbersAreDigitsOnly() {
        assertEquals(12L, RecordPlanForm.wholeNumber(" 12 "))
        assertEquals(0L, RecordPlanForm.wholeNumber("0"))
        assertNull(RecordPlanForm.wholeNumber(""))
        assertNull(RecordPlanForm.wholeNumber("1.5"))
        assertNull(RecordPlanForm.wholeNumber("-3"))
        assertNull(RecordPlanForm.wholeNumber("12a"))
        assertNull(RecordPlanForm.wholeNumber("1234567"))
    }

    @Test
    fun theFormReadsWhatWasTyped() {
        val none = RecordPlanForm.fromTexts("", "", emptyList())
        assertTrue(none.plan!!.isPlain)
        assertNull(none.problem)

        val r = RecordPlanForm.fromTexts("1", "", listOf("12" to "3"))
        assertEquals(RecordPlan.ofMinutes(60, listOf(12L to 3L)), r.plan)

        val r2 = RecordPlanForm.fromTexts("", "45", listOf("" to "", "5" to "2", "  " to ""))
        assertEquals(RecordPlan.ofMinutes(45, listOf(5L to 2L)), r2.plan)

        val r3 = RecordPlanForm.fromTexts("2", "30", emptyList())
        assertEquals(150L * 60_000L, r3.plan!!.stopAfterMs)

        // "0" and "0" is the same as nothing typed
        assertTrue(RecordPlanForm.fromTexts("0", "0", emptyList()).plan!!.isPlain)
    }

    @Test
    fun theFormTellsWhichFieldIsWrong() {
        assertEquals(
            "Stop time: type whole numbers for the hours and the minutes",
            RecordPlanForm.fromTexts("x", "", emptyList()).problem,
        )
        assertEquals(
            "Break 2: type the start and the length in whole minutes",
            RecordPlanForm.fromTexts("", "", listOf("1" to "1", "5" to "")).problem,
        )
        assertEquals(
            "Break 1: type the start and the length in whole minutes",
            RecordPlanForm.fromTexts("", "", listOf("" to "3")).problem,
        )
        assertEquals(
            "Break 1: the length must be at least 1 minute",
            RecordPlanForm.fromTexts("", "", listOf("4" to "0")).problem,
        )
        assertEquals(
            "Break 1 starts after the stop time (30 min)",
            RecordPlanForm.fromTexts("", "30", listOf("40" to "3")).problem,
        )
    }

    @Test
    fun aPlanThatKeepsNothingIsRefused() {
        assertEquals(
            "The breaks cover the whole recording: nothing would be saved",
            RecordPlanForm.check(10, listOf(0L to 10L)).problem,
        )
        assertEquals(
            "The breaks cover the whole recording: nothing would be saved",
            RecordPlanForm.check(10, listOf(0L to 4L, 4L to 600L)).problem,
        )
        assertNull(RecordPlanForm.check(10, listOf(0L to 9L)).problem)
        // no stop time: the recording is open ended, so a break at the start is fine
        assertNull(RecordPlanForm.check(0, listOf(0L to 10L)).problem)
    }

    @Test
    fun aLongBreakIsCutToTheStopTime() {
        val r = RecordPlanForm.check(60, listOf(30L to 1500L))
        assertNull(r.problem)
        assertEquals(listOf(BreakWindow(30 * 60_000L, 30 * 60_000L)), r.plan!!.breaks)
        assertEquals("Break 1 is later than 24 hours", RecordPlanForm.check(0, listOf(1400L to 100L)).problem)
    }

    @Test
    fun breakNumbersFollowTheRowsOnTheScreen() {
        assertEquals(
            "Break 2: the length must be at least 1 minute",
            RecordPlanForm.fromTexts("", "", listOf("" to "", "4" to "0")).problem,
        )
        assertEquals(
            "Break 3 starts after the stop time (30 min)",
            RecordPlanForm.fromTexts("", "30", listOf("5" to "1", "" to "", "40" to "3")).problem,
        )
    }
}
