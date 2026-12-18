package com.opentv.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckScheduleTest {
    private val t0 = 1_000_000L

    @Test fun neverAskedMeansAskNow() {
        assertTrue(CheckSchedule.due(t0, 0L, lastFailed = false, force = false))
        assertTrue(CheckSchedule.due(t0, 0L, lastFailed = true, force = true))
    }

    @Test fun aGoodCheckIsNotRepeatedWithinAMinute() {
        assertFalse(CheckSchedule.due(t0 + 59_000L, t0, lastFailed = false, force = false))
        assertTrue(CheckSchedule.due(t0 + 60_000L, t0, lastFailed = false, force = false))
    }

    @Test fun aFailedCheckDoesNotCountAsDoneAndIsRetriedSoon() {
        // The old app marked even a failed (offline) check as done and then waited 30 minutes.
        assertFalse(CheckSchedule.due(t0 + 14_000L, t0, lastFailed = true, force = false))
        assertTrue(CheckSchedule.due(t0 + 15_000L, t0, lastFailed = true, force = false))
        assertTrue(CheckSchedule.due(t0 + 20_000L, t0, lastFailed = true, force = false))
    }

    @Test fun theInternetComingBackAsksAtOnceEvenRightAfterAGoodCheck() {
        assertTrue(CheckSchedule.due(t0 + 2_000L, t0, lastFailed = false, force = true))
        assertTrue(CheckSchedule.due(t0 + 5_000L, t0, lastFailed = true, force = true))
    }

    @Test fun burstsOfNetworkEventsAreCollapsed() {
        assertFalse(CheckSchedule.due(t0 + 1_000L, t0, lastFailed = false, force = true))
        assertFalse(CheckSchedule.due(t0 + 1_999L, t0, lastFailed = true, force = true))
    }

    @Test fun waitingTimeGrowsAfterFailuresAndIsCapped() {
        assertEquals(CheckSchedule.PERIODIC_MS, CheckSchedule.nextDelayMs(0))
        assertEquals(15_000L, CheckSchedule.nextDelayMs(1))
        assertEquals(30_000L, CheckSchedule.nextDelayMs(2))
        assertEquals(60_000L, CheckSchedule.nextDelayMs(3))
        assertEquals(120_000L, CheckSchedule.nextDelayMs(4))
        assertEquals(240_000L, CheckSchedule.nextDelayMs(5))
        assertEquals(CheckSchedule.PERIODIC_MS, CheckSchedule.nextDelayMs(6))
        assertEquals(CheckSchedule.PERIODIC_MS, CheckSchedule.nextDelayMs(500))
    }

    @Test fun negativeFailureCountBehavesLikeNone() {
        assertEquals(CheckSchedule.PERIODIC_MS, CheckSchedule.nextDelayMs(-3))
    }
}
